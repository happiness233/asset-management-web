package com.asset.module.system.controller;

import com.asset.common.api.R;
import com.asset.module.system.service.RegionImportService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * 行政区划数据治理（仅 SYSTEM）。
 *
 * <p>路径放在 {@code /api/admin/regions} 而不是 {@code /api/regions/**}：
 * 后者在 Security 里是匿名公开前缀（注册页、筛选器未登录就要用），
 * 写接口挂上去会被一起放行。
 */
@Tag(name = "后台-行政区划", description = "国标全量导入与统计")
@RestController
@RequestMapping("/api/admin/regions")
public class AdminRegionController {

    private final RegionImportService service;

    public AdminRegionController(RegionImportService service) {
        this.service = service;
    }

    @Operation(summary = "当前区划统计")
    @GetMapping("/stats")
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看区划统计", write = false)
    public R<Map<String, Object>> stats() {
        return R.ok(service.stats());
    }

    @Operation(summary = "导入国标区划 CSV",
            description = "表头 code,parent_code,level,name,short_name,pinyin,sort_no,enabled,merged_to；"
                    + "mode=MERGE 增量 / REPLACE 全量刷新（旧码只停用不删除）")
    @PostMapping("/import")
    @RequirePermission(value = AdminPermission.ADMIN, action = "导入行政区划")
    public R<Map<String, Object>> importCsv(@RequestParam("file") MultipartFile file,
                                            @RequestParam(value = "mode", defaultValue = "MERGE")
                                            String mode) {
        return R.ok(service.importCsv(file, mode, AuthContext.get()).toMap());
    }
}
