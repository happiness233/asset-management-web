package com.asset.module.file.controller;

import com.asset.common.api.R;
import com.asset.module.file.entity.UploadFile;
import com.asset.module.file.service.FileStorageService;
import com.asset.module.file.service.FileUrlSigner;
import com.asset.security.AuthContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 文件上传 / 删除。
 *
 * <p>读走静态映射 {@code /files/**}（不可猜的 UUID 作为地址），所以这里没有下载接口：
 * 让 `<img src>`、PDF 预览、后台审核抽屉都能直接展示，不需要每处都拼 Authorization。
 * 代价是"知道链接就能访问"，因此材料地址只在详情接口下发、列表一律不返回。
 */
@Tag(name = "文件", description = "上传 / 删除（读取走 /files/**）")
@RestController
@RequestMapping("/api/files")
public class FileController {

    private final FileStorageService service;
    private final FileUrlSigner signer;

    public FileController(FileStorageService service, FileUrlSigner signer) {
        this.service = service;
        this.signer = signer;
    }

    @Operation(summary = "上传文件", description = "multipart；扩展名白名单 + 单文件上限（默认 5MB）")
    @PostMapping
    public R<Map<String, Object>> upload(@RequestParam("file") MultipartFile file,
                                         @RequestParam(value = "bizType", required = false) String bizType) {
        UploadFile row = service.upload(file, bizType, AuthContext.get());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", row.getId());
        data.put("url", row.getUrl());
        // 业务表要存这个裸 URL；但开启签名后它不能立刻用于 <img src> 预览，
        // 所以另外下发一个带短期签名的地址，仅用于本次会话的即时展示。
        data.put("previewUrl", signer.signIfFileUrl(row.getUrl()));
        // 缩略图地址 = 原地址 + ?thumb=1：签名只覆盖 path，所以前端拿到带 sig 的地址后
        // 直接追加参数即可，服务端由 ThumbnailFilter 换文件，不用为每个 VO 加字段。
        data.put("thumbUrl", row.getThumbKey() == null ? null : row.getUrl() + "?thumb=1");
        data.put("name", row.getFileName());
        data.put("size", row.getSizeBytes());
        data.put("contentType", row.getContentType());
        return R.ok(data);
    }

    @Operation(summary = "删除文件", description = "仅上传者本人或系统管理员")
    @DeleteMapping("/{id}")
    public R<Void> delete(@PathVariable Long id) {
        service.delete(id, AuthContext.get());
        return R.ok();
    }
}
