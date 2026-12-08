package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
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

/** P2 收尾：批量对账、批量重试与通知汇总（设计文档 §9.3）。 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BatchOperationsIntegrationTest {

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
                "tenantName", "批量租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "批量客户"))
                .getBody().get("id").asText();
    }

    @Test
    void batchReconcileAppliesToMultipleUnknownItems() {
        String accountA = registerAccount();
        String accountB = registerAccount();
        String itemOne = confirmOneItem(accountA, "UNKNOWN");
        String itemTwo = confirmOneItem(accountB, "UNKNOWN");

        ResponseEntity<JsonNode> response = post("/api/v1/publish-items/batch-reconcile", adminToken, Map.of(
                "items", List.of(
                        Map.of("itemId", itemOne, "conclusion", "SUCCEEDED", "reason", "人工核对已发布",
                                "externalId", "work-1", "receiptUrl", "https://receipt.example/1"),
                        Map.of("itemId", itemTwo, "conclusion", "SUCCEEDED", "reason", "人工核对已发布",
                                "externalId", "work-2", "receiptUrl", "https://receipt.example/2"))));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).hasSize(2);
        assertThat(itemsFor(itemOne).get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(itemsFor(itemTwo).get("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void batchRetryRequeuesMultipleFailedItems() {
        String accountA = registerAccount();
        String accountB = registerAccount();
        String itemOne = confirmOneItem(accountA, "FAILED");
        String itemTwo = confirmOneItem(accountB, "FAILED");

        ResponseEntity<JsonNode> response = post("/api/v1/publish-items/batch-retry", adminToken,
                Map.of("itemIds", List.of(itemOne, itemTwo)));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).hasSize(2);
        assertThat(itemsFor(itemOne).get("status").asText()).isEqualTo("PENDING");
        assertThat(itemsFor(itemTwo).get("status").asText()).isEqualTo("PENDING");
    }

    @Test
    void notificationsSummarizePublishAndAccountAlerts() {
        String accountId = registerAccount();
        String revokedId = registerAccount();
        confirmOneItem(accountId, "UNKNOWN");
        // 令牌已过期的账号应进入通知
        jdbc.update("UPDATE channel_account SET auth_expires_at = DATE_SUB(NOW(6), INTERVAL 1 DAY), "
                + "auth_token_ref = 'expired-ref' WHERE id = ?", accountId);
        // 已被撤销授权的账号同样要提醒，这类账号最需要处理
        jdbc.update("UPDATE channel_account SET auth_status = 'REVOKED' WHERE id = ?", revokedId);

        JsonNode notifications = get("/api/v1/monitoring/notifications?projectId=" + projectId, adminToken).getBody();
        assertThat(notifications.get("publish").get(0).get("count").asLong()).isGreaterThanOrEqualTo(1);
        JsonNode accounts = notifications.get("accounts");
        assertThat(accounts).hasSize(2);
        Map<String, String> levels = new java.util.HashMap<>();
        accounts.forEach(node -> levels.put(node.get("accountId").asText(), node.get("level").asText()));
        assertThat(levels.get(accountId)).isEqualTo("expired");
        assertThat(levels.get(revokedId)).isEqualTo("revoked");
    }

    private String confirmOneItem(String accountId, String status) {
        createApprovedDraft("批量稿件");
        String planId = post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "批量计划", "purpose", "PRODUCTION",
                "contentType", "IMAGE_POST", "mode", "SERVER_ON_DUE", "timezone", "Asia/Shanghai",
                "schedule", Map.of("kind", "SINGLE", "scheduledAt",
                        LocalDateTime.now(ZoneId.of("Asia/Shanghai")).plusHours(1)
                                .truncatedTo(ChronoUnit.MINUTES).toString()),
                "selection", Map.of("accountIds", List.of(accountId), "imagesPerPost", 2,
                        "mediaReuse", "NO_REUSE_IN_PLAN"))).getBody().get("id").asText();
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        String itemId = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of()).getBody().get("items").get(0).get("id").asText();
        jdbc.update("UPDATE publish_item SET status = ?, finished_at = NOW(6) WHERE id = ?", status, itemId);
        return itemId;
    }

    private JsonNode items() {
        return get("/api/v1/publish-items?projectId=" + projectId, adminToken).getBody();
    }

    private JsonNode itemsFor(String itemId) {
        for (JsonNode node : items()) {
            if (itemId.equals(node.get("id").asText())) {
                return node;
            }
        }
        throw new AssertionError("发布项未找到: " + itemId);
    }

    private String registerAccount() {
        return post("/api/v1/channel-accounts/manual", adminToken, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "batch-" + System.nanoTime(),
                "displayName", "批量账号", "dailyLimit", 5)).getBody().get("id").asText();
    }

    private void createApprovedDraft(String title) {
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
