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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.support.DbCleaner;

/**
 * 发布执行：自动通道认领并投递、人工通道回执、失败重试与跳过、计划完成回算。
 * 直接调用执行服务，不依赖 worker profile 的定时任务。
 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "geo.publish.max-attempts=1")
class PublishExecutionIntegrationTest {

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

    @Autowired
    PublishExecutionService execution;

    private String adminToken;
    private String projectId;
    private String tenantId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "执行租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "执行客户"))
                .getBody().get("id").asText();
    }

    @Test
    void workerDeliversDueItemAndCompletesPlan() {
        String accountId = registerAccount();
        createApprovedDraft("自动执行稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        List<PreviewRepository.ClaimedItem> claimed = execution.claimBatch(10);
        assertThat(claimed).hasSize(1);
        execution.execute(claimed.get(0));

        JsonNode record = records().get(0);
        assertThat(record.get("detail").get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(record.get("detail").get("attempts").asInt()).isEqualTo(1);
        assertThat(record.get("attempts").get(0).get("result").asText()).isEqualTo("SUCCEEDED");
        assertThat(record.get("attempts").get(0).get("externalId").asText()).startsWith("stub-");
        assertThat(get("/api/v1/publish-plans/" + planId, adminToken).getBody().get("status").asText())
                .isEqualTo("COMPLETED");
        assertThat(itemId).isNotBlank();
    }

    @Test
    void manualPlanWaitsForReceipt() {
        String accountId = registerAccount();
        createApprovedDraft("人工交付稿件");
        String planId = createPlan(accountId, "MANUAL");
        String itemId = confirmImmediatePlan(planId);

        assertThat(execution.claimBatch(10)).isEmpty();

        JsonNode updated = post("/api/v1/publish-items/" + itemId + "/receipt", adminToken, Map.of(
                "result", "SUCCEEDED", "receiptUrl", "https://receipt.example/manual-1",
                "note", "已在平台手动发布")).getBody();
        assertThat(updated.get("detail").get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(updated.get("detail").get("attempts").asInt()).isEqualTo(1);
        assertThat(updated.get("attempts").get(0).get("receiptUrl").asText())
                .isEqualTo("https://receipt.example/manual-1");
        assertThat(get("/api/v1/publish-plans/" + planId, adminToken).getBody().get("status").asText())
                .isEqualTo("COMPLETED");
    }

    @Test
    void failedItemCanBeRetriedOrSkipped() {
        String accountId = registerAccount();
        String draftId = createApprovedDraft("失败重试稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        // 稿件标题被清空后，替身通道投递失败
        jdbc.update("UPDATE content_revision SET title = '   ' WHERE draft_id = ?", draftId);
        List<PreviewRepository.ClaimedItem> claimed = execution.claimBatch(10);
        assertThat(claimed).hasSize(1);
        execution.execute(claimed.get(0));

        JsonNode failed = records().get(0).get("detail");
        assertThat(failed.get("status").asText()).isEqualTo("FAILED");
        assertThat(failed.get("lastError").asText()).contains("标题");

        ResponseEntity<JsonNode> retried = postRaw("/api/v1/publish-items/" + itemId + "/retry", adminToken,
                Map.of());
        assertThat(retried.getStatusCode().value()).isEqualTo(200);
        assertThat(retried.getBody().get("detail").get("status").asText()).isEqualTo("PENDING");

        ResponseEntity<JsonNode> skipped = postRaw("/api/v1/publish-items/" + itemId + "/skip", adminToken,
                Map.of());
        assertThat(skipped.getStatusCode().value()).isEqualTo(200);
        assertThat(skipped.getBody().get("detail").get("status").asText()).isEqualTo("SKIPPED");
        assertThat(get("/api/v1/publish-plans/" + planId, adminToken).getBody().get("status").asText())
                .isEqualTo("COMPLETED");
    }

    @Test
    void autoItemRejectsManualReceipt() {
        String accountId = registerAccount();
        createApprovedDraft("自动回执校验");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        ResponseEntity<JsonNode> response = postRaw("/api/v1/publish-items/" + itemId + "/receipt", adminToken,
                Map.of("result", "SUCCEEDED"));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
    }

    private String confirmImmediatePlan(String planId) {
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        assertThat(preview.get("candidateCount").asInt()).isEqualTo(1);
        JsonNode confirmed = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of()).getBody();
        assertThat(confirmed.get("createdItems").asInt()).isEqualTo(1);
        return confirmed.get("items").get(0).get("id").asText();
    }

    private JsonNode records() {
        return get("/api/v1/publish-records?projectId=" + projectId, adminToken).getBody();
    }

    private String registerAccount() {
        return post("/api/v1/channel-accounts/manual", adminToken, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "exec-" + System.nanoTime(),
                "displayName", "执行账号", "dailyLimit", 5)).getBody().get("id").asText();
    }

    private String createApprovedDraft(String title) {
        String draftId = java.util.UUID.randomUUID().toString();
        String revisionId = java.util.UUID.randomUUID().toString();
        String memberId = jdbc.queryForObject("SELECT id FROM tenant_member WHERE tenant_id = ? AND username = 'admin'",
                String.class, tenantId);
        jdbc.update("INSERT INTO content_draft (id, tenant_id, project_id, title, current_revision, "
                        + "approved_revision, status, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 1, 1, 'APPROVED', ?, NOW(6), NOW(6))",
                draftId, tenantId, projectId, title, memberId);
        jdbc.update("INSERT INTO content_revision (id, draft_id, tenant_id, project_id, version_no, title, topics, "
                        + "description, media_ids, promotion_area, content_hash, created_by, created_at) "
                        + "VALUES (?, ?, ?, ?, 1, ?, JSON_ARRAY(), '描述', JSON_ARRAY(), NULL, REPEAT('b', 64), ?, NOW(6))",
                revisionId, draftId, tenantId, projectId, title, memberId);
        return draftId;
    }

    private String createPlan(String accountId, String mode) {
        return post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "执行计划-" + mode, "purpose", "PRODUCTION",
                "contentType", "IMAGE_POST", "mode", mode, "timezone", "Asia/Shanghai",
                "schedule", Map.of("kind", "IMMEDIATE"),
                "selection", Map.of("accountIds", List.of(accountId), "imagesPerPost", 2,
                        "mediaReuse", "NO_REUSE_IN_PLAN"))).getBody().get("id").asText();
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
