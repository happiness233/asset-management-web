package com.asset.security;

/**
 * 当前请求的服务端身份（ThreadLocal）。
 *
 * <p>只能在服务端写入：由鉴权过滤器 / 拦截器根据 token 查会话表后调用
 * {@link #set(AdminPrincipal)}，业务代码只读。请求结束必须 {@link #clear()}，
 * 否则线程池复用会把上一个请求的身份带给下一个请求（越权事故的常见根因）。
 */
public final class AuthContext {

    /** 请求属性名：过滤器把主体放这里，拦截器读取，避免重复查库 */
    public static final String REQUEST_ATTR = "com.asset.security.principal";

    private static final ThreadLocal<AdminPrincipal> HOLDER = new ThreadLocal<>();

    private AuthContext() {
    }

    public static void set(AdminPrincipal principal) {
        HOLDER.set(principal);
    }

    public static AdminPrincipal get() {
        return HOLDER.get();
    }

    public static AdminPrincipal require() {
        AdminPrincipal principal = HOLDER.get();
        if (principal == null) {
            throw new IllegalStateException("未认证的请求：请先通过 token 校验");
        }
        return principal;
    }

    public static void clear() {
        HOLDER.remove();
    }
}
