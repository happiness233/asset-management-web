package com.asset.module.job.controller;

import com.asset.common.api.R;
import com.asset.module.job.service.ScheduledJobService;
import com.asset.security.AdminPermission;
import com.asset.security.RequirePermission;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 定时清理的状态与手动触发。
 *
 * <p>只给管理员治理权限（{@code ADMIN}）用；运营管理员碰不到系统级批处理。
 * 手动触发是排障手段：改完数据不必等下一个 cron，也不必重启服务。
 */
@Tag(name = "后台-定时清理", description = "查看开关与上次执行摘要、手动触发单个或全部任务")
@RestController
@RequestMapping("/api/admin/jobs")
public class AdminJobController {

    private final ScheduledJobService service;

    public AdminJobController(ScheduledJobService service) {
        this.service = service;
    }

    @Operation(summary = "定时任务状态", description = "开关、cron、各 job 开关、上一轮执行摘要")
    @GetMapping
    @RequirePermission(value = AdminPermission.ADMIN, action = "查看定时任务", write = false)
    public R<Map<String, Object>> status() {
        return R.ok(service.status());
    }

    @Operation(summary = "手动触发", description = "job 为空跑全部；指定名字只跑一个")
    @PostMapping("/run")
    @RequirePermission(value = AdminPermission.ADMIN, action = "手动执行定时任务")
    public R<Map<String, Object>> run(@RequestBody(required = false) RunRequest request) {
        String job = request == null ? null : request.job();
        Map<String, Object> summary = (job == null || job.isBlank())
                ? service.runAll("MANUAL")
                : service.runOne(job.trim(), "MANUAL");
        return R.ok(summary);
    }

    /** 手动触发请求 */
    public record RunRequest(String job) {
    }
}
