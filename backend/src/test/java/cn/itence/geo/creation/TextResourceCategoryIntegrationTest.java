package cn.itence.geo.creation;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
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
 * 文本资源分类端到端：手工录入带分类、按分类筛选、归类与清除分类。
 * 需要真实 MySQL；分类字段是 V23 新增，历史数据默认未归类。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TextResourceCategoryIntegrationTest {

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

    private String token;
    private String projectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "分类租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "分类客户")).getBody().get("id").asText();
    }

    @Test
    void categoryIsStoredFilterableAndEditable() {
        String brandId = createTitle("成都开荒保洁怎么选", "品牌词");
        createTitle("老房改造先查这三点", "长尾词");
        createTitle("未分类标题", null);

        JsonNode all = get("/api/v1/text-resources?projectId=" + projectId + "&kind=TITLE", token).getBody();
        assertThat(all).hasSize(3);
        assertThat(all.get(0).has("category")).isTrue();

        JsonNode categories = get("/api/v1/text-resources/categories?projectId=" + projectId + "&kind=TITLE", token)
                .getBody();
        assertThat(categories).extracting(JsonNode::asText).containsExactlyInAnyOrder("品牌词", "长尾词");

        JsonNode filtered = get("/api/v1/text-resources?projectId=" + projectId + "&kind=TITLE&category="
                + encode("品牌词"), token).getBody();
        assertThat(filtered).hasSize(1);
        assertThat(filtered.get(0).get("content").asText()).isEqualTo("成都开荒保洁怎么选");

        JsonNode none = get("/api/v1/text-resources?projectId=" + projectId + "&kind=TITLE&category="
                + encode("不存在的分类"), token).getBody();
        assertThat(none).isEmpty();

        JsonNode updated = call(HttpMethod.PATCH, "/api/v1/text-resources/" + brandId + "/category", token,
                Map.of("category", "同城")).getBody();
        assertThat(updated.get("category").asText()).isEqualTo("同城");

        JsonNode cleared = call(HttpMethod.PATCH, "/api/v1/text-resources/" + brandId + "/category", token,
                Map.of("category", "")).getBody();
        assertThat(cleared.get("category").isNull()).isTrue();

        JsonNode afterClear = get("/api/v1/text-resources/categories?projectId=" + projectId + "&kind=TITLE", token)
                .getBody();
        assertThat(afterClear).extracting(JsonNode::asText).containsExactly("长尾词");
    }

    @Test
    void rejectsOverlongCategory() {
        ResponseEntity<JsonNode> response = postRaw("/api/v1/text-resources", token, Map.of(
                "projectId", projectId, "kind", "TITLE", "content", "标题",
                "category", "x".repeat(65)));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    private String createTitle(String content, String category) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("projectId", projectId);
        body.put("kind", "TITLE");
        body.put("content", content);
        if (category != null) {
            body.put("category", category);
        }
        return post("/api/v1/text-resources", token, body).getBody().get("id").asText();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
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
        // 用 URI.create 保留已编码的查询参数：按 String 传路径会被 RestTemplate 二次编码，中文分类匹配不到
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
