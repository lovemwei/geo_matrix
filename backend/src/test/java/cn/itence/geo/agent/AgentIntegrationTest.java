package cn.itence.geo.agent;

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

/** 智能体中心端到端：建目录、同名冲突、分类与关键词检索、知识库归属与归档。 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AgentIntegrationTest {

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
    private String otherProjectId;
    private String knowledgeBaseId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "智能体租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "智能体客户")).getBody().get("id").asText();
        otherProjectId = post("/api/v1/projects", token, Map.of("name", "别家客户")).getBody().get("id").asText();
        knowledgeBaseId = post("/api/v1/projects/" + projectId + "/knowledge-bases", token, Map.of(
                "name", "主库", "isDefault", true,
                "fields", Map.of("fullName", "某某家政服务有限公司", "shortName", "某某家政"))).getBody()
                .get("id").asText();
    }

    @Test
    void createsSearchesAndArchivesAgent() {
        JsonNode created = post("/api/v1/agents", token, Map.of(
                "projectId", projectId, "name", "客服话术助手", "category", "客服",
                "description", "回答价格与预约问题",
                "systemPrompt", "你是家政公司客服，价格必须说明按面积与现场情况核算。",
                "knowledgeBaseIds", List.of(knowledgeBaseId))).getBody();
        assertThat(created.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(created.get("knowledgeBaseIds")).hasSize(1);
        String agentId = created.get("id").asText();

        post("/api/v1/agents", token, Map.of(
                "projectId", projectId, "name", "选题助手", "category", "创作",
                "systemPrompt", "你是选题编辑，给出 10 个本地生活类选题。"));

        JsonNode all = get("/api/v1/agents?projectId=" + projectId, token).getBody();
        assertThat(all).hasSize(2);

        JsonNode byCategory = get("/api/v1/agents?projectId=" + projectId + "&category=" + encode("客服"), token)
                .getBody();
        assertThat(byCategory).hasSize(1);
        assertThat(byCategory.get(0).get("name").asText()).isEqualTo("客服话术助手");

        JsonNode byKeyword = get("/api/v1/agents?projectId=" + projectId + "&keyword=" + encode("选题"), token)
                .getBody();
        assertThat(byKeyword).hasSize(1);

        JsonNode categories = get("/api/v1/agents/categories?projectId=" + projectId, token).getBody();
        assertThat(categories).extracting(JsonNode::asText).contains("客服", "创作");

        JsonNode archived = call(HttpMethod.PATCH, "/api/v1/agents/" + agentId, token, Map.of("archive", true))
                .getBody();
        assertThat(archived.get("status").asText()).isEqualTo("ARCHIVED");

        JsonNode active = get("/api/v1/agents?projectId=" + projectId, token).getBody();
        assertThat(active).hasSize(1);
        JsonNode withArchived = get("/api/v1/agents?projectId=" + projectId + "&status=ARCHIVED", token).getBody();
        assertThat(withArchived).hasSize(1);
    }

    @Test
    void rejectsDuplicateNameAndForeignKnowledgeBase() {
        Map<String, Object> body = Map.of(
                "projectId", projectId, "name", "重复名", "category", "客服",
                "systemPrompt", "提示词内容");
        assertThat(post("/api/v1/agents", token, body).getStatusCode().value()).isEqualTo(201);
        ResponseEntity<JsonNode> duplicate = postRaw("/api/v1/agents", token, body);
        assertThat(duplicate.getStatusCode().value()).isEqualTo(409);

        String foreignBase = post("/api/v1/projects/" + otherProjectId + "/knowledge-bases", token, Map.of(
                "name", "别家库")).getBody().get("id").asText();
        ResponseEntity<JsonNode> foreign = postRaw("/api/v1/agents", token, Map.of(
                "projectId", projectId, "name", "越界智能体", "category", "客服",
                "systemPrompt", "提示词", "knowledgeBaseIds", List.of(foreignBase)));
        assertThat(foreign.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void rejectsBlankPrompt() {
        ResponseEntity<JsonNode> response = postRaw("/api/v1/agents", token, Map.of(
                "projectId", projectId, "name", "缺提示词", "category", "客服", "systemPrompt", " "));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    private static String encode(String value) {
        return java.net.URLEncoder.encode(value, java.nio.charset.StandardCharsets.UTF_8);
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
