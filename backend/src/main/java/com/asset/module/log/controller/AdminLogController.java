package com.asset.module.log.controller;

import com.asset.common.api.PageData;
import com.asset.common.api.R;
import com.asset.common.exception.BusinessException;
import com.asset.module.log.dto.OperationLogVO;
import com.asset.module.log.service.AdminLogService;
import com.asset.security.AdminPermission;
import com.asset.security.AuthContext;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 操作日志（审计）：查询 / 导出 / 按期清理。
 *
 * <p>**没有新增、没有修改接口**：日志由业务代码在事务内写入，任何"补一条"的通道
 * 都会让审计失去意义。唯一允许的写操作是**清理过期记录**，且有三重约束：
 * <ol>
 *   <li>仅系统管理员（`AuthContext.get().isSystem()`，不是"有日志权限就行"）；</li>
 *   <li>只能给截止时间，不能整表清空，且最近 N 天不可清（`app.audit.min-retention-days`）；</li>
 *   <li>实际删除走 DEFINER 存储过程——应用数据库账号本身没有 `DELETE` 权限。</li>
 * </ol>
 * 清理动作本身会写一条 `PURGE_LOGS` 记录，且该类型永不被删除，形成自证链。
 */
@Tag(name = "后台-操作日志", description = "审计日志查询、CSV 导出与按期清理（清理仅系统管理员）")
@RestController
@RequestMapping("/api/admin/logs")
public class AdminLogController {

    private final AdminLogService service;

    public AdminLogController(AdminLogService service) {
        this.service = service;
    }

    @Operation(summary = "日志列表", description = "domain=ADMIN|USER；type 精确匹配操作类型；keyword 模糊匹配对象/详情/操作人")
    @GetMapping
    @RequirePermission(value = AdminPermission.LOG, action = "查看操作日志", write = false)
    public R<PageData<OperationLogVO>> list(@RequestParam(required = false) String domain,
                                            @RequestParam(required = false) String type,
                                            @RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String from,
                                            @RequestParam(required = false) String to,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        AdminLogService.PageResult result = service.page(domain, type, keyword, from, to, page, size);
        return R.ok(PageData.of(result.list(), result.total(), result.page(), result.size()));
    }

    @Operation(summary = "导出 CSV", description = "按当前筛选条件导出（封顶 5000 条）；返回 {filename, content}")
    @GetMapping("/export")
    @RequirePermission(value = AdminPermission.LOG, action = "导出操作日志", write = false)
    public R<Map<String, Object>> export(@RequestParam(required = false) String domain,
                                         @RequestParam(required = false) String type,
                                         @RequestParam(required = false) String keyword,
                                         @RequestParam(required = false) String from,
                                         @RequestParam(required = false) String to) {
        AdminLogService.ExportResult result = service.export(domain, type, keyword, from, to);
        return R.ok(Map.of(
                "filename", result.filename(),
                "content", result.content(),
                "count", result.count()));
    }

    @Operation(summary = "清理预览",
            description = "返回「按此截止时间会删掉多少条 / 总共多少条 / 最早能清到哪一天」，不执行删除")
    @GetMapping("/purge-preview")
    @RequirePermission(value = AdminPermission.LOG, action = "清理操作日志", write = false)
    public R<Map<String, Object>> purgePreview(@RequestParam(required = false) String before,
                                               @RequestParam(required = false) String type) {
        assertSystemAdmin();
        AdminLogService.PurgePreview preview = service.preview(before, type);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("matched", preview.matched());
        data.put("total", preview.total());
        data.put("earliestAllowed", preview.earliestAllowed());
        data.put("cutoff", preview.cutoff());
        data.put("minRetentionDays", preview.minRetentionDays());
        return R.ok(data);
    }

    @Operation(summary = "清理日志",
            description = "删除 before 之前的日志（仅系统管理员）；只能按时间截止点删，PURGE_LOGS 记录永不删除")
    @DeleteMapping
    @RequirePermission(value = AdminPermission.LOG, action = "清理操作日志")
    public R<Map<String, Object>> purge(@RequestParam(required = false) String before,
                                        @RequestParam(required = false) String type) {
        assertSystemAdmin();
        AdminLogService.PurgeResult result = service.purge(AuthContext.get(), before, type);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deleted", result.deleted());
        data.put("total", result.total());
        return R.ok(data);
    }

    /**
     * 清理只给系统管理员。
     *
     * <p>为什么不复用 `@RequirePermission(LOG)`：那是"能看/能导出"的模块权限，
     * 授予一线运营很正常；删审计记录是唯一不可逆的破坏性动作，必须收到最高层。
     * 前端也会隐藏按钮，但**前端隐藏只是体验，不是防线**。
     */
    private void assertSystemAdmin() {
        if (AuthContext.get() == null || !AuthContext.get().isSystem()) {
            throw BusinessException.forbidden("仅系统管理员可以清理操作日志");
        }
    }
}
