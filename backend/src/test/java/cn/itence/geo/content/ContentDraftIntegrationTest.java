package cn.itence.geo.content;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.util.Base64;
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
 * 稿件与审核端到端：组稿 → 新版本 → 提交 → 审核通过/退回 → 通过后再改回草稿；
 * 审核权限、素材可用性与版本绑定都在真实 MySQL + S3 上验证。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ContentDraftIntegrationTest {

    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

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

    private String adminToken;
    private String operatorToken;
    private String reviewerToken;
    private String projectId;
    private String mediaId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "稿件租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        String tenantId = get("/api/v1/auth/me", adminToken).getBody().get("tenantId").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "稿件客户", "displayName", "稿件"))
                .getBody().get("id").asText();
        String operatorId = createMember(tenantId, "op1", "运营甲", "Operator@123", "OPERATOR");
        String reviewerId = createMember(tenantId, "rev1", "审核乙", "Reviewer@123", "REVIEWER");
        put("/api/v1/projects/" + projectId + "/members", adminToken, Map.of("members", List.of(
                Map.of("memberId", operatorId, "role", "OPERATOR"),
                Map.of("memberId", reviewerId, "role", "REVIEWER"))));
        operatorToken = login("op1", "Operator@123");
        reviewerToken = login("rev1", "Reviewer@123");
        mediaId = uploadMedia();
    }

    @Test
    void draftLifecycleWithApprovalAndEdit() {
        JsonNode created = post("/api/v1/content-drafts", operatorToken, Map.of(
                "projectId", projectId,
                "content", Map.of("title", "成都开荒保洁怎么选", "topics", List.of("#开荒保洁", "成都家政"),
                        "description", "某某家政在成都做开荒保洁，十年经验、持证上岗。",
                        "mediaIds", List.of(mediaId), "promotionArea", "成都"))).getBody();
        assertThat(created.get("status").asText()).isEqualTo("DRAFT");
        assertThat(created.get("currentRevision").asInt()).isEqualTo(1);
        assertThat(created.get("revisions")).hasSize(1);
        String draftId = created.get("id").asText();

        JsonNode v2 = post("/api/v1/content-drafts/" + draftId + "/revisions", operatorToken, Map.of(
                "content", Map.of("title", "成都开荒保洁怎么选（二版）", "topics", List.of("开荒保洁"),
                        "description", "第二版描述，强调 30 分钟响应。", "mediaIds", List.of(mediaId)))).getBody();
        assertThat(v2.get("currentRevision").asInt()).isEqualTo(2);

        JsonNode submitted = post("/api/v1/content-drafts/" + draftId + "/submit", operatorToken, Map.of()).getBody();
        assertThat(submitted.get("status").asText()).isEqualTo("IN_REVIEW");

        ResponseEntity<JsonNode> operatorReview = postRaw("/api/v1/content-revisions/" + revisionId(2) + "/review",
                operatorToken, Map.of("decision", "APPROVED"));
        assertThat(operatorReview.getStatusCode().value()).isEqualTo(403);

        ResponseEntity<JsonNode> missingReason = postRaw("/api/v1/content-revisions/" + revisionId(2) + "/review",
                reviewerToken, Map.of("decision", "REJECTED"));
        assertThat(missingReason.getStatusCode().value()).isEqualTo(400);

        JsonNode approved = post("/api/v1/content-revisions/" + revisionId(2) + "/review", reviewerToken,
                Map.of("decision", "APPROVED", "reason", "名称与资料一致")).getBody();
        assertThat(approved.get("status").asText()).isEqualTo("APPROVED");
        assertThat(approved.get("approvedRevision").asInt()).isEqualTo(2);
        assertThat(approved.get("revisions").get(0).get("reviews")).hasSize(1);

        // 通过后再改：产生新版本并回到草稿，已通过版本仍被记录
        JsonNode edited = post("/api/v1/content-drafts/" + draftId + "/revisions", operatorToken, Map.of(
                "content", Map.of("title", "成都开荒保洁怎么选（三版）", "topics", List.of("开荒保洁"),
                        "description", "第三版描述，补充价格说明。", "mediaIds", List.of(mediaId)))).getBody();
        assertThat(edited.get("status").asText()).isEqualTo("DRAFT");
        assertThat(edited.get("currentRevision").asInt()).isEqualTo(3);
        assertThat(edited.get("approvedRevision").asInt()).isEqualTo(2);
    }

    @Test
    void rejectRecordsReasonAndAllowsResubmit() {
        String draftId = createDraft();
        ResponseEntity<JsonNode> submit = post("/api/v1/content-drafts/" + draftId + "/submit", operatorToken, Map.of());
        assertThat(submit.getStatusCode().value())
                .as("提交审核应返回 200，实际响应: " + submit.getBody())
                .isEqualTo(200);
        String targetRevision = revisionId(1);
        ResponseEntity<JsonNode> reviewResponse = post("/api/v1/content-revisions/" + targetRevision + "/review",
                reviewerToken, Map.of("decision", "REJECTED", "reason", "证书与资料不符"));
        assertThat(reviewResponse.getStatusCode().value())
                .as("退回审核应返回 200，revision=" + targetRevision + "，实际响应: " + reviewResponse.getBody())
                .isEqualTo(200);
        JsonNode rejected = reviewResponse.getBody();
        assertThat(rejected.get("status").asText()).isEqualTo("REJECTED");
        assertThat(rejected.get("revisions").get(0).get("reviews").get(0).get("reason").asText())
                .isEqualTo("证书与资料不符");

        JsonNode resubmitted = post("/api/v1/content-drafts/" + draftId + "/submit", operatorToken, Map.of()).getBody();
        assertThat(resubmitted.get("status").asText()).isEqualTo("IN_REVIEW");
    }

    @Test
    void mediaMustBeReadyAndOwnedByProject() {
        ResponseEntity<JsonNode> badMedia = postRaw("/api/v1/content-drafts", operatorToken, Map.of(
                "projectId", projectId,
                "content", Map.of("title", "素材校验", "description", "描述",
                        "mediaIds", List.of("00000000-0000-4000-8000-000000000000"))));
        assertThat(badMedia.getStatusCode().value()).isEqualTo(400);

        String otherProject = post("/api/v1/projects", adminToken, Map.of("name", "别家稿件客户"))
                .getBody().get("id").asText();
        ResponseEntity<JsonNode> crossProject = postRaw("/api/v1/content-drafts", adminToken, Map.of(
                "projectId", otherProject,
                "content", Map.of("title", "跨项目素材", "description", "描述", "mediaIds", List.of(mediaId))));
        assertThat(crossProject.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void reviewerCannotEditDraft() {
        String draftId = createDraft();
        ResponseEntity<JsonNode> response = postRaw("/api/v1/content-drafts/" + draftId + "/revisions",
                reviewerToken, Map.of("content", Map.of("title", "审核人改稿", "description", "描述")));
        assertThat(response.getStatusCode().value()).isEqualTo(403);
    }

    private String createDraft() {
        ResponseEntity<JsonNode> response = post("/api/v1/content-drafts", operatorToken, Map.of(
                "projectId", projectId,
                "content", Map.of("title", "成都开荒保洁怎么选", "topics", List.of("开荒保洁"),
                        "description", "某某家政在成都做开荒保洁。", "mediaIds", List.of(mediaId))));
        assertThat(response.getStatusCode().value())
                .as("建稿件应返回 201，实际响应: " + response.getBody())
                .isEqualTo(201);
        return response.getBody().get("id").asText();
    }

    private String revisionId(int versionNo) {
        return jdbc.queryForObject("SELECT id FROM content_revision WHERE version_no = ? "
                + "ORDER BY created_at DESC LIMIT 1", String.class, versionNo);
    }

    private String uploadMedia() {
        JsonNode ticket = post("/api/v1/media-assets/uploads", operatorToken, Map.of(
                "projectId", projectId, "fileName", "cover.png", "contentType", "image/png",
                "sizeBytes", PNG.length)).getBody();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        rest.exchange(URI.create(ticket.get("uploadUrl").asText()), HttpMethod.PUT,
                new HttpEntity<>(PNG, headers), String.class);
        return post("/api/v1/media-assets/uploads/" + ticket.get("assetId").asText() + "/complete",
                operatorToken, Map.of()).getBody().get("id").asText();
    }

    private String createMember(String tenantId, String username, String displayName, String password, String role) {
        return post("/api/v1/tenants/" + tenantId + "/members", adminToken, Map.of(
                "username", username, "displayName", displayName, "password", password, "role", role))
                .getBody().get("id").asText();
    }

    private String login(String username, String password) {
        return post("/api/v1/auth/login", null, Map.of("username", username, "password", password))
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

    private ResponseEntity<JsonNode> put(String path, String bearer, Map<String, Object> body) {
        return call(HttpMethod.PUT, path, bearer, body);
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
