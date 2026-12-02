package cn.itence.geo.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

import cn.itence.geo.publishing.PreviewRepository;
import cn.itence.geo.support.DbCleaner;

/** 运行可见性、恢复演练与渠道回调重放（设计文档 §11）。 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MonitoringAndRecoveryIntegrationTest {

    private static final String WEBHOOK_SECRET = UUID.randomUUID().toString();

    static boolean dbConfigured() {
        String url = System.getenv("GEO_TEST_DB_URL");
        return url != null && !url.isBlank();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("GEO_TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("GEO_TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("GEO_TEST_DB_PASSWORD"));
        registry.add("geo.channel.webhook-secret", () -> WEBHOOK_SECRET);
    }

    @Autowired
    TestRestTemplate rest;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    cn.itence.geo.publishing.PublishExecutionService execution;

    @Autowired
    PreviewRepository items;

    private String adminToken;
    private String projectId;
    private String tenantId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "监控租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "监控客户"))
                .getBody().get("id").asText();
    }

    @Test
    void monitoringReportsQueueAccountsAndGrain() {
        String accountId = registerAccount();
        createApprovedDraft("监控稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        confirmImmediatePlan(planId);

        post("/api/v1/grain-wallet/grant", adminToken, Map.of("amount", 120));

        JsonNode metrics = get("/api/v1/monitoring?projectId=" + projectId, adminToken).getBody();
        assertThat(metrics.get("publish").get("statusCounts").get("PENDING").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(metrics.get("publish").get("queueBacklog").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(metrics.get("accounts").get("available").asLong()).isEqualTo(1);
        assertThat(metrics.get("grain").get("available").asLong()).isEqualTo(120);
        assertThat(metrics.get("creation").get("jobsTotal").asLong()).isZero();
        assertThat(metrics.get("channelEvents").get("total").asLong()).isZero();
    }

    @Test
    void recoveryDrillHandlesLeasesTimeoutRetryAndReplaysEvents() throws Exception {
        String accountId = registerAccount();
        createApprovedDraft("恢复稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        // 过期租约
        List<cn.itence.geo.publishing.PreviewRepository.ClaimedItem> claimed = execution.claimBatch(10);
        assertThat(claimed).hasSize(1);
        jdbc.update("UPDATE publish_item SET lease_expires_at = DATE_SUB(NOW(6), INTERVAL 1 MINUTE) WHERE id = ?",
                itemId);

        // 超时未归的发送项（独立账号，避免与首项同时段冲突）
        String timeoutAccount = registerAccount();
        String timeoutItemId = createSecondItem(timeoutAccount);
        jdbc.update("UPDATE publish_item SET status = 'DISPATCHING', dispatched_at = "
                + "DATE_SUB(NOW(6), INTERVAL 5 MINUTE) WHERE id = ?", timeoutItemId);

        // 到点的等待重试项（独立账号）
        String retryAccount = registerAccount();
        String retryItemId = createSecondItem(retryAccount);
        jdbc.update("UPDATE publish_item SET status = 'RETRY_WAIT', retry_after = "
                + "DATE_SUB(NOW(6), INTERVAL 1 MINUTE) WHERE id = ?", retryItemId);

        // 渠道回调：先入库，恢复演练重放
        String callbackItemId = createSecondItem(registerAccount());
        var callbackClaim = execution.claimBatch(10).get(0);
        assertThat(callbackClaim.id()).isEqualTo(callbackItemId);
        String businessKey = "geo-" + callbackItemId + "-" + callbackClaim.leaseEpoch();
        assertThat(items.beginDispatch(callbackItemId, callbackClaim.leaseEpoch(), businessKey, Instant.now(),
                Duration.ofMinutes(2))).isTrue();
        String publishedAt = "2026-01-01T08:30:00Z";
        String webhookBody = objectMapper.writeValueAsString(Map.of(
                "eventId", "evt-replay-1", "itemId", callbackItemId, "businessKey", businessKey, "result", "SUCCEEDED",
                "externalId", "work-replay-1", "receiptUrl", "https://receipt.example/replay-1", "publishedAt", publishedAt));
        ResponseEntity<JsonNode> webhook = postWebhook(webhookBody);
        assertThat(webhook.getStatusCode().value()).isEqualTo(200);
        assertThat(webhook.getBody().get("duplicate").asBoolean()).isFalse();
        ResponseEntity<JsonNode> duplicate = postWebhook(webhookBody);
        assertThat(duplicate.getBody().get("duplicate").asBoolean()).isTrue();

        JsonNode report = post("/api/v1/monitoring/recovery/drill", adminToken, Map.of()).getBody();
        assertThat(report.get("expiredLeases").asInt()).isEqualTo(1);
        assertThat(report.get("timeoutToUnknown").asInt()).isEqualTo(1);
        assertThat(report.get("retryRequeued").asInt()).isEqualTo(1);
        assertThat(report.get("eventsReplayed").asInt()).isEqualTo(1);
        assertThat(report.get("eventsRemaining").asInt()).isZero();

        assertThat(itemsFor(itemId).get("status").asText()).isEqualTo("PENDING");
        assertThat(itemsFor(timeoutItemId).get("status").asText()).isEqualTo("UNKNOWN");
        assertThat(itemsFor(retryItemId).get("status").asText()).isEqualTo("PENDING");
        assertThat(itemsFor(callbackItemId).get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(itemsFor(callbackItemId).get("publishedAt").asText()).isEqualTo(publishedAt);

        JsonNode verification = get("/api/v1/monitoring/recovery/verify", adminToken).getBody();
        assertThat(verification.get("grainConsistent").asBoolean()).isTrue();
        assertThat(verification.get("confirmedWorks").asLong()).isEqualTo(1);
        assertThat(verification.get("attemptMismatches").asLong()).isZero();
    }

    @Test
    void reconcileKeepsAttemptCountConsistent() {
        String accountId = registerAccount();
        createApprovedDraft("对账稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        List<cn.itence.geo.publishing.PreviewRepository.ClaimedItem> claimed = execution.claimBatch(10);
        assertThat(claimed).hasSize(1);
        jdbc.update("UPDATE publish_item SET status = 'UNKNOWN' WHERE id = ?", itemId);

        Map<String, Object> reconcileBody = new java.util.HashMap<>();
        reconcileBody.put("conclusion", "SUCCEEDED");
        reconcileBody.put("reason", "人工核对");
        reconcileBody.put("receiptUrl", "https://receipt.example/reconcile-1");
        ResponseEntity<JsonNode> reconciled = post("/api/v1/publish-items/" + itemId + "/reconcile", adminToken,
                reconcileBody);
        assertThat(reconciled.getStatusCode().value()).isEqualTo(200);
        assertThat(reconciled.getBody().get("detail").get("status").asText()).isEqualTo("SUCCEEDED");

        JsonNode verification = get("/api/v1/monitoring/recovery/verify", adminToken).getBody();
        assertThat(verification.get("attemptMismatches").asLong()).isZero();
        assertThat(verification.get("grainConsistent").asBoolean()).isTrue();
    }

    private JsonNode items() {
        return get("/api/v1/publish-items?projectId=" + projectId, adminToken).getBody();
    }

    private JsonNode itemsFor(String itemId) {
        JsonNode all = items();
        for (JsonNode node : all) {
            if (itemId.equals(node.get("id").asText())) {
                return node;
            }
        }
        throw new AssertionError("发布项未找到: " + itemId);
    }

    private String createSecondItem(String accountId) {
        createApprovedDraft("恢复稿件二");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        assertThat(preview.get("candidateCount").asInt()).isEqualTo(1);
        return confirmImmediatePlan(planId);
    }

    private String confirmImmediatePlan(String planId) {
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        JsonNode confirmed = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of()).getBody();
        assertThat(confirmed.get("items")).isNotNull();
        return confirmed.get("items").get(0).get("id").asText();
    }

    private String registerAccount() {
        return post("/api/v1/channel-accounts/manual", adminToken, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "mon-" + System.nanoTime(),
                "displayName", "监控账号", "dailyLimit", 5)).getBody().get("id").asText();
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

    private String createPlan(String accountId, String mode) {
        return post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "监控计划-" + mode, "purpose", "PRODUCTION",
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

    private ResponseEntity<JsonNode> postWebhook(String rawBody) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Signature", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((WEBHOOK_SECRET + rawBody).getBytes(StandardCharsets.UTF_8))));
        ResponseEntity<String> raw = rest.exchange("/api/v1/webhooks/channels/DOUYIN", HttpMethod.POST,
                new HttpEntity<>(rawBody, headers), String.class);
        return ResponseEntity.status(raw.getStatusCode()).body(readTree(raw.getBody()));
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
