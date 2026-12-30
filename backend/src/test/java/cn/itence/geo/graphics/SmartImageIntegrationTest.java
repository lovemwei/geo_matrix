package cn.itence.geo.graphics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.support.DbCleaner;

/**
 * 智能制图端到端：分类标题 → GEO 短文 → 模板出图 → 结算。
 * 出图会真实写对象存储，因此需要真实 MySQL 与 S3 兼容存储。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SmartImageIntegrationTest {

    static boolean infrastructureConfigured() {
        return present("GEO_TEST_DB_URL") && present("GEO_S3_ENDPOINT")
                && present("GEO_S3_ACCESS_KEY") && present("GEO_S3_SECRET_KEY");
    }

    private static boolean present(String name) {
        String value = System.getenv(name);
        return value != null && !value.isBlank();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("GEO_TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("GEO_TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("GEO_TEST_DB_PASSWORD"));
    }

    @Autowired
    TestRestTemplate rest;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    SmartImageTaskProcessor processor;

    private String token;
    private String projectId;
    private String templateId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "智能制图租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "制图客户")).getBody().get("id").asText();
        post("/api/v1/grain-wallet/grant", token, Map.of("amount", 100));
        templateId = post("/api/v1/image-templates", token, Map.of(
                "projectId", projectId, "name", "方图", "width", 800, "height", 800)).getBody().get("id").asText();
        post("/api/v1/text-resources", token, Map.of(
                "projectId", projectId, "kind", "TITLE", "content", "成都开荒保洁怎么选", "category", "品牌词"));
        post("/api/v1/text-resources", token, Map.of(
                "projectId", projectId, "kind", "TITLE", "content", "老房改造先查这三点", "category", "品牌词"));
        post("/api/v1/text-resources", token, Map.of(
                "projectId", projectId, "kind", "TITLE", "content", "空调清洗多久做一次", "category", "长尾词"));
    }

    @Test
    void generatesDescriptionsAndImagesThenSettlesGrain() {
        JsonNode created = post("/api/v1/smart-image-tasks", token, Map.of(
                "projectId", projectId, "titleCategory", "品牌词", "templateId", templateId,
                "articleLength", 200, "count", 2)).getBody();
        assertThat(created.get("status").asText()).isEqualTo("PENDING");
        assertThat(created.get("titles")).hasSize(2);
        assertThat(created.get("estimatedGrain").asLong()).isEqualTo(4);
        String taskId = created.get("id").asText();

        drain();

        JsonNode detail = get("/api/v1/smart-image-tasks/" + taskId, token).getBody();
        assertThat(detail.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(detail.get("succeededCount").asInt()).isEqualTo(2);
        assertThat(detail.get("settledGrain").asLong()).isEqualTo(4);
        assertThat(detail.get("outputs")).hasSize(2);
        assertThat(detail.get("descriptions")).hasSize(2);
        assertThat(detail.get("descriptions").get(0).get("content").asText()).isNotBlank();

        JsonNode wallet = get("/api/v1/grain-wallet", token).getBody();
        assertThat(wallet.get("available").asLong()).isEqualTo(96);
        assertThat(wallet.get("frozen").asLong()).isZero();

        // 短文入描述资源，并带上标题分类，后续可复用
        JsonNode descriptions = get("/api/v1/text-resources?projectId=" + projectId
                + "&kind=DESCRIPTION&category=" + java.net.URLEncoder.encode("品牌词", java.nio.charset.StandardCharsets.UTF_8),
                token).getBody();
        assertThat(descriptions).hasSize(2);

        // 成品入素材库，来源为模板渲染
        JsonNode assets = get("/api/v1/media-assets?projectId=" + projectId + "&source=TEMPLATE", token).getBody();
        assertThat(assets).hasSize(2);
    }

    @Test
    void rejectsCategoryWithoutTitles() {
        ResponseEntity<JsonNode> response = postRaw("/api/v1/smart-image-tasks", token, Map.of(
                "projectId", projectId, "titleCategory", "没有这个分类", "templateId", templateId,
                "articleLength", 200, "count", 2));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().get("message").asText()).contains("没有可用标题");
    }

    @Test
    void rejectsArchivedTemplate() {
        call(HttpMethod.PATCH, "/api/v1/image-templates/" + templateId, token, Map.of("archive", true));
        ResponseEntity<JsonNode> response = postRaw("/api/v1/smart-image-tasks", token, Map.of(
                "projectId", projectId, "titleCategory", "品牌词", "templateId", templateId,
                "articleLength", 200, "count", 1));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().get("message").asText()).contains("归档");
    }

    /** 短文已入库、渲染失败（模板归档）时，恢复模板后仍要能补跑，而不是卡在「已全部完成」。 */
    @Test
    void retryReRendersWhenDescriptionsSucceededButImagesFailed() {
        String taskId = post("/api/v1/smart-image-tasks", token, Map.of(
                "projectId", projectId, "titleCategory", "品牌词", "templateId", templateId,
                "articleLength", 200, "count", 1)).getBody().get("id").asText();

        // 提交后把模板归档，让渲染失败而短文成功
        call(HttpMethod.PATCH, "/api/v1/image-templates/" + templateId, token, Map.of("archive", true));
        drain();

        JsonNode failed = get("/api/v1/smart-image-tasks/" + taskId, token).getBody();
        assertThat(failed.get("status").asText()).isEqualTo("FAILED");
        assertThat(failed.get("succeededCount").asInt()).isZero();
        assertThat(failed.get("descriptions")).hasSize(1);
        assertThat(failed.get("outputs")).isEmpty();

        call(HttpMethod.PATCH, "/api/v1/image-templates/" + templateId, token, Map.of("archive", false));
        JsonNode retried = post("/api/v1/smart-image-tasks/" + taskId + "/retry", token, Map.of()).getBody();
        assertThat(retried.get("status").asText()).isEqualTo("PENDING");

        drain();

        JsonNode detail = get("/api/v1/smart-image-tasks/" + taskId, token).getBody();
        assertThat(detail.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(detail.get("outputs")).hasSize(1);
        assertThat(detail.get("descriptions")).hasSize(1);
        // 只按 1 条短文结算一次，补跑图片不再计费
        assertThat(detail.get("settledGrain").asLong()).isEqualTo(2);

        JsonNode wallet = get("/api/v1/grain-wallet", token).getBody();
        assertThat(wallet.get("available").asLong()).isEqualTo(98);
        assertThat(wallet.get("frozen").asLong()).isZero();
    }

    @Test
    void retryRejectsCompletedTask() {
        String taskId = post("/api/v1/smart-image-tasks", token, Map.of(
                "projectId", projectId, "titleCategory", "品牌词", "templateId", templateId,
                "articleLength", 200, "count", 1)).getBody().get("id").asText();
        drain();
        ResponseEntity<JsonNode> response = postRaw("/api/v1/smart-image-tasks/" + taskId + "/retry", token, Map.of());
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().get("message").asText()).contains("全部出图");
    }

    private void drain() {
        for (int i = 0; i < 10; i++) {
            var task = processor.claim();
            if (task.isEmpty()) {
                return;
            }
            processor.process(task.get());
        }
    }

    private ResponseEntity<JsonNode> get(String path, String bearer) {
        return call(HttpMethod.GET, path, bearer, null);
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
        return call(HttpMethod.POST, path, bearer, body);
    }

    private ResponseEntity<JsonNode> postRaw(String path, String bearer, Map<String, Object> body) {
        return call(HttpMethod.POST, path, bearer, body);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String bearer, Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        ResponseEntity<String> raw = rest.exchange(java.net.URI.create(path), method,
                new HttpEntity<>(body, headers), String.class);
        return ResponseEntity.status(raw.getStatusCode()).body(readTree(raw.getBody()));
    }

    private JsonNode readTree(String body) {
        try {
            return objectMapper.readTree(body == null ? "null" : body);
        } catch (Exception ex) {
            throw new IllegalStateException("响应不是合法 JSON", ex);
        }
    }
}
