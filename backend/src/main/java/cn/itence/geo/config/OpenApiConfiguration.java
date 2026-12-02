package cn.itence.geo.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;

/**
 * OpenAPI 文档元信息。业务控制器随模块开发自动出现在 /v3/api-docs 与 /swagger-ui.html。
 */
@Configuration(proxyBeanMethods = false)
class OpenApiConfiguration {

    @Bean
    OpenAPI geoOpenApi() {
        return new OpenAPI().info(new Info()
                .title("GEO 智推矩阵管理端 API")
                .version("0.1.0-SNAPSHOT")
                .description("统一前缀 /api/v1。关键写接口要求 Idempotency-Key 请求头。"));
    }
}
