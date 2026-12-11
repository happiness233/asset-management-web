package com.asset.module.file.filter;

import com.asset.module.file.service.FileUrlSigner;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 静态材料链接的访问控制。
 *
 * <p>开启签名后，{@code /files/**} 必须带 {@code exp + sig}；没带 / 过期 / 改过 path 一律 403。
 * 关闭（{@code FILE_SIGNED_URL_ENABLED=false}）时完全放行，便于灰度回滚。
 *
 * <p>用 Filter 而不是把静态映射改成下载接口：{@code <img src>} 与 PDF 预览不会带
 * Authorization 头，改成接口就要在每个图片前 fetch 成 blob URL，前端会被撑得很脏。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class FileAccessFilter extends OncePerRequestFilter {

    private final FileUrlSigner signer;

    public FileAccessFilter(FileUrlSigner signer) {
        this.signer = signer;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain chain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (signer.enabled() && uri.startsWith(signer.urlPrefix() + "/")
                && !signer.verify(uri, request.getParameter("exp"), request.getParameter("sig"))) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write(
                    "{\"code\":403,\"message\":\"文件访问链接无效或已过期，请刷新页面重试\",\"data\":null}");
            return;
        }
        chain.doFilter(request, response);
    }
}
