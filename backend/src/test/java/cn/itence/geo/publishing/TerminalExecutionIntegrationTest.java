package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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

/** P2 终端执行：配对、心跳、启动、认领、发送许可、回传与故障恢复（设计文档 §9.2、A07、A08）。 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TerminalExecutionIntegrationTest {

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
                "tenantName", "终端租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "终端客户"))
                .getBody().get("id").asText();
    }

    @Test
    void pairStartClaimBeginAndReportAreIdempotent() {
        String accountId = registerAccount();
        String planId = terminalPlan(accountId);
        JsonNode confirmed = confirm(planId);
        String itemId = confirmed.get("items").get(0).get("id").asText();
        assertThat(get("/api/v1/publish-plans/" + planId, adminToken).getBody().get("status").asText())
                .isEqualTo("READY");

        JsonNode code = issuePairCode(accountId);
        JsonNode paired = pair(code.get("code").asText(), "运营终端-1", "WINDOWS", "1.2.0");
        String deviceId = paired.get("deviceId").asText();
        String token = paired.get("token").asText();
        assertThat(paired.get("accountIds").size()).isEqualTo(1);

        // 同一配对码只能使用一次
        assertThat(pairRaw(code.get("code").asText(), "重复终端").getStatusCode().value()).isEqualTo(409);

        JsonNode heartbeat = device("/api/v1/executors/heartbeat", token,
                Map.of("version", "1.2.0", "state", "ONLINE")).getBody();
        assertThat(heartbeat.get("upgradeRequired").asBoolean()).isFalse();

        // A07：确认后未启动的计划不认领
        assertThat(device("/api/v1/executors/claim", token, Map.of("limit", 5)).getBody().size()).isZero();

        assertThat(post("/api/v1/publish-plans/" + planId + "/start", adminToken,
                Map.of("deviceId", deviceId)).getBody().get("status").asText()).isEqualTo("ACTIVE");
        // 重试启动不新增任务，也不重复记启动
        assertThat(post("/api/v1/publish-plans/" + planId + "/start", adminToken,
                Map.of("deviceId", deviceId)).getBody().get("status").asText()).isEqualTo("ACTIVE");

        JsonNode tasks = device("/api/v1/executors/claim", token, Map.of("limit", 5)).getBody();
        assertThat(tasks.size()).isEqualTo(1);
        assertThat(tasks.get(0).get("itemId").asText()).isEqualTo(itemId);
        String attemptId = tasks.get(0).get("attemptId").asText();
        assertThat(tasks.get(0).get("title").asText()).isEqualTo("终端稿件");

        JsonNode begun = device("/api/v1/publish-attempts/" + attemptId + "/begin", token, null).getBody();
        assertThat(begun.get("businessKey").asText()).startsWith("geo-" + itemId);

        Instant publishedAt = Instant.now();
        Map<String, Object> report = Map.of("outcome", "DELIVERED", "externalId", "work-1",
                "receiptUrl", "https://example.com/work-1", "publishedAt", publishedAt.toString());
        JsonNode reported = device("/api/v1/publish-attempts/" + attemptId + "/report", token, report).getBody();
        assertThat(reported.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(reported.get("duplicate").asBoolean()).isFalse();

        JsonNode duplicated = device("/api/v1/publish-attempts/" + attemptId + "/report", token, report).getBody();
        assertThat(duplicated.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(duplicated.get("duplicate").asBoolean()).isTrue();

        JsonNode item = itemFor(itemId);
        assertThat(item.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(item.get("publishedAt").isNull()).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM publish_attempt WHERE item_id = ? AND result = 'SUCCEEDED'",
                Integer.class, itemId)).isEqualTo(1);
        assertThat(get("/api/v1/publish-plans/" + planId, adminToken).getBody().get("status").asText())
                .isEqualTo("COMPLETED");
    }

    @Test
    void secondDeviceCannotClaimItemAlreadyLeased() {
        String accountId = registerAccount();
        String planId = terminalPlan(accountId);
        confirm(planId);
        String firstToken = pair(issuePairCode(accountId).get("code").asText(), "终端甲", "WINDOWS", "1.2.0")
                .get("token").asText();
        String secondToken = pair(issuePairCode(accountId).get("code").asText(), "终端乙", "WINDOWS", "1.2.0")
                .get("token").asText();
        device("/api/v1/executors/heartbeat", firstToken, Map.of("version", "1.2.0"));
        device("/api/v1/executors/heartbeat", secondToken, Map.of("version", "1.2.0"));
        String deviceId = deviceIdByName("终端乙");
        post("/api/v1/publish-plans/" + planId + "/start", adminToken, Map.of("deviceId", deviceId));

        assertThat(device("/api/v1/executors/claim", firstToken, Map.of("limit", 5)).getBody().size()).isEqualTo(1);
        assertThat(device("/api/v1/executors/claim", secondToken, Map.of("limit", 5)).getBody().size()).isZero();
    }

    @Test
    void revokedDeviceAndOfflineDeviceAreRefused() {
        String accountId = registerAccount();
        String planId = terminalPlan(accountId);
        confirm(planId);
        JsonNode paired = pair(issuePairCode(accountId).get("code").asText(), "待撤销终端", "WINDOWS", "1.2.0");
        String deviceId = paired.get("deviceId").asText();
        String token = paired.get("token").asText();

        // 未心跳即启动：设备不在线
        ResponseEntity<JsonNode> offlineStart = post("/api/v1/publish-plans/" + planId + "/start", adminToken,
                Map.of("deviceId", deviceId));
        assertThat(offlineStart.getStatusCode().value()).isEqualTo(409);
        assertThat(offlineStart.getBody().get("code").asText()).isEqualTo("EXECUTOR_DEVICE_NOT_READY");

        device("/api/v1/executors/heartbeat", token, Map.of("version", "1.2.0"));
        assertThat(post("/api/v1/publish-plans/" + planId + "/start", adminToken, Map.of("deviceId", deviceId))
                .getBody().get("status").asText()).isEqualTo("ACTIVE");

        post("/api/v1/executors/" + deviceId + "/revoke", adminToken, Map.of());
        ResponseEntity<JsonNode> revokedClaim = deviceRaw("/api/v1/executors/claim", token, Map.of("limit", 5));
        assertThat(revokedClaim.getStatusCode().value()).isEqualTo(401);
        assertThat(revokedClaim.getBody().get("code").asText()).isEqualTo("EXECUTOR_UNAUTHENTICATED");
    }

    @Test
    void lowVersionIsRefusedOnStartAndClaim() {
        String accountId = registerAccount();
        String planId = terminalPlan(accountId);
        confirm(planId);
        JsonNode paired = pair(issuePairCode(accountId).get("code").asText(), "旧版终端", "WINDOWS", "0.9.0");
        String deviceId = paired.get("deviceId").asText();
        String token = paired.get("token").asText();
        JsonNode heartbeat = device("/api/v1/executors/heartbeat", token, Map.of("version", "0.9.0")).getBody();
        assertThat(heartbeat.get("upgradeRequired").asBoolean()).isTrue();

        ResponseEntity<JsonNode> start = post("/api/v1/publish-plans/" + planId + "/start", adminToken,
                Map.of("deviceId", deviceId));
        assertThat(start.getStatusCode().value()).isEqualTo(409);
        assertThat(start.getBody().get("code").asText()).isEqualTo("EXECUTOR_VERSION_UNSUPPORTED");

        ResponseEntity<JsonNode> claim = deviceRaw("/api/v1/executors/claim", token, Map.of("limit", 5));
        assertThat(claim.getStatusCode().value()).isEqualTo(409);
        assertThat(claim.getBody().get("code").asText()).isEqualTo("EXECUTOR_VERSION_UNSUPPORTED");
    }

    @Test
    void lostDeviceAfterDispatchMovesItemToUnknownAndReconciles() {
        String accountId = registerAccount();
        String planId = terminalPlan(accountId);
        String itemId = confirm(planId).get("items").get(0).get("id").asText();
        JsonNode paired = pair(issuePairCode(accountId).get("code").asText(), "断线终端", "WINDOWS", "1.2.0");
        String deviceId = paired.get("deviceId").asText();
        String token = paired.get("token").asText();
        device("/api/v1/executors/heartbeat", token, Map.of("version", "1.2.0"));
        post("/api/v1/publish-plans/" + planId + "/start", adminToken, Map.of("deviceId", deviceId));
        JsonNode task = device("/api/v1/executors/claim", token, Map.of("limit", 5)).getBody().get(0);
        String attemptId = task.get("attemptId").asText();
        device("/api/v1/publish-attempts/" + attemptId + "/begin", token, null);

        // 设备发出后失联：租约过期由恢复扫描转待确认，且不再被重新认领
        jdbc.update("UPDATE publish_item SET lease_expires_at = DATE_SUB(NOW(6), INTERVAL 1 SECOND) WHERE id = ?",
                itemId);
        assertThat(execution.recoverExpired()).isGreaterThan(0);
        assertThat(itemFor(itemId).get("status").asText()).isEqualTo("UNKNOWN");
        assertThat(device("/api/v1/executors/claim", token, Map.of("limit", 5)).getBody().size()).isZero();

        JsonNode reconciled = post("/api/v1/publish-items/" + itemId + "/reconcile", adminToken, Map.of(
                "conclusion", "SUCCEEDED", "reason", "平台作品已确认", "externalId", "work-2",
                "publishedAt", Instant.now().toString())).getBody();
        assertThat(reconciled.get("detail").get("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void blockedReportKeepsItemAndAllowsExplicitRetry() {
        String accountId = registerAccount();
        String planId = terminalPlan(accountId);
        String itemId = confirm(planId).get("items").get(0).get("id").asText();
        JsonNode paired = pair(issuePairCode(accountId).get("code").asText(), "阻塞终端", "WINDOWS", "1.2.0");
        String deviceId = paired.get("deviceId").asText();
        String token = paired.get("token").asText();
        device("/api/v1/executors/heartbeat", token, Map.of("version", "1.2.0"));
        post("/api/v1/publish-plans/" + planId + "/start", adminToken, Map.of("deviceId", deviceId));
        String attemptId = device("/api/v1/executors/claim", token, Map.of("limit", 5)).getBody().get(0)
                .get("attemptId").asText();
        device("/api/v1/publish-attempts/" + attemptId + "/begin", token, null);

        // 阻塞原因必填
        ResponseEntity<JsonNode> missingReason = deviceRaw("/api/v1/publish-attempts/" + attemptId + "/report", token,
                Map.of("outcome", "BLOCKED"));
        assertThat(missingReason.getStatusCode().value()).isEqualTo(400);

        JsonNode blocked = device("/api/v1/publish-attempts/" + attemptId + "/report", token,
                Map.of("outcome", "BLOCKED", "note", "平台要求账号持有人身份验证")).getBody();
        assertThat(blocked.get("status").asText()).isEqualTo("BLOCKED");
        assertThat(jdbc.queryForObject("SELECT last_error FROM publish_item WHERE id = ?", String.class, itemId))
                .contains("身份验证");

        JsonNode retried = post("/api/v1/publish-items/" + itemId + "/retry", adminToken, Map.of()).getBody();
        assertThat(retried.get("detail").get("status").asText()).isEqualTo("PENDING");
        assertThat(device("/api/v1/executors/claim", token, Map.of("limit", 5)).getBody().size()).isEqualTo(1);
    }

    @Test
    void concurrentClaimsHandOutTheItemOnlyOnce() throws Exception {
        String accountId = registerAccount();
        String planId = terminalPlan(accountId);
        String itemId = confirm(planId).get("items").get(0).get("id").asText();
        JsonNode first = pair(issuePairCode(accountId).get("code").asText(), "并发终端甲", "WINDOWS", "1.2.0");
        JsonNode second = pair(issuePairCode(accountId).get("code").asText(), "并发终端乙", "WINDOWS", "1.2.0");
        String firstToken = first.get("token").asText();
        String secondToken = second.get("token").asText();
        device("/api/v1/executors/heartbeat", firstToken, Map.of("version", "1.2.0"));
        device("/api/v1/executors/heartbeat", secondToken, Map.of("version", "1.2.0"));
        post("/api/v1/publish-plans/" + planId + "/start", adminToken,
                Map.of("deviceId", first.get("deviceId").asText()));

        // 两台终端同时认领：行锁加 SKIP LOCKED，只让一方拿到，另一方立刻拿到空列表而不是等锁
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch gate = new CountDownLatch(1);
        try {
            List<Future<JsonNode>> futures = new ArrayList<>();
            for (String token : List.of(firstToken, secondToken)) {
                futures.add(pool.submit(() -> {
                    gate.await();
                    return device("/api/v1/executors/claim", token, Map.of("limit", 5)).getBody();
                }));
            }
            gate.countDown();
            int total = 0;
            Set<String> claimedItems = new HashSet<>();
            for (Future<JsonNode> future : futures) {
                for (JsonNode task : future.get(30, TimeUnit.SECONDS)) {
                    total++;
                    claimedItems.add(task.get("itemId").asText());
                }
            }
            assertThat(total).isEqualTo(1);
            assertThat(claimedItems).containsExactly(itemId);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void dispatchLeaseCanBeExtendedOnlyWhileDispatching() {
        String accountId = registerAccount();
        String planId = terminalPlan(accountId);
        confirm(planId);
        JsonNode paired = pair(issuePairCode(accountId).get("code").asText(), "续租终端", "WINDOWS", "1.2.0");
        String deviceId = paired.get("deviceId").asText();
        String token = paired.get("token").asText();
        device("/api/v1/executors/heartbeat", token, Map.of("version", "1.2.0"));
        post("/api/v1/publish-plans/" + planId + "/start", adminToken, Map.of("deviceId", deviceId));
        JsonNode task = device("/api/v1/executors/claim", token, Map.of("limit", 5)).getBody().get(0);
        String attemptId = task.get("attemptId").asText();
        String itemId = task.get("itemId").asText();

        JsonNode begun = device("/api/v1/publish-attempts/" + attemptId + "/begin", token, null).getBody();
        Instant begunExpiry = Instant.parse(begun.get("leaseExpiresAt").asText());

        // 发布耗时超过默认租约：续租只延长到期时间，不改状态、不增尝试
        JsonNode extended = device("/api/v1/publish-attempts/" + attemptId + "/extend", token, null).getBody();
        assertThat(Instant.parse(extended.get("leaseExpiresAt").asText())).isAfter(begunExpiry);
        assertThat(itemFor(itemId).get("status").asText()).isEqualTo("DISPATCHING");

        device("/api/v1/publish-attempts/" + attemptId + "/report", token,
                Map.of("outcome", "DELIVERED", "externalId", "work-extend"));
        ResponseEntity<JsonNode> afterReport = deviceRaw("/api/v1/publish-attempts/" + attemptId + "/extend", token,
                null);
        assertThat(afterReport.getStatusCode().value()).isEqualTo(409);
    }

    // ------------------------------------------------------------------ 辅助

    private JsonNode issuePairCode(String accountId) {
        return post("/api/v1/executors/pair-codes", adminToken, Map.of("projectId", projectId,
                "accountIds", List.of(accountId))).getBody();
    }

    private JsonNode pair(String code, String name, String platform, String version) {
        ResponseEntity<JsonNode> response = pairRaw(code, name, platform, version);
        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        return response.getBody();
    }

    private ResponseEntity<JsonNode> pairRaw(String code, String name) {
        return pairRaw(code, name, "WINDOWS", "1.2.0");
    }

    private ResponseEntity<JsonNode> pairRaw(String code, String name, String platform, String version) {
        return call(HttpMethod.POST, "/api/v1/executors/pair", null, null,
                Map.of("code", code, "name", name, "platform", platform, "version", version));
    }

    private String registerAccount() {
        return post("/api/v1/channel-accounts/manual", adminToken, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "terminal-" + System.nanoTime(),
                "displayName", "终端账号", "dailyLimit", 5)).getBody().get("id").asText();
    }

    private String terminalPlan(String accountId) {
        String planId = post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "终端计划", "purpose", "PRODUCTION", "contentType", "IMAGE_POST",
                "mode", "TERMINAL", "timezone", "Asia/Shanghai",
                "schedule", Map.of("kind", "IMMEDIATE"),
                "selection", Map.of("accountIds", List.of(accountId), "imagesPerPost", 2,
                        "mediaReuse", "NO_REUSE_IN_PLAN"))).getBody().get("id").asText();
        createApprovedDraft("终端稿件");
        return planId;
    }

    private JsonNode confirm(String planId) {
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        assertThat(preview.get("candidateCount").asInt()).isEqualTo(1);
        return post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm", adminToken, Map.of())
                .getBody();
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
                        + "VALUES (?, ?, ?, ?, 1, ?, JSON_ARRAY(), '描述', JSON_ARRAY(), NULL, REPEAT('c', 64), ?, NOW(6))",
                revisionId, draftId, tenantId, projectId, title, memberId);
    }

    private String deviceIdByName(String name) {
        for (JsonNode node : get("/api/v1/executors?projectId=" + projectId, adminToken).getBody()) {
            if (name.equals(node.get("name").asText())) {
                return node.get("id").asText();
            }
        }
        throw new AssertionError("设备未找到: " + name);
    }

    private JsonNode itemFor(String itemId) {
        JsonNode rows = get("/api/v1/publish-items?projectId=" + projectId, adminToken).getBody();
        for (JsonNode node : rows) {
            if (itemId.equals(node.get("id").asText())) {
                return node;
            }
        }
        throw new AssertionError("发布项未找到: " + itemId);
    }

    private ResponseEntity<JsonNode> get(String path, String bearer) {
        return call(HttpMethod.GET, path, bearer, null, null);
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
        return call(HttpMethod.POST, path, bearer, null, body);
    }

    private ResponseEntity<JsonNode> device(String path, String token, Map<String, Object> body) {
        ResponseEntity<JsonNode> response = deviceRaw(path, token, body);
        assertThat(response.getStatusCode().is2xxSuccessful()).as(String.valueOf(response.getBody())).isTrue();
        return response;
    }

    private ResponseEntity<JsonNode> deviceRaw(String path, String token, Map<String, Object> body) {
        return call(HttpMethod.POST, path, null, token, body);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String bearer, String executorToken,
                                          Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        if (executorToken != null) {
            headers.set(ExecutorDeviceService.TOKEN_HEADER, executorToken);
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
