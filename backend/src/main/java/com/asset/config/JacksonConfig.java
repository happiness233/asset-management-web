package com.asset.config;

import com.fasterxml.jackson.datatype.jsr310.deser.LocalDateTimeDeserializer;
import com.fasterxml.jackson.datatype.jsr310.ser.LocalDateTimeSerializer;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 时间格式统一为 {@code yyyy-MM-dd HH:mm:ss}。
 *
 * <p>为什么必须显式配：{@code spring.jackson.date-format} 只作用于 {@code java.util.Date}，
 * {@code LocalDateTime} 默认序列化成 ISO 的 {@code 2026-11-11T17:53:46}——
 * 前端所有列表、详情都在按 {@code yyyy-MM-dd HH:mm:ss} 展示，
 * 混进一个带 T 的格式会出现截断或"T"直接露在页面上。
 */
@Configuration
public class JacksonConfig {

    private static final String DATE_TIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    @Bean
    public Jackson2ObjectMapperBuilderCustomizer localDateTimeCustomizer() {
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(DATE_TIME_PATTERN);
        return builder -> {
            // 直接挂在 builder 的 serializers/deserializers 上：
            // 优先级高于 JavaTimeModule 注册的默认 ISO 序列化器，且不会替换掉整个模块
            builder.serializers(new LocalDateTimeSerializer(formatter));
            builder.deserializers(new LocalDateTimeDeserializer(formatter));
        };
    }
}
