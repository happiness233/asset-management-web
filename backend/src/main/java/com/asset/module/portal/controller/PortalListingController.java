package com.asset.module.portal.controller;

import com.asset.common.api.PageData;
import com.asset.common.api.R;
import com.asset.module.portal.dto.ListingQuery;
import com.asset.module.portal.dto.ListingVO;
import com.asset.module.portal.service.PortalListingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * 前台资产大厅（公开只读）。
 *
 * <p>{@code GET /api/portal/**} 在 {@code SecurityConfig} 里整体放行，
 * 所以这里**绝不能**返回后台字段（审核备注、内部备注、产权证号）——
 * 匿名可访问的接口是最容易被逐页扫的地方，脱敏必须在 VO 层做死。
 */
@Tag(name = "前台-资产大厅", description = "资产列表、详情、相关推荐（公开）")
@RestController
@RequestMapping("/api/portal/listings")
public class PortalListingController {

    private final PortalListingService service;

    public PortalListingController(PortalListingService service) {
        this.service = service;
    }

    @Operation(summary = "资产列表", description = "支持发布形式、分类、三级地区、关键词、价格区间、排序与分页")
    @GetMapping
    public R<PageData<ListingVO>> list(
            @RequestParam(required = false) String publishType,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String region,
            @RequestParam(required = false) String provinceCode,
            @RequestParam(required = false) String cityCode,
            @RequestParam(required = false) String districtCode,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) BigDecimal priceMin,
            @RequestParam(required = false) BigDecimal priceMax,
            @RequestParam(required = false) String sort,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size,
            @RequestParam(required = false) String status) {
        return R.ok(service.list(new ListingQuery(
                publishType, category, region, provinceCode, cityCode, districtCode,
                keyword, priceMin, priceMax, sort, page, size, status)));
    }

    @Operation(summary = "资产详情", description = "只返回已发布 / 已锁定 / 已成交的发布，浏览量自增")
    @GetMapping("/{id}")
    public R<ListingVO> detail(@PathVariable Long id) {
        return R.ok(service.detail(id));
    }

    @Operation(summary = "首页精选推荐", description = "置顶优先，其次浏览量、发布时间")
    @GetMapping("/recommend")
    public R<List<ListingVO>> recommend(@RequestParam(defaultValue = "6") int size) {
        return R.ok(service.recommend(size));
    }

    @Operation(summary = "相关推荐", description = "同发布形式下的同类或同地区发布")
    @GetMapping("/{id}/related")
    public R<List<ListingVO>> related(@PathVariable Long id,
                                     @RequestParam(defaultValue = "3") int size) {
        return R.ok(service.related(id, size));
    }
}
