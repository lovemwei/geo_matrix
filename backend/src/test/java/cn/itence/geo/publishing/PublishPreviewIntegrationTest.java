package cn.itence.geo.publishing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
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
 * 预览与确认：展开候选、冲突标注、确认落发布项与额度、版本变化与幂等重放。
 * 需要真实 MySQL；稿件与账号直接写库准备，避免依赖素材上传。
 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PublishPreviewIntegrationTest {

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
                "tenantName", "预览租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "预览客户", "displayName", "预览"))
                .getBody().get("id").asText();
    }

    @Test
    void previewExpandsSlotsAndConfirmCreatesItems() {
        String accountId = registerAccount(3);
        createApprovedDraft("稿件一");
        createApprovedDraft("稿件二");
        String planId = createPlan(List.of(accountId), 1);

        JsonNode preview = preview(planId);
        assertThat(preview.get("candidateCount").asInt()).isEqualTo(2);
        assertThat(preview.get("conflictCount").asInt()).isZero();
        assertThat(preview.get("candidates").get(0).get("draftId").asText()).isNotBlank();

        JsonNode confirmed = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of()).getBody();
        assertThat(confirmed.get("createdItems").asInt()).isEqualTo(2);
        assertThat(confirmed.get("skippedItems").asInt()).isZero();
        assertThat(confirmed.get("status").asText()).isEqualTo("CONFIRMED");

        JsonNode plan = get("/api/v1/publish-plans/" + planId, adminToken).getBody();
        assertThat(plan.get("status").asText()).isEqualTo("SCHEDULED");

        JsonNode items = get("/api/v1/publish-items?projectId=" + projectId, adminToken).getBody();
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("draftVersion").asInt()).isEqualTo(1);

        JsonNode quota = get("/api/v1/channel-accounts/" + accountId + "/quota", adminToken).getBody();
        assertThat(quota.get("used").asInt()).isZero();

        // 同一预览再次确认：预览已完成
        ResponseEntity<JsonNode> again = postRaw("/api/v1/publish-previews/" + preview.get("id").asText()
                + "/confirm", adminToken, Map.of());
        assertThat(again.getStatusCode().value()).isEqualTo(409);

        // 已确认的计划不可编辑
        ResponseEntity<JsonNode> edit = call(HttpMethod.PATCH, "/api/v1/publish-plans/" + planId, adminToken,
                Map.of("planRevision", 1, "name", "改名"));
        assertThat(edit.getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void previewMarksDisabledAccountAndConfirmRejectsAll() {
        String accountId = registerAccount(3);
        createApprovedDraft("稿件一");
        call(HttpMethod.PATCH, "/api/v1/channel-accounts/" + accountId, adminToken,
                Map.of("publishEnabled", false));
        String planId = createPlan(List.of(accountId), 1);

        JsonNode preview = preview(planId);
        assertThat(preview.get("conflictSummary").get("PUBLISH_DISABLED").asLong()).isEqualTo(2);

        ResponseEntity<JsonNode> confirm = postRaw("/api/v1/publish-previews/" + preview.get("id").asText()
                + "/confirm", adminToken, Map.of());
        assertThat(confirm.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void quotaMarksExtraCandidatesAndCapsItems() {
        String accountId = registerAccount(1);
        createApprovedDraft("稿件一");
        createApprovedDraft("稿件二");
        String planId = createPlan(List.of(accountId), 1);

        JsonNode preview = preview(planId);
        assertThat(preview.get("conflictSummary").get("QUOTA_INSUFFICIENT").asLong()).isEqualTo(1);

        JsonNode confirmed = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of("acceptedSkippedCandidateIds",
                        List.of(preview.get("candidates").get(1).get("index").asText()))).getBody();
        assertThat(confirmed.get("createdItems").asInt()).isEqualTo(1);
        assertThat(confirmed.get("skippedItems").asInt()).isEqualTo(1);
    }

    @Test
    void planChangeInvalidatesPreview() {
        String accountId = registerAccount(3);
        createApprovedDraft("稿件一");
        String planId = createPlan(List.of(accountId), 1);
        JsonNode preview = preview(planId);

        ResponseEntity<JsonNode> updated = call(HttpMethod.PATCH, "/api/v1/publish-plans/" + planId, adminToken,
                Map.of("planRevision", 1, "timezone", "Asia/Tokyo"));
        assertThat(updated.getStatusCode().value()).isEqualTo(200);

        ResponseEntity<JsonNode> confirm = postRaw("/api/v1/publish-previews/" + preview.get("id").asText()
                + "/confirm", adminToken, Map.of());
        assertThat(confirm.getStatusCode().value()).isEqualTo(409);
        assertThat(confirm.getBody().get("code").asText()).isEqualTo("PREVIEW_STALE");
    }

    @Test
    void confirmReplaysWithSameIdempotencyKey() {
        String accountId = registerAccount(3);
        createApprovedDraft("稿件一");
        createApprovedDraft("稿件二");
        String planId = createPlan(List.of(accountId), 1);
        String previewId = preview(planId).get("id").asText();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(adminToken);
        headers.set("Idempotency-Key", "confirm-once");
        ResponseEntity<String> first = rest.exchange("/api/v1/publish-previews/" + previewId + "/confirm",
                HttpMethod.POST, new HttpEntity<>(Map.of(), headers), String.class);
        ResponseEntity<String> second = rest.exchange("/api/v1/publish-previews/" + previewId + "/confirm",
                HttpMethod.POST, new HttpEntity<>(Map.of(), headers), String.class);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        assertThat(readTree(second.getBody())).isEqualTo(readTree(first.getBody()));

        Integer items = jdbc.queryForObject("SELECT COUNT(*) FROM publish_item WHERE plan_id = ?",
                Integer.class, planId);
        assertThat(items).isEqualTo(2);
    }

    @Test
    void noApprovedDraftsBlocksPreview() {
        String accountId = registerAccount(3);
        String planId = createPlan(List.of(accountId), 1);
        JsonNode preview = preview(planId);
        assertThat(preview.get("conflictSummary").get("NO_DRAFT").asLong()).isEqualTo(2);
    }

    private String registerAccount(int dailyLimit) {
        return post("/api/v1/channel-accounts/manual", adminToken, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "acct-" + System.nanoTime(),
                "displayName", "抖音账号", "dailyLimit", dailyLimit)).getBody().get("id").asText();
    }

    /** 直接写库准备已通过稿件：预览只关心 APPROVED 与 approved_revision。 */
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
                        + "VALUES (?, ?, ?, ?, 1, ?, JSON_ARRAY(), '描述', JSON_ARRAY(), NULL, REPEAT('a', 64), ?, NOW(6))",
                revisionId, draftId, tenantId, projectId, title, memberId);
    }

    private String createPlan(List<String> accountIds, int days) {
        LocalDate start = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).plusDays(1);
        JsonNode plan = post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "预览计划", "purpose", "PRODUCTION",
                "contentType", "IMAGE_POST", "mode", "MANUAL", "timezone", "Asia/Shanghai",
                "schedule", Map.of("kind", "RECURRING", "startDate", start.toString(),
                        "endDate", start.plusDays(days - 1).toString(), "dailyTimes", List.of("10:00", "14:00")),
                "selection", Map.of("accountIds", accountIds, "imagesPerPost", 2,
                        "mediaReuse", "NO_REUSE_IN_PLAN"))).getBody();
        return plan.get("id").asText();
    }

    private JsonNode preview(String planId) {
        ResponseEntity<JsonNode> response = post("/api/v1/publish-plans/" + planId + "/preview", adminToken,
                Map.of());
        assertThat(response.getStatusCode().value())
                .as("预览应返回 201，实际响应: " + response.getBody())
                .isEqualTo(201);
        return response.getBody();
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
