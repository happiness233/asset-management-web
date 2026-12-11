package com.asset.security;

import com.asset.common.api.R;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 未认证 / 无权限的 JSON 出口。
 *
 * <p>为什么不用 Spring Security 默认行为：默认会返回 HTML 登录页或空 body，
 * 前端 axios 拦截器只能拿到状态码，拿不到可展示的中文原因，
 * 于是每个页面都要自己兜一句「请求失败」。
 */
@Component
public class RestAuthHandlers {

    private final ObjectMapper objectMapper;

    public RestAuthHandlers(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** 401：没有 token、token 过期或账号已失效 */
    public AuthenticationEntryPoint entryPoint() {
        return (request, response, ex) -> write(response, 401, "登录状态已失效，请重新登录");
    }

    /** 403：已登录但角色/权限不足 */
    public AccessDeniedHandler deniedHandler() {
        return (request, response, ex) -> write(response, 403, "没有权限执行该操作");
    }

    private void write(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(R.fail(status, message)));
    }

    /** 预留：需要区分「未登录」与「登录但被拒绝」时可直接调用 */
    public void writeUnauthorized(HttpServletResponse response, AuthenticationException ex) throws IOException {
        write(response, 401, "登录状态已失效，请重新登录");
    }

    /** 预留：鉴权异常走统一出口 */
    public void writeForbidden(HttpServletRequest request, HttpServletResponse response,
                               AccessDeniedException ex) throws IOException {
        write(response, 403, "没有权限执行该操作");
    }
}
