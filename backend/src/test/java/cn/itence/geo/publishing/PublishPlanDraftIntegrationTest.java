package cn.itence.geo.publishing;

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
 * 计划草稿在真实 MySQL 8.0.35 上的端到端验证：创建、按版本修改、并发版本冲突、
 * 运营/审核/管理员的权限边界与跨项目不可见。
 *
 * 与幂等集成测试相同：需设置 GEO_TEST_DB_URL/GEO_TEST_DB_USER/GEO_TEST_DB_PASSWORD，未设置自动跳过。
 * 每个用例前清空组织类数据，避免 bootstrap 只能执行一次的限制影响重复运行。
 */
@EnabledIf("testDatabaseConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PublishPlanDraftIntegrationTest {

    static boolean testDatabaseConfigured() {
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
    private String operatorToken;
    private String reviewerToken;
    private String projectId;

    @BeforeEach
    void resetData() {
        DbCleaner.cleanBusinessData(jdbc);

        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "测试租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = login("admin", "Admin@12345");
        String tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        String operatorId = createMember(tenantId, "op1", "运营甲", "Operator@123", "OPERATOR");
        String reviewerId = createMember(tenantId, "rev1", "审核乙", "Reviewer@123", "REVIEWER");
        projectId = post("/api/v1/projects", adminToken, Map.of(
                "name", "客户甲", "displayName", "甲", "members", List.of(
                        Map.of("memberId", operatorId, "role", "OPERATOR"),
                        Map.of("memberId", reviewerId, "role", "REVIEWER"))))
                .getBody().get("id").asText();
        operatorToken = login("op1", "Operator@123");
        reviewerToken = login("rev1", "Reviewer@123");
    }

    @Test
    void draftIsCreatedWithRevisionOneAndSnapshot() {
        JsonNode plan = createPlan().getBody();

        assertThat(plan.get("revision").asInt()).isEqualTo(1);
        assertThat(plan.get("status").asText()).isEqualTo("DRAFT");
        assertThat(plan.get("timezone").asText()).isEqualTo("Asia/Shanghai");
        assertThat(plan.get("schedule").get("kind").asText()).isEqualTo("RECURRING");
        assertThat(plan.get("selection").get("imagesPerPost").asInt()).isEqualTo(4);

        Long versions = jdbc.queryForObject(
                "SELECT COUNT(*) FROM publish_plan_version WHERE plan_id = ?", Long.class, plan.get("id").asText());
        assertThat(versions).isEqualTo(1L);
        Long audits = jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_log WHERE action = 'plan.created' AND entity_id = ?",
                Long.class, plan.get("id").asText());
        assertThat(audits).isEqualTo(1L);
    }

    @Test
    void eachUpdateIncrementsRevisionAndAppendsVersion() {
        String planId = createPlan().getBody().get("id").asText();

        JsonNode updated = patchPlan(planId, Map.of("planRevision", 1, "name", "客户甲-家政-第二批")).getBody();
        assertThat(updated.get("revision").asInt()).isEqualTo(2);
        assertThat(updated.get("name").asText()).isEqualTo("客户甲-家政-第二批");
        assertThat(updated.get("schedule").get("dailyTimes")).hasSize(2);

        JsonNode versions = get("/api/v1/publish-plans/" + planId + "/versions", adminToken).getBody();
        assertThat(versions).hasSize(2);
        assertThat(versions.get(0).get("revision").asInt()).isEqualTo(2);
        assertThat(versions.get(1).get("snapshot").get("name").asText()).isEqualTo("客户甲-家政-首版");
    }

    @Test
    void staleRevisionIsRejectedWithConflict() {
        String planId = createPlan().getBody().get("id").asText();
        patchPlan(planId, Map.of("planRevision", 1, "name", "第一改"));

        ResponseEntity<JsonNode> stale = patchPlan(planId, Map.of("planRevision", 1, "name", "过期改"));
        assertThat(stale.getStatusCode().value()).isEqualTo(409);
        assertThat(stale.getBody().get("code").asText()).isEqualTo("PLAN_REVISION_STALE");
        assertThat(stale.getBody().get("message").asText()).contains("2");
    }

    @Test
    void reviewerCannotEditDraftButCanRead() {
        String planId = createPlan().getBody().get("id").asText();

        ResponseEntity<JsonNode> denied = patch("/api/v1/publish-plans/" + planId, reviewerToken,
                Map.of("planRevision", 1, "name", "审核人改稿"));
        assertThat(denied.getStatusCode().value()).isEqualTo(403);
        assertThat(denied.getBody().get("code").asText()).isEqualTo("PERMISSION_DENIED");

        assertThat(get("/api/v1/publish-plans/" + planId, reviewerToken).getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void invalidScheduleAndTimezoneAreValidationErrors() {
        ResponseEntity<JsonNode> badTimezone = post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "坏时区", "timezone", "UTC+8"));
        assertThat(badTimezone.getStatusCode().value()).isEqualTo(400);
        assertThat(badTimezone.getBody().get("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(badTimezone.getBody().get("message").asText()).contains("IANA");

        ResponseEntity<JsonNode> badTimes = post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "坏时点",
                "schedule", Map.of("kind", "RECURRING", "startDate", "2026-12-03", "endDate", "2026-12-05",
                        "dailyTimes", List.of("25:00"))));
        assertThat(badTimes.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void planOfOtherProjectInvisibleToOperator() {
        String otherProject = post("/api/v1/projects", adminToken,
                Map.of("name", "客户乙", "displayName", "乙")).getBody().get("id").asText();
        String planId = post("/api/v1/publish-plans", adminToken,
                Map.of("projectId", otherProject, "name", "乙计划")).getBody().get("id").asText();

        assertThat(get("/api/v1/publish-plans/" + planId, operatorToken).getStatusCode().value()).isEqualTo(404);
        assertThat(get("/api/v1/publish-plans?projectId=" + otherProject, operatorToken)
                .getStatusCode().value()).isEqualTo(404);

        JsonNode visible = get("/api/v1/publish-plans", operatorToken).getBody();
        assertThat(visible).isEmpty();
    }

    @Test
    void trialPlanRejectsMultipleAccounts() {
        ResponseEntity<JsonNode> response = post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "试发", "purpose", "TRIAL",
                "selection", Map.of("accountIds", List.of("a1", "a2"))));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().get("message").asText()).contains("试发计划");
    }

    @Test
    void projectWithoutMembersCanBeCreated() {
        // 回归：审计明细曾对空成员列表抛 NPE，导致无成员的建项目请求 500
        ResponseEntity<JsonNode> created = post("/api/v1/projects", adminToken,
                Map.of("name", "无成员客户", "displayName", "无成员"));
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        assertThat(created.getBody().get("members")).isEmpty();
    }

    private ResponseEntity<JsonNode> createPlan() {
        return post("/api/v1/publish-plans", operatorToken, Map.of(
                "projectId", projectId,
                "name", "客户甲-家政-首版",
                "purpose", "PRODUCTION",
                "contentType", "IMAGE_POST",
                "mode", "MANUAL",
                "schedule", Map.of("kind", "RECURRING", "startDate", "2026-12-03",
                        "endDate", "2026-12-05", "dailyTimes", List.of("16:00", "09:00")),
                "selection", Map.of("accountGroupId", "group-1", "imagesPerPost", 4,
                        "mediaReuse", "NO_REUSE_IN_PLAN")));
    }

    private ResponseEntity<JsonNode> patchPlan(String planId, Map<String, Object> body) {
        return patch("/api/v1/publish-plans/" + planId, operatorToken, body);
    }

    private String createMember(String tenantId, String username, String displayName,
                                String password, String role) {
        return post("/api/v1/tenants/" + tenantId + "/members", adminToken, Map.of(
                "username", username, "displayName", displayName, "password", password, "role", role))
                .getBody().get("id").asText();
    }

    private String login(String username, String password) {
        return post("/api/v1/auth/login", null, Map.of("username", username, "password", password))
                .getBody().get("token").asText();
    }

    private ResponseEntity<JsonNode> get(String path, String token) {
        return call(HttpMethod.GET, path, token, null);
    }

    private ResponseEntity<JsonNode> post(String path, String token, Map<String, Object> body) {
        return call(HttpMethod.POST, path, token, body);
    }

    private ResponseEntity<JsonNode> patch(String path, String token, Map<String, Object> body) {
        return call(HttpMethod.PATCH, path, token, body);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String token,
                                          Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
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