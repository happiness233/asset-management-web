package com.asset.security;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 业务接口的模块权限声明（P1 细粒度授权）。
 *
 * <pre>
 * &#64;RequirePermission(value = AdminPermission.REVIEW, action = "审核企业资质")
 * public void reviewEnterprise(...) { ... }
 * </pre>
 *
 * <p>写在 Controller 方法上，由 {@link AdminPermissionInterceptor} 统一拦截；
 * 不要只在前端隐藏按钮——前端隐藏只是体验，不能当防线。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequirePermission {

    /** 所需模块权限 */
    AdminPermission value();

    /**
     * 「或」的模块权限：{@link #value()} 与其中之一命中即可。
     *
     * <p>用于同一动作跨两类对象的场景——封禁个人与企业都是账号治理，
     * 只开通「企业管理」的运营也该能封企业账号，不该被迫再要「用户管理」。
     */
    AdminPermission[] anyOf() default {};

    /** 操作名称（用于错误提示与审计） */
    String action() default "";

    /** 是否写操作：true 时只读账号会被拒绝 */
    boolean write() default true;
}
