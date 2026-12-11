package com.asset.module.file.service;

import com.asset.module.file.entity.UploadFile;
import com.asset.module.file.mapper.UploadFileMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 孤儿文件清理：磁盘上有文件、{@code sys_upload_file} 里没有对应元数据。
 *
 * <p>产生的两个场景：上传时写盘成功但事务回滚，以及删除元数据时磁盘删除失败
 * （{@code FileStorageService} 明确允许后者继续，宁可留垃圾文件也不能留死链）。
 *
 * <p>三条保护：
 * <ul>
 *   <li><b>只删超过 24 小时的文件</b>：避免误删「刚写盘、元数据还没提交」的上传竞态；</li>
 *   <li><b>只删普通文件且必须在 root 内</b>：不递归删目录、不跟随符号链接；</li>
 *   <li><b>单个删除失败只告警</b>：不影响其余文件与后续任务。</li>
 * </ul>
 *
 * <p>反向情况（有元数据但磁盘文件丢了）**不自动删元数据**：那可能是临时挂载故障，
 * 删掉记录会让"谁传过这个文件"变得不可追溯。
 */
@Service
public class FileCleanupService {

    private static final Logger log = LoggerFactory.getLogger(FileCleanupService.class);

    private final UploadFileMapper mapper;
    private final ThumbnailService thumbnails;
    private final Path root;
    private final long minAgeMillis;

    public FileCleanupService(UploadFileMapper mapper,
                              ThumbnailService thumbnails,
                              @Value("${app.upload.path}") String uploadPath,
                              @Value("${app.jobs.orphan-file-age-hours:24}") long minAgeHours) {
        this.mapper = mapper;
        this.thumbnails = thumbnails;
        this.root = Paths.get(uploadPath).toAbsolutePath().normalize();
        this.minAgeMillis = Math.max(1, minAgeHours) * 3_600_000L;
    }

    /** @return 实际删除的孤儿文件数（幂等：再跑一次不会再删） */
    public int cleanupOrphans() {
        if (!Files.isDirectory(root)) return 0;
        Set<String> known = mapper.selectList(null).stream()
                .map(UploadFile::getFileKey)
                .filter(Objects::nonNull)
                .map(key -> key.replace('\\', '/'))
                .collect(Collectors.toSet());

        long cutoff = System.currentTimeMillis() - minAgeMillis;
        int deleted = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                String key = root.relativize(file.normalize()).toString().replace('\\', '/');
                // 缩略图目录单独处理：它的 key 是派生出来的，不能拿原图 key 集合比对，
                // 否则每次清理都会把缩略图当孤儿全删掉（表现为前端图片忽然糊/回原图）
                if (key.startsWith("thumb/")) continue;
                if (known.contains(key)) continue;
                try {
                    if (Files.getLastModifiedTime(file).toMillis() > cutoff) continue;
                    if (Files.deleteIfExists(file)) deleted++;
                } catch (IOException e) {
                    log.warn("删除孤儿文件失败（跳过）：{} - {}", key, e.toString());
                }
            }
        } catch (IOException e) {
            log.error("扫描上传目录失败：{}", root, e);
        }
        deleted += cleanupOrphanThumbs(known, cutoff);
        if (deleted > 0) {
            log.info("孤儿文件清理：删除 {} 个（保留期 {} 小时）", deleted, minAgeMillis / 3_600_000L);
        }
        return deleted;
    }

    /**
     * 孤儿缩略图：原图已经不存在（删了元数据 / 原图被清），缩略图留着就是垃圾。
     *
     * <p>比对用「同目录同基名、忽略扩展名」——缩略图统一是 `.jpg`，原图可能是 `.png`，
     * 直接比对完整 key 会永远不相等。
     */
    private int cleanupOrphanThumbs(Set<String> knownKeys, long cutoff) {
        Path thumbRoot = thumbnails.thumbRoot();
        if (!Files.isDirectory(thumbRoot)) return 0;
        Set<String> knownBases = knownKeys.stream()
                .map(this::baseName)
                .collect(Collectors.toSet());
        int deleted = 0;
        try (Stream<Path> walk = Files.walk(thumbRoot)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                String key = thumbRoot.relativize(file.normalize()).toString().replace('\\', '/');
                if (knownBases.contains(baseName(key))) continue;
                try {
                    if (Files.getLastModifiedTime(file).toMillis() > cutoff) continue;
                    if (Files.deleteIfExists(file)) deleted++;
                } catch (IOException e) {
                    log.warn("删除孤儿缩略图失败（跳过）：{} - {}", key, e.toString());
                }
            }
        } catch (IOException e) {
            log.error("扫描缩略图目录失败：{}", thumbRoot, e);
        }
        return deleted;
    }

    /** `2026/11/uuid.png` → `2026/11/uuid` */
    private String baseName(String key) {
        int dot = key.lastIndexOf('.');
        return dot < 0 ? key : key.substring(0, dot);
    }
}
