package cn.itence.geo.content;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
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

/** 审核辅助：绝对化用语、品牌用名与来源提示，只提示不替代审核。 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ContentReviewAssistantIntegrationTest {

    static boolean dbConfigured() {
        String url = System.getenv("GEO_TEST_DB_URL");
        return url != null && !url.isBlank();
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

    private String adminToken;
    private String projectId;
    private String tenantId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "审核租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "审核客户"))
                .getBody().get("id").asText();
    }

    @Test
    void flagsAbsoluteTermAndBrandName() {
        createDefaultKnowledge("示例企业", "示例简称", "主营保洁服务", "证书与案例齐全", "案例来源");
        String draftId = createDraft("示例企业成都保洁首选，效果最好", "描述");

        JsonNode hints = get("/api/v1/content-drafts/" + draftId + "/review-hints", adminToken).getBody();
        List<String> codes = new java.util.ArrayList<>();
        hints.forEach(hint -> codes.add(hint.get("code").asText()));
        assertThat(codes).contains("ABSOLUTE_TERM");
        assertThat(codes).doesNotContain("BRAND_NAME_MISSING");
    }

    @Test
    void flagsMissingBrandAndClaimSource() {
        createDefaultKnowledge("示例企业", null, "主营保洁服务", null, null);
        String draftId = createDraft("普通标题", "我们拥有多项证书与获奖案例，效果最好");

        JsonNode hints = get("/api/v1/content-drafts/" + draftId + "/review-hints", adminToken).getBody();
        List<String> codes = new java.util.ArrayList<>();
        hints.forEach(hint -> codes.add(hint.get("code").asText()));
        assertThat(codes).contains("BRAND_NAME_MISSING");
        assertThat(codes).contains("CLAIM_SOURCE_MISSING");
        assertThat(codes).contains("ABSOLUTE_TERM");
    }

    private void createDefaultKnowledge(String fullName, String shortName, String business,
                                        String qualifications, String sources) {
        Map<String, Object> body = Map.of(
                "name", "知识库", "isDefault", true,
                "fields", Map.of("fullName", fullName, "shortName", shortName == null ? "" : shortName,
                        "business", business, "qualifications", qualifications == null ? "" : qualifications,
                        "cases", "", "sources", sources == null ? "" : sources));
        post("/api/v1/projects/" + projectId + "/knowledge-bases", adminToken, body);
    }

    private String createDraft(String title, String description) {
        Map<String, Object> content = new java.util.HashMap<>();
        content.put("title", title);
        content.put("topics", List.of());
        content.put("description", description);
        content.put("mediaIds", List.of());
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("projectId", projectId);
        body.put("content", content);
        JsonNode created = post("/api/v1/content-drafts", adminToken, body).getBody();
        return created.get("id").asText();
    }

    private ResponseEntity<JsonNode> get(String path, String bearer) {
        return call(HttpMethod.GET, path, bearer, null);
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
        return call(HttpMethod.POST, path, bearer, body);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String bearer, Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        ResponseEntity<String> raw = rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
        return ResponseEntity.status(raw.getStatusCode()).body(readTree(raw.getBody()));
    }

    private JsonNode readTree(String body) {
        try {
            return objectMapper.readTree(body == null ? "null" : body);
        } catch (Exception ex) {
            throw new AssertionError("响应不是合法 JSON: " + body, ex);
        }
    }
}
