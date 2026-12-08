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

/** P2 平台原生定时与视频去重（设计文档 §8.3、§6.6）。 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlatformNativeAndDedupIntegrationTest {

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
                "tenantName", "原生租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "原生客户"))
                .getBody().get("id").asText();
    }

    @Test
    void nativeScheduleSubmitsInWindowAndQueriesResult() {
        String accountId = registerAccount();
        createApprovedDraft("原生定时稿件");
        String planTime = LocalDateTime.now(ZoneId.of("Asia/Shanghai")).plusHours(1)
                .truncatedTo(ChronoUnit.MINUTES).toString();
        String planId = createNativePlan(accountId, planTime);

        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        assertThat(preview.get("candidateCount").asInt()).isEqualTo(1);
        JsonNode confirmed = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of()).getBody();
        String itemId = confirmed.get("items").get(0).get("id").asText();
        assertThat(confirmed.get("items").get(0).get("status").asText()).isEqualTo("PENDING");

        assertThat(execution.submitNativeBatch(tenantId)).isEqualTo(1);
        JsonNode submitted = itemsFor(itemId);
        assertThat(submitted.get("status").asText()).isEqualTo("SUBMITTED");
        assertThat(submitted.get("platformPlanId").asText()).startsWith("stub-native-");

        // 计划时点未到：查询不应给出结论，项保持已提交，不得提前判定发布
        assertThat(execution.queryNativeResults(tenantId)).isZero();
        assertThat(itemsFor(itemId).get("status").asText()).isEqualTo("SUBMITTED");

        // 计划时点到达后才查询：按平台结果推进为已发布，并记录实际发布时间
        jdbc.update("UPDATE publish_item SET scheduled_at = DATE_SUB(NOW(6), INTERVAL 1 MINUTE) WHERE id = ?",
                itemId);
        assertThat(execution.queryNativeResults(tenantId)).isEqualTo(1);
        JsonNode done = itemsFor(itemId);
        assertThat(done.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(done.get("publishedAt").isNull()).isFalse();
    }

    @Test
    void missedNativeWindowFallsBackToImmediateSubmit() {
        String accountId = registerAccount();
        createApprovedDraft("错过窗口稿件");
        String planId = createNativePlan(accountId, LocalDateTime.now(ZoneId.of("Asia/Shanghai")).plusHours(2)
                .truncatedTo(ChronoUnit.MINUTES).toString());
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        String itemId = post("/api/v1/publish-previews/" + preview.get("id").asText() + "/confirm",
                adminToken, Map.of()).getBody().get("items").get(0).get("id").asText();
        // 模拟 Worker 停机跨过计划时点
        jdbc.update("UPDATE publish_item SET scheduled_at = DATE_SUB(NOW(6), INTERVAL 2 HOUR) WHERE id = ?", itemId);

        assertThat(execution.submitNativeBatch(tenantId)).isEqualTo(1);
        JsonNode submitted = itemsFor(itemId);
        assertThat(submitted.get("status").asText()).isEqualTo("SUBMITTED");
        assertThat(submitted.get("platformPlanId").asText()).startsWith("stub-native-");
    }

    @Test
    void videoDedupRespectsReuseStrategy() {
        String accountA = registerAccount();
        String accountB = registerAccount();
        createApprovedVideoDraft("视频稿件一");
        createApprovedVideoDraft("视频稿件二");

        // 计划内不复用：两个账号各用一条不同稿件
        String planId = createVideoPlan(List.of(accountA, accountB), "NO_REUSE_IN_PLAN");
        JsonNode preview = post("/api/v1/publish-plans/" + planId + "/preview", adminToken, Map.of()).getBody();
        assertThat(preview.get("candidateCount").asInt()).isEqualTo(2);
        JsonNode first = preview.get("candidates").get(0);
        JsonNode second = preview.get("candidates").get(1);
        assertThat(first.get("draftId").asText()).isNotEqualTo(second.get("draftId").asText());

        // 允许复用：稿件仍按发布位轮转，不会把全部发布位压在第一条稿件上
        String reusePlanId = createVideoPlan(List.of(accountA, accountB), "REUSE_ALLOWED");
        JsonNode reusePreview = post("/api/v1/publish-plans/" + reusePlanId + "/preview", adminToken, Map.of())
                .getBody();
        JsonNode reuseFirst = reusePreview.get("candidates").get(0);
        JsonNode reuseSecond = reusePreview.get("candidates").get(1);
        assertThat(reuseFirst.get("draftId").asText()).isNotEqualTo(reuseSecond.get("draftId").asText());

        // 账号内不复用：不同账号可以用同一条稿件
        String withinPlanId = createVideoPlan(List.of(accountA, accountB), "REUSE_WITHIN_ACCOUNT");
        JsonNode withinPreview = post("/api/v1/publish-plans/" + withinPlanId + "/preview", adminToken, Map.of())
                .getBody();
        assertThat(withinPreview.get("candidates").get(0).get("draftId").asText())
                .isEqualTo(withinPreview.get("candidates").get(1).get("draftId").asText());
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
                "projectId", projectId, "channel", "DOUYIN", "identifier", "native-" + System.nanoTime(),
                "displayName", "原生账号", "dailyLimit", 5)).getBody().get("id").asText();
    }

    private String createApprovedDraft(String title) {
        return createApprovedDraft(title, "IMAGE_POST");
    }

    private String createApprovedVideoDraft(String title) {
        return createApprovedDraft(title, "VIDEO");
    }

    private String createApprovedDraft(String title, String contentType) {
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

    private String createNativePlan(String accountId, String scheduledAt) {
        return post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "原生定时计划", "purpose", "PRODUCTION",
                "contentType", "IMAGE_POST", "mode", "PLATFORM_NATIVE", "timezone", "Asia/Shanghai",
                "schedule", Map.of("kind", "SINGLE", "scheduledAt", scheduledAt),
                "selection", Map.of("accountIds", List.of(accountId), "imagesPerPost", 2,
                        "mediaReuse", "NO_REUSE_IN_PLAN"))).getBody().get("id").asText();
    }

    private String createVideoPlan(List<String> accountIds, String reuse) {
        return post("/api/v1/publish-plans", adminToken, Map.of(
                "projectId", projectId, "name", "视频去重计划-" + reuse, "purpose", "PRODUCTION",
                "contentType", "VIDEO", "mode", "PLATFORM_NATIVE", "timezone", "Asia/Shanghai",
                "schedule", Map.of("kind", "SINGLE", "scheduledAt",
                        LocalDateTime.now(ZoneId.of("Asia/Shanghai")).plusHours(2)
                                .truncatedTo(ChronoUnit.MINUTES).toString()),
                "selection", Map.of("accountIds", accountIds, "mediaReuse", reuse)))
                .getBody().get("id").asText();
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
