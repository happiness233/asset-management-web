package com.asset.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 定时清理调度开关。
 *
 * <p>{@code app.jobs.enabled=false} 时整个 {@code @EnableScheduling} 都不加载，
 * 连调度线程都不会起——不是"起了线程再在方法里 return"。本地跑测试、多实例里
 * 只留一个节点跑批，都靠这个开关。
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(prefix = "app.jobs", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
