package com.asset.module.portal.controller;

import com.asset.common.api.R;
import com.asset.module.portal.service.PortalListingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 前台首页数据（公开只读）。
 *
 * <p>首页数据来自真实统计，
 * 否则「在售 13 套」这种数字会一直挂在最显眼的位置，与实际挂牌量无关。
 */
@Tag(name = "前台-首页", description = "首页数据概览")
@RestController
@RequestMapping("/api/portal")
public class PortalHomeController {

    private final PortalListingService service;

    public PortalHomeController(PortalListingService service) {
        this.service = service;
    }

    @Operation(summary = "数据概览", description = "在售/在招、出售、招商、法拍、总面积、累计意向")
    @GetMapping("/overview")
    public R<Map<String, Object>> overview() {
        return R.ok(service.overview());
    }
}
