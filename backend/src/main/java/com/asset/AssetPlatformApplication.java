package com.asset;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * 资产处置平台 · 启动类
 *
 * <p>业务范围：资产出售（SALE）、招商（INVEST）、司法拍卖（FORECLOSURE）。
 *
 * @author asset-platform
 */
@SpringBootApplication
@EnableTransactionManagement
@MapperScan("com.asset.**.mapper")
public class AssetPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.run(AssetPlatformApplication.class, args);
        System.out.println("""

                ============================================================
                  资产处置平台后端启动成功
                  接口文档: http://localhost:8080/swagger-ui.html
                  健康检查: http://localhost:8080/api/health
                ============================================================
                """);
    }
}
