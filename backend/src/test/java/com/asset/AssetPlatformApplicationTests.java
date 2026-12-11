package com.asset;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * 上下文加载测试：验证 Spring 容器、数据源、MyBatis-Plus 配置是否正常。
 * 运行前需保证本机 MySQL 可用（profile: dev）。
 *
 * <p>注意：本机为受限网络环境，测试相关插件构件曾缺失，
 * 已由 {@code scripts\mvn-fetch-missing.ps1} 补全。
 */
@SpringBootTest
@ActiveProfiles("dev")
class AssetPlatformApplicationTests {

    @Test
    void contextLoads() {
        // 容器能启动即通过
    }
}
