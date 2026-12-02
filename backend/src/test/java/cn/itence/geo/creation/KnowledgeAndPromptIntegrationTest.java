package cn.itence.geo.creation;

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

import cn.itence.geo.support.DbCleaner;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 知识库与提示词在真实 MySQL 上的端到端验证：
 * 保存即新版本、默认库唯一、系统模板只读与复制、跨项目不可见。
 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class KnowledgeAndPromptIntegrationTest {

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

    private String token;
    private String projectId;
    private String otherProjectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);

        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "创作租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "知识库客户", "displayName", "知识库"))
                .getBody().get("id").asText();
        otherProjectId = post("/api/v1/projects", token, Map.of("name", "另一客户", "displayName", "另一"))
                .getBody().get("id").asText();
    }

    @Test
    void knowledgeSaveCreatesNewVersionAndKeepsHistory() {
        JsonNode created = post("/api/v1/projects/" + projectId + "/knowledge-bases", token, Map.of(
                "name", "主库", "isDefault", true,
                "fields", Map.of("fullName", "某某家政服务有限公司", "shortName", "某某家政",
                        "business", "保洁与家电清洗", "advantages", "十年经验、持证上岗",
                        "cases", "某小区 200 户开荒保洁", "sources", "企业官网"))).getBody();
        assertThat(created.get("currentVersion").asInt()).isEqualTo(1);
        assertThat(created.get("latest").get("shortName").asText()).isEqualTo("某某家政");
        assertThat(created.get("isDefault").asBoolean()).isTrue();
        String baseId = created.get("id").asText();

        JsonNode v2 = post("/api/v1/knowledge-bases/" + baseId + "/versions", token, Map.of(
                "fields", Map.of("advantages", "十年经验、持证上岗、30 分钟响应"))).getBody();
        assertThat(v2.get("currentVersion").asInt()).isEqualTo(2);
        assertThat(v2.get("latest").get("advantages").asText()).contains("30 分钟响应");
        assertThat(v2.get("latest").get("fullName").asText()).isEqualTo("某某家政服务有限公司");

        JsonNode versions = get("/api/v1/knowledge-bases/" + baseId + "/versions", token).getBody();
        assertThat(versions).hasSize(2);
        assertThat(versions.get(1).get("snapshot").get("advantages").asText()).isEqualTo("十年经验、持证上岗");
    }

    @Test
    void onlyOneDefaultKnowledgeBasePerProject() {
        String first = post("/api/v1/projects/" + projectId + "/knowledge-bases", token, Map.of(
                "name", "主库", "isDefault", true)).getBody().get("id").asText();
        String second = post("/api/v1/projects/" + projectId + "/knowledge-bases", token, Map.of(
                "name", "备库", "isDefault", true)).getBody().get("id").asText();

        JsonNode list = get("/api/v1/projects/" + projectId + "/knowledge-bases", token).getBody();
        long defaults = 0;
        for (JsonNode node : list) {
            if (node.get("isDefault").asBoolean()) defaults++;
        }
        assertThat(defaults).isEqualTo(1);
        assertThat(get("/api/v1/knowledge-bases/" + first, token).getBody().get("isDefault").asBoolean()).isFalse();
        assertThat(get("/api/v1/knowledge-bases/" + second, token).getBody().get("isDefault").asBoolean()).isTrue();
    }

    @Test
    void duplicateNameAndCrossProjectAreRejected() {
        post("/api/v1/projects/" + projectId + "/knowledge-bases", token, Map.of("name", "主库"));
        ResponseEntity<JsonNode> duplicate = postRaw("/api/v1/projects/" + projectId + "/knowledge-bases",
                token, Map.of("name", "主库"));
        assertThat(duplicate.getStatusCode().value()).isEqualTo(409);

        String other = post("/api/v1/projects/" + otherProjectId + "/knowledge-bases", token,
                Map.of("name", "别家库")).getBody().get("id").asText();
        String operatorToken = createOperatorAndLogin();
        assertThat(get("/api/v1/knowledge-bases/" + other, operatorToken).getStatusCode().value()).isEqualTo(404);
        assertThat(get("/api/v1/projects/" + otherProjectId + "/knowledge-bases", operatorToken)
                .getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void systemPromptsAreReadOnlyButCopyable() {
        JsonNode system = get("/api/v1/prompt-templates?projectId=" + projectId + "&type=TITLE", token).getBody();
        assertThat(system).isNotEmpty();
        assertThat(system.get(0).get("scope").asText()).isEqualTo("SYSTEM");
        String systemId = system.get(0).get("id").asText();

        ResponseEntity<JsonNode> denied = postRaw("/api/v1/prompt-templates/" + systemId + "/versions", token,
                Map.of("body", "改系统模板"));
        assertThat(denied.getStatusCode().value()).isEqualTo(403);
        assertThat(denied.getBody().get("code").asText()).isEqualTo("PERMISSION_DENIED");

        JsonNode copied = post("/api/v1/prompt-templates/" + systemId + "/copy", token,
                Map.of("projectId", projectId, "name", "我的标题模板")).getBody();
        assertThat(copied.get("scope").asText()).isEqualTo("PROJECT");
        assertThat(copied.get("currentVersion").asInt()).isEqualTo(1);
        assertThat(copied.get("body").asText()).isNotBlank();
    }

    @Test
    void projectPromptVersioningAndDuplicateName() {
        JsonNode created = post("/api/v1/prompt-templates", token, Map.of(
                "projectId", projectId, "name", "本地化标题", "type", "TITLE", "channel", "DOUYIN",
                "description", "加入本地词", "body", "基于{{brand}}生成 {{count}} 个标题",
                "variables", List.of("brand", "count"))).getBody();
        String templateId = created.get("id").asText();
        assertThat(created.get("currentVersion").asInt()).isEqualTo(1);

        JsonNode v2 = post("/api/v1/prompt-templates/" + templateId + "/versions", token, Map.of(
                "body", "基于{{brand}}与{{city}}生成 {{count}} 个标题")).getBody();
        assertThat(v2.get("currentVersion").asInt()).isEqualTo(2);
        assertThat(v2.get("variables")).hasSize(2);

        ResponseEntity<JsonNode> duplicate = postRaw("/api/v1/prompt-templates", token, Map.of(
                "projectId", projectId, "name", "本地化标题", "type", "TITLE", "body", "x"));
        assertThat(duplicate.getStatusCode().value()).isEqualTo(409);

        JsonNode list = get("/api/v1/prompt-templates?projectId=" + projectId + "&type=TITLE", token).getBody();
        boolean hasProject = false;
        for (JsonNode node : list) {
            if ("PROJECT".equals(node.get("scope").asText())) hasProject = true;
        }
        assertThat(hasProject).isTrue();
    }

    private String createOperatorAndLogin() {
        String tenantId = get("/api/v1/auth/me", token).getBody().get("tenantId").asText();
        post("/api/v1/tenants/" + tenantId + "/members", token, Map.of(
                "username", "op1", "displayName", "运营甲", "password", "Operator@123", "role", "OPERATOR"));
        return post("/api/v1/auth/login", null, Map.of("username", "op1", "password", "Operator@123"))
                .getBody().get("token").asText();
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