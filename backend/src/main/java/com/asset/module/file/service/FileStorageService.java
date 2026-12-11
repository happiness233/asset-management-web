package com.asset.module.file.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.file.entity.UploadFile;
import com.asset.module.file.mapper.UploadFileMapper;
import com.asset.security.AdminPrincipal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 本地文件存储（证件材料、资产图片、委托权属材料）。
 *
 * <p>为什么现在必须做：之前材料以 data URL 直接塞进业务表（`MEDIUMTEXT`），
 * 单张 2MB 的证件照会让审核列表的响应体暴涨、备份体积失控，
 * 而且"数据里带二进制"这种事一旦扩散到更多表就再也收不回来了。
 * 现在库里只存元数据 + `/files/{key}` 地址。
 *
 * <p>四条安全约束：
 * <ol>
 *   <li><b>扩展名白名单 + 文件头魔数</b>：按配置判定扩展名，再读前 16 字节确认真是这种文件，
 *       两者都不看 `Content-Type`（后者由客户端随便填）；</li>
 *   <li><b>文件名不参与路径</b>：存 `yyyy/MM/uuid.ext`，原始名只入库做展示，
 *       否则 `../../etc/passwd` 这类名字就是目录穿越；</li>
 *   <li><b>单文件大小上限</b>（默认 5MB）：靠 Tomcat 的 max-file-size 之外再挡一层，
 *       配置被改大时也不会悄悄放开；</li>
 *   <li><b>删除只允许上传者本人或系统管理员</b>：材料是审核证据，别人不能顺手删掉。</li>
 * </ol>
 *
 * <p>读取走 {@code /files/**} 静态映射（不可猜的 UUID 作为地址），
 * 因此 `<img src>` 能直接加载、不需要额外带 token；代价是"知道链接就能看图"，
 * 所以材料地址只在详情接口下发、列表一律不返回。
 */
@Service
public class FileStorageService {

    private static final Logger log = LoggerFactory.getLogger(FileStorageService.class);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy/MM");

    private final UploadFileMapper mapper;
    private final ContentScanService scanner;
    private final ThumbnailService thumbnails;
    private final Path root;
    private final String urlPrefix;
    private final Set<String> allowedExtensions;
    private final long maxBytes;

    public FileStorageService(UploadFileMapper mapper,
                              ContentScanService scanner,
                              ThumbnailService thumbnails,
                              @Value("${app.upload.path}") String uploadPath,
                              @Value("${app.upload.url-prefix:/files}") String urlPrefix,
                              @Value("${app.upload.allowed-extensions:jpg,jpeg,png,webp,pdf}") String extensions,
                              @Value("${app.upload.max-size-mb:5}") long maxSizeMb) {
        this.mapper = mapper;
        this.scanner = scanner;
        this.thumbnails = thumbnails;
        this.root = Paths.get(uploadPath).toAbsolutePath().normalize();
        this.urlPrefix = urlPrefix.endsWith("/") ? urlPrefix.substring(0, urlPrefix.length() - 1) : urlPrefix;
        this.allowedExtensions = new LinkedHashSet<>(Arrays.stream(extensions.split(","))
                .map(s -> s.trim().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty()).toList());
        this.maxBytes = Math.max(1, maxSizeMb) * 1024 * 1024;
    }

    /**
     * 上传并登记元数据。
     *
     * @param bizType 业务用途（ID_CARD / LICENSE / AUTH_LETTER / ASSET_IMAGE / OTHER）
     */
    @Transactional
    public UploadFile upload(MultipartFile file, String bizType, AdminPrincipal actor) {
        if (file == null || file.isEmpty()) {
            throw BusinessException.badRequest("请选择要上传的文件");
        }
        if (file.getSize() > maxBytes) {
            throw BusinessException.badRequest("文件过大，单个文件不能超过 " + (maxBytes / 1024 / 1024) + "MB");
        }
        String original = sanitizeName(file.getOriginalFilename());
        String ext = extensionOf(original);
        if (!allowedExtensions.contains(ext)) {
            throw BusinessException.badRequest("不支持的文件格式，仅支持 " + String.join(" / ", allowedExtensions));
        }
        // 魔数校验：扩展名白名单只挡"名字不对"，挡不住把 exe 改名成 png。
        // 读前 16 字节判断真实类型，识别不出或与扩展名不符一律拒绝。
        try {
            byte[] head = file.getInputStream().readNBytes(16);
            if (!MagicBytes.allowedExtensions(head).contains(ext)) {
                throw BusinessException.badRequest("文件内容与扩展名不一致，或不是受支持的真实文件");
            }
        } catch (IOException e) {
            throw new BusinessException(400, "读取文件内容失败，请重新上传");
        }

        String folder = LocalDate.now().format(MONTH);
        String key = folder + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
        Path target = root.resolve(key).normalize();
        // 双保险：即使 key 生成逻辑被改坏，也不允许写到根目录之外
        if (!target.startsWith(root)) {
            throw BusinessException.badRequest("非法的文件路径");
        }
        try {
            Files.createDirectories(target.getParent());
            file.transferTo(target);
        } catch (IOException e) {
            log.error("写入上传文件失败：{}", target, e);
            throw new BusinessException(500, "文件保存失败，请稍后重试");
        }

        // 内容扫描：扩展名与魔数只保证"它自称是什么"，挡不住图片里夹脚本、PDF 里塞 JS。
        // 命中即删盘 + 拒绝落库——把可疑文件留在磁盘上等于给后续处理埋雷。
        ContentScanService.ScanResult scan = scanner.scan(target, ext);
        if (scan.infected()) {
            try {
                Files.deleteIfExists(target);
            } catch (IOException e) {
                log.warn("删除未通过扫描的文件失败：{}", target, e);
            }
            log.warn("上传文件未通过内容扫描：{}（{}）- {}", original, ext, scan.reason());
            throw BusinessException.badRequest("文件未通过安全检查：" + scan.reason());
        }

        UploadFile row = new UploadFile();
        row.setFileName(original);
        row.setFileKey(key);
        row.setUrl(urlPrefix + "/" + key);
        row.setContentType(file.getContentType());
        row.setSizeBytes(file.getSize());
        row.setBizType(bizType == null || bizType.isBlank() ? "OTHER" : bizType.toUpperCase(Locale.ROOT));
        // 缩略图：生成失败不影响上传，只是前端退回原图
        row.setThumbKey(thumbnails.generate(target, key));
        row.setUploaderId(actor == null ? null : actor.accountId());
        row.setScanStatus(scan.status());
        row.setScanEngine(scan.engine());
        row.setScanAt(LocalDateTime.now());
        mapper.insert(row);
        return row;
    }

    /** 删除：上传者本人或系统管理员；文件不存在时也算删除成功（幂等） */
    @Transactional
    public void delete(Long id, AdminPrincipal actor) {
        UploadFile row = mapper.selectById(id);
        if (row == null) throw BusinessException.notFound("文件不存在");
        boolean owner = actor != null && row.getUploaderId() != null
                && row.getUploaderId().equals(actor.accountId());
        boolean admin = actor != null && actor.isSystem();
        if (!owner && !admin) {
            throw BusinessException.forbidden("只能删除自己上传的文件");
        }
        try {
            Files.deleteIfExists(root.resolve(row.getFileKey()).normalize());
            // 缩略图是派生物，跟着原图一起删；失败同样只告警
            if (row.getThumbKey() != null) {
                Files.deleteIfExists(thumbnails.thumbRoot().resolve(row.getThumbKey()).normalize());
            }
        } catch (IOException e) {
            // 元数据先删会导致"库里有记录、磁盘没文件"，反之只是垃圾文件，所以磁盘失败不阻断
            log.warn("删除磁盘文件失败（继续删元数据）：{}", row.getFileKey(), e);
        }
        mapper.deleteById(id);
    }

    /** 原始文件名只做展示：去掉路径分隔符与控制字符，限长 200 */
    private String sanitizeName(String raw) {
        String name = raw == null ? "" : raw.replace("\\", "/");
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) name = "file";
        return name.length() > 200 ? name.substring(0, 200) : name;
    }

    private String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            throw BusinessException.badRequest("文件缺少扩展名，无法判断格式");
        }
        return name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
