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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.support.DbCleaner;

/**
 * 创作链路端到端：估算 → 预占 → 子任务 → 入库 → 结算/退回。
 * 需要真实 MySQL 与 S3 兼容存储；图片子任务会真实写入对象存储。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreationPipelineIntegrationTest {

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

    @Autowired
    CreationProcessor processor;

    private String token;
    private String projectId;
    private String otherProjectId;
    private String knowledgeBaseId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "创作链路租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "链路客户", "displayName", "链路"))
                .getBody().get("id").asText();
        otherProjectId = post("/api/v1/projects", token, Map.of("name", "别家客户", "displayName", "别家"))
                .getBody().get("id").asText();
        knowledgeBaseId = post("/api/v1/projects/" + projectId + "/knowledge-bases", token, Map.of(
                "name", "主库", "isDefault", true,
                "fields", Map.of("fullName", "某某家政服务有限公司", "shortName", "某某家政",
                        "business", "保洁与家电清洗", "advantages", "十年经验、持证上岗",
                        "cases", "某小区 200 户开荒保洁", "sources", "企业官网"))).getBody().get("id").asText();
        post("/api/v1/grain-wallet/grant", token, Map.of("amount", 200));
    }

    @Test
    void requestRunsThroughWorkerAndSettlesGrain() {
        JsonNode quote = post("/api/v1/creation-requests/quote", token, Map.of(
                "projectId", projectId, "counts", Map.of("titles", 2, "topics", 1, "descriptions", 1, "images", 1)))
                .getBody();
        assertThat(quote.get("total").asLong()).isEqualTo(2 * 1 + 1 + 2 + 10);
        assertThat(quote.get("available").asLong()).isEqualTo(200);

        JsonNode created = post("/api/v1/creation-requests", token, Map.of(
                "projectId", projectId, "knowledgeBaseId", knowledgeBaseId,
                "businessWords", "开荒保洁", "regionMode", "LOCAL", "city", "成都",
                "brandName", "某某家政", "descriptionLength", 300,
                "counts", Map.of("titles", 2, "topics", 1, "descriptions", 1, "images", 1))).getBody();
        assertThat(created.get("status").asText()).isEqualTo("PENDING");
        assertThat(created.get("jobs")).hasSize(4);
        String requestId = created.get("id").asText();

        drain();

        JsonNode detail = get("/api/v1/creation-requests/" + requestId, token).getBody();
        assertThat(detail.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(detail.get("settledGrain").asLong()).isEqualTo(15);
        for (JsonNode job : detail.get("jobs")) {
            assertThat(job.get("status").asText()).isEqualTo("SUCCEEDED");
            assertThat(job.get("succeededCount").asInt()).isEqualTo(job.get("requestedCount").asInt());
        }

        JsonNode wallet = get("/api/v1/grain-wallet", token).getBody();
        assertThat(wallet.get("available").asLong()).isEqualTo(200 - 15);
        assertThat(wallet.get("frozen").asLong()).isZero();

        assertThat(get("/api/v1/text-resources?projectId=" + projectId + "&kind=TITLE", token).getBody()).hasSize(2);
        assertThat(get("/api/v1/text-resources?projectId=" + projectId + "&kind=TOPIC", token).getBody()).hasSize(1);
        assertThat(get("/api/v1/text-resources?projectId=" + projectId + "&kind=DESCRIPTION", token).getBody()).hasSize(1);

        JsonNode aiMedia = get("/api/v1/media-assets?projectId=" + projectId + "&source=AI", token).getBody();
        assertThat(aiMedia).hasSize(1);
        assertThat(aiMedia.get(0).get("status").asText()).isEqualTo("READY");

        JsonNode ledger = get("/api/v1/grain-wallet/ledger?limit=50", token).getBody();
        boolean hasReserve = false;
        boolean hasSettle = false;
        for (JsonNode entry : ledger) {
            if ("RESERVE".equals(entry.get("action").asText())) hasReserve = true;
            if ("SETTLE".equals(entry.get("action").asText())) hasSettle = true;
        }
        assertThat(hasReserve).isTrue();
        assertThat(hasSettle).isTrue();
    }

    @Test
    void insufficientGrainBlocksRequest() {
        // 50 标题 + 50 描述 + 20 图片 = 50 + 100 + 200 = 350，超过钱包 200
        ResponseEntity<JsonNode> response = postRaw("/api/v1/creation-requests", token, Map.of(
                "projectId", projectId, "knowledgeBaseId", knowledgeBaseId,
                "businessWords", "开荒保洁", "regionMode", "NATIONAL", "brandName", "某某家政",
                "counts", Map.of("titles", 50, "topics", 0, "descriptions", 50, "images", 20)));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().get("code").asText()).isEqualTo("GRANULE_INSUFFICIENT");
    }

    @Test
    void knowledgeBaseOfAnotherProjectIsRejected() {
        String otherKb = post("/api/v1/projects/" + otherProjectId + "/knowledge-bases", token, Map.of(
                "name", "别家库")).getBody().get("id").asText();
        ResponseEntity<JsonNode> response = postRaw("/api/v1/creation-requests", token, Map.of(
                "projectId", projectId, "knowledgeBaseId", otherKb,
                "businessWords", "保洁", "regionMode", "NATIONAL", "brandName", "某某家政",
                "counts", Map.of("titles", 1, "topics", 0, "descriptions", 0, "images", 0)));
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().get("message").asText()).contains("知识库");
    }

    private void drain() {
        for (int i = 0; i < 20; i++) {
            var job = processor.claim();
            if (job.isEmpty()) {
                return;
            }
            processor.process(job.get());
        }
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