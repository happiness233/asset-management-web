package com.asset.module.system.controller;

import com.asset.common.api.R;
import com.asset.module.system.service.RegionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 行政区划（公开只读）。
 *
 * <p>为什么匿名可访问：注册页、资产筛选、发布表单在**未登录**时就要选地区；
 * 区划是国标公开数据，不涉及任何用户信息。写接口不存在——数据靠国标表整批导入。
 */
@Tag(name = "行政区划", description = "省 / 市州 / 区县（GB/T 2260）")
@RestController
@RequestMapping("/api/regions")
public class RegionController {

    private final RegionService service;

    public RegionController(RegionService service) {
        this.service = service;
    }

    @Operation(summary = "整棵区划树")
    @GetMapping("/tree")
    public R<List<Map<String, Object>>> tree() {
        return R.ok(service.tree());
    }

    @Operation(summary = "下一级区划", description = "parentCode 为空返回省级")
    @GetMapping("/children")
    public R<List<Map<String, Object>>> children(
            @RequestParam(required = false) String parentCode) {
        return R.ok(service.children(parentCode));
    }

    @Operation(summary = "撤并别名", description = "旧码 → 新码；历史资产上的旧区划代码靠它跟随到新名称")
    @GetMapping("/aliases")
    public R<List<Map<String, Object>>> aliases() {
        return R.ok(service.aliases());
    }

    @Operation(summary = "搜索区划", description = "中文名包含或拼音前缀，最多 50 条")
    @GetMapping("/search")
    public R<List<Map<String, Object>>> search(@RequestParam String keyword) {
        return R.ok(service.search(keyword));
    }
}
