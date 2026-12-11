package com.asset.module.file.config;

import com.asset.module.file.service.FileUrlSigner;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.io.IOException;

/**
 * 让所有响应里的材料地址自动带签名，前端与各个 VO 零改动。
 *
 * <p>为什么用 Jackson 模块而不是逐个 VO 调 {@code sign()}：
 * 材料地址散落在实名 / 企业 / 委托 / 资产 / 线索等十几个 VO 里，还有藏在
 * JSON 字符串中的附件数组；漏一处，那个抽屉就会出现裂图或 403。
 * 注册一个 {@code String} 序列化器，只处理以 {@code /files/} 开头的值，
 * 覆盖面和响应结构都可控。
 *
 * <p>唯一例外：**上传接口自己的响应不能签名**。前端要把它返回的裸 URL 存进业务表，
 * 如果存成带 exp 的链接，30 分钟后就永久失效。这里按当前请求路径跳过
 * {@code POST /api/files}（其余接口下发的地址一律签名）。
 */
@Configuration
public class SignedUrlModuleConfig {

    @Bean
    public com.fasterxml.jackson.databind.Module signedUrlModule(FileUrlSigner signer) {
        SimpleModule module = new SimpleModule("signed-file-url");
        module.addSerializer(String.class, new JsonSerializer<String>() {
            @Override
            public void serialize(String value, JsonGenerator gen, SerializerProvider serializers)
                    throws IOException {
                if (value == null) {
                    gen.writeNull();
                    return;
                }
                if (!signer.enabled() || isUploadResponse()) {
                    gen.writeString(value);
                    return;
                }
                gen.writeString(signer.signIfFileUrl(value));
            }

            private boolean isUploadResponse() {
                RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
                if (!(attrs instanceof ServletRequestAttributes sra)) return false;
                HttpServletRequest req = sra.getRequest();
                return "POST".equalsIgnoreCase(req.getMethod())
                        && req.getRequestURI().endsWith("/api/files");
            }
        });
        return module;
    }
}
