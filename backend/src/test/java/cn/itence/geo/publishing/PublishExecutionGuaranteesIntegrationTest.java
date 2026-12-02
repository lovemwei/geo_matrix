package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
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
 * 发布执行保障与交付补全：租约恢复、发送许可、结果未知对账、事件去重、
 * 凭证生命周期、批量回执与审核辅助（A08 服务端等价、A11、A09）。
 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PublishExecutionGuaranteesIntegrationTest {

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

    @Autowired
    PreviewRepository items;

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
    void simulatedSuccessLeavesActualPublishTimeEmpty() {
        String accountId = registerAccount("exec-ok-" + System.nanoTime());
        createApprovedDraft("成功稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        List<PreviewRepository.ClaimedItem> claimed = execution.claimBatch(10);
        assertThat(claimed).hasSize(1);
        execution.execute(claimed.get(0));

        var detail = items.findItemDetail(itemId);
        assertThat(detail.status()).isEqualTo("SUCCEEDED");
        assertThat(detail.publishedAt()).isNull();
        assertThat(detail.searchEvidenceCount()).isZero();
    }

    @Test
    void unknownResultWaitsForReconcileAndDedupsLateReceipt() {
        String accountId = registerAccount("exec-unknown-" + System.nanoTime() + "__unknown");
        createApprovedDraft("结果未知稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        List<PreviewRepository.ClaimedItem> claimed = execution.claimBatch(10);
        assertThat(claimed).hasSize(1);
        execution.execute(claimed.get(0));
        assertThat(items.findItemDetail(itemId).status()).isEqualTo("UNKNOWN");

        ResponseEntity<JsonNode> reconciled = post("/api/v1/publish-items/" + itemId + "/reconcile", adminToken,
                Map.of("conclusion", "SUCCEEDED", "reason", "人工核对平台已发布",
                        "receiptUrl", "https://receipt.example/unknown-1"));
        assertThat(reconciled.getStatusCode().value()).isEqualTo(200);
        assertThat(reconciled.getBody().get("detail").get("status").asText()).isEqualTo("SUCCEEDED");

        // 事件去重：同一事件标识重复归并只落一次
        PreviewRepository.ClaimedItem replay = claimed.get(0);
        int before = items.listAttempts(itemId).size();
        items.reportSuccess(replay, "late-event-1", "stub-late", "https://receipt.example/late", null,
                null, java.time.Instant.now());
        items.reportSuccess(replay, "late-event-1", "stub-late", "https://receipt.example/late", null,
                null, java.time.Instant.now());
        assertThat(items.listAttempts(itemId)).hasSize(before);
    }

    @Test
    void expiredLeaseIsReleasedAndReclaimable() {
        String accountId = registerAccount("exec-lease-" + System.nanoTime());
        createApprovedDraft("租约稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        List<PreviewRepository.ClaimedItem> claimed = execution.claimBatch(10);
        assertThat(claimed).hasSize(1);
        assertThat(items.findItem(itemId).orElseThrow().status()).isEqualTo("LEASED");

        jdbc.update("UPDATE publish_item SET lease_expires_at = DATE_SUB(NOW(6), INTERVAL 1 MINUTE) WHERE id = ?",
                itemId);
        assertThat(execution.releaseExpiredLeases()).isEqualTo(1);
        var row = items.findItem(itemId).orElseThrow();
        assertThat(row.status()).isEqualTo("PENDING");
        assertThat(row.leaseOwner()).isNull();

        List<PreviewRepository.ClaimedItem> reclaimed = execution.claimBatch(10);
        assertThat(reclaimed).hasSize(1);
        assertThat(reclaimed.get(0).leaseEpoch()).isEqualTo(2);
    }

    @Test
    void timeoutDispatchBecomesUnknown() {
        String accountId = registerAccount("exec-timeout-" + System.nanoTime());
        createApprovedDraft("超时稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        List<PreviewRepository.ClaimedItem> claimed = execution.claimBatch(10);
        assertThat(claimed).hasSize(1);
        jdbc.update("UPDATE publish_item SET status = 'DISPATCHING', dispatched_at = "
                + "DATE_SUB(NOW(6), INTERVAL 5 MINUTE), lease_expires_at = DATE_SUB(NOW(6), INTERVAL 1 MINUTE) "
                + "WHERE id = ?", itemId);

        assertThat(execution.recoverExpired()).isGreaterThanOrEqualTo(1);
        assertThat(items.findItemDetail(itemId).status()).isEqualTo("UNKNOWN");
    }

    @Test
    @EnabledIf("s3Configured")
    void evidenceLifecycleStoresSearchScreenshot() {
        String accountId = registerAccount("exec-evidence-" + System.nanoTime());
        createApprovedDraft("凭证稿件");
        String planId = createPlan(accountId, "SERVER_ON_DUE");
        String itemId = confirmImmediatePlan(planId);

        byte[] screenshot = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
        var evidence = postMultipart("/api/v1/publish-items/" + itemId + "/evidence", adminToken,
                Map.of("kind", "SEARCH", "keyword", "成都保洁", "channel", "DOUYIN", "region", "成都",
                        "source", "MANUAL", "note", "搜索截图"), screenshot);
        assertThat(evidence.getStatusCode().value()).isEqualTo(200);
        String evidenceId = evidence.getBody().get("id").asText();

        var listed = get("/api/v1/publish-items/" + itemId + "/evidence", adminToken).getBody();
        assertThat(listed.size()).isGreaterThanOrEqualTo(1);
        boolean found = false;
        for (JsonNode node : listed) {
            if ("成都保洁".equals(node.get("keyword").asText())) {
                found = true;
            }
        }
        assertThat(found).isTrue();
        assertThat(items.findItemDetail(itemId).searchEvidenceCount()).isGreaterThanOrEqualTo(1);

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(adminToken);
        var downloaded = rest.exchange("/api/v1/publish-evidence/" + evidenceId + "/download",
                HttpMethod.GET, new HttpEntity<>(headers), byte[].class);
        assertThat(downloaded.getStatusCode().value()).isEqualTo(200);
        assertThat(downloaded.getBody()).isEqualTo(screenshot);

        assertThat(call(HttpMethod.DELETE, "/api/v1/publish-evidence/" + evidenceId, adminToken, null)
                .getStatusCode().value()).isEqualTo(200);
        assertThat(get("/api/v1/publish-items/" + itemId + "/evidence", adminToken).getBody()).isEmpty();
    }

    @Test
    void batchReceiptAppliesToMultipleManualItems() {
        String accountA = registerAccount("exec-batch-a-" + System.nanoTime());
        String accountB = registerAccount("exec-batch-b-" + System.nanoTime());
        createApprovedDraft("批量稿件一");
        createApprovedDraft("批量稿件二");
        String planId = post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "批量人工计划", "purpose", "PRODUCTION",
                "contentType", "IMAGE_POST", "mode", "MANUAL", "timezone", "Asia/Shanghai",
                "schedule", Map.of("kind", "IMMEDIATE"),
                "selection", Map.of("accountIds", List.of(accountA, accountB), "imagesPerPost", 2,
                        "mediaReuse", "NO_REUSE_IN_PLAN"))).getBody().get("id").asText();
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        assertThat(preview.get("candidateCount").asInt()).isEqualTo(2);
        JsonNode confirmed = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of()).getBody();
        assertThat(confirmed.get("createdItems").asInt()).isEqualTo(2);
        String itemId = confirmed.get("items").get(0).get("id").asText();
        String itemId2 = confirmed.get("items").get(1).get("id").asText();

        ResponseEntity<JsonNode> batch = post("/api/v1/publish-items/batch-receipt", adminToken, Map.of(
                "itemIds", List.of(itemId, itemId2),
                "receipt", Map.of("result", "SUCCEEDED", "externalId", "work-batch-1",
                        "receiptUrl", "https://receipt.example/batch")));
        assertThat(batch.getStatusCode().value()).isEqualTo(200);
        assertThat(batch.getBody()).hasSize(2);
        assertThat(items.findItemDetail(itemId).status()).isEqualTo("SUCCEEDED");
        assertThat(items.findItemDetail(itemId2).status()).isEqualTo("SUCCEEDED");
    }

    private String confirmImmediatePlan(String planId) {
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        assertThat(preview.get("candidateCount").asInt()).isEqualTo(1);
        JsonNode confirmed = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of()).getBody();
        assertThat(confirmed.get("createdItems").asInt()).isEqualTo(1);
        return confirmed.get("items").get(0).get("id").asText();
    }

    private String registerAccount(String identifier) {
        return post("/api/v1/channel-accounts/manual", adminToken, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", identifier,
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

    static boolean s3Configured() {
        return List.of("GEO_S3_ENDPOINT", "GEO_S3_ACCESS_KEY", "GEO_S3_SECRET_KEY").stream()
                .map(System::getenv).allMatch(value -> value != null && !value.isBlank());
    }

    private ResponseEntity<JsonNode> postMultipart(String path, String bearer, Map<String, Object> fields,
                                                   byte[] screenshot) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        var multiValue = new org.springframework.util.LinkedMultiValueMap<String, Object>();
        fields.forEach((key, value) -> multiValue.add(key, value));
        multiValue.add("screenshot", new ByteArrayResource(screenshot) {
            @Override
            public String getFilename() {
                return "screenshot.png";
            }
        });
        ResponseEntity<String> raw = rest.exchange(path, HttpMethod.POST,
                new HttpEntity<>(multiValue, headers), String.class);
        return ResponseEntity.status(raw.getStatusCode()).body(readTree(raw.getBody()));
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
