package com.asset.common.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 健康检查（脚手架自检接口）
 * 用途：确认工程能否正常启动、路由是否可达。
 * 后续 S3 完成后统一改为返回 {@code R<Map>} 统一响应体。
 */
@RestController
@RequestMapping("/api")
public class HealthController {

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("status", "UP");
        data.put("application", "asset-platform-backend");
        data.put("time", LocalDateTime.now().toString());
        return data;
    }
}
