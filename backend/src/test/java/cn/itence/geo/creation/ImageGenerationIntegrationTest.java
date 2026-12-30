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
 * AI 图片创作端到端：提交 → Worker 出图 → 入库 → 结算/退回。
 * 出图会真实写对象存储，因此需要真实 MySQL 与 S3 兼容存储；参数校验用例在库不可用时跳过。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ImageGenerationIntegrationTest {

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
    ImageGenerationProcessor processor;

    private String token;
    private String projectId;
    private String otherProjectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "图片创作租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "图片客户")).getBody().get("id").asText();
        otherProjectId = post("/api/v1/projects", token, Map.of("name", "别家客户")).getBody().get("id").asText();
        post("/api/v1/grain-wallet/grant", token, Map.of("amount", 100));
    }

    @Test
    void text2ImageRunsThroughWorkerAndSettlesGrain() {
        JsonNode created = post("/api/v1/image-generations", token, Map.of(
                "projectId", projectId, "prompt", "社区家政开荒保洁，明亮整洁的客厅",
                "negativePrompt", "杂乱", "spec", "512x512", "mode", "TEXT2IMG", "count", 2)).getBody();
        assertThat(created.get("status").asText()).isEqualTo("PENDING");
        assertThat(created.get("estimatedGrain").asLong()).isEqualTo(20);
        assertThat(created.get("outputs")).isEmpty();
        String generationId = created.get("id").asText();

        drain();

        JsonNode detail = get("/api/v1/image-generations/" + generationId, token).getBody();
        assertThat(detail.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(detail.get("succeededCount").asInt()).isEqualTo(2);
        assertThat(detail.get("settledGrain").asLong()).isEqualTo(20);
        assertThat(detail.get("outputs")).hasSize(2);
        assertThat(detail.get("outputs").get(0).get("width").asInt()).isEqualTo(512);
        assertThat(detail.get("outputs").get(0).get("outputNo").asInt()).isEqualTo(1);

        JsonNode wallet = get("/api/v1/grain-wallet", token).getBody();
        assertThat(wallet.get("available").asLong()).isEqualTo(80);
        assertThat(wallet.get("frozen").asLong()).isZero();

        // 流水来源标记为图片创作任务：预占与结算均带 image_generation，不再落到通用 creation_*
        JsonNode ledger = get("/api/v1/grain-wallet/ledger?limit=50", token).getBody();
        boolean reserved = false;
        boolean settled = false;
        for (JsonNode entry : ledger) {
            String refType = entry.get("refType").asText();
            assertThat(refType).isNotIn("creation_request", "creation_job");
            if ("image_generation".equals(refType)) {
                String action = entry.get("action").asText();
                if ("RESERVE".equals(action)) {
                    reserved = true;
                } else if ("SETTLE".equals(action)) {
                    settled = true;
                }
            }
        }
        assertThat(reserved).isTrue();
        assertThat(settled).isTrue();

        // 产物进素材库，来源仍是 AI，并且已按请求号自动建分组
        JsonNode assets = get("/api/v1/media-assets?projectId=" + projectId + "&source=AI", token).getBody();
        assertThat(assets).hasSize(2);
        assertThat(assets.get(0).get("status").asText()).isEqualTo("READY");
        assertThat(assets.get(0).get("groupId").asText()).isNotBlank();
    }

    @Test
    void imageToImageRequiresOwnedReferenceImage() {
        ResponseEntity<JsonNode> missing = postRaw("/api/v1/image-generations", token, Map.of(
                "projectId", projectId, "prompt", "改成夜景", "spec", "512x512", "mode", "IMG2IMG", "count", 1));
        assertThat(missing.getStatusCode().value()).isEqualTo(400);
        assertThat(missing.getBody().get("code").asText()).isEqualTo("VALIDATION_FAILED");

        ResponseEntity<JsonNode> unknown = postRaw("/api/v1/image-generations", token, Map.of(
                "projectId", projectId, "prompt", "改成夜景", "spec", "512x512", "mode", "IMG2IMG", "count", 1,
                "referenceAssetIds", List.of("00000000-0000-0000-0000-000000000000")));
        assertThat(unknown.getStatusCode().value()).isEqualTo(404);
        assertThat(unknown.getBody().get("code").asText()).isEqualTo("RESOURCE_NOT_ACCESSIBLE");
    }

    @Test
    void rejectsCountOutOfRangeAndForeignGroup() {
        ResponseEntity<JsonNode> tooMany = postRaw("/api/v1/image-generations", token, Map.of(
                "projectId", projectId, "prompt", "批量", "spec", "512x512", "mode", "TEXT2IMG", "count", 11));
        assertThat(tooMany.getStatusCode().value()).isEqualTo(400);

        // 别家项目的分组不能被引用
        String foreignGroup = post("/api/v1/media-groups", token, Map.of(
                "projectId", otherProjectId, "name", "别家分组")).getBody().get("id").asText();
        ResponseEntity<JsonNode> group = postRaw("/api/v1/image-generations", token, Map.of(
                "projectId", projectId, "prompt", "分组校验", "spec", "512x512", "mode", "TEXT2IMG", "count", 1,
                "groupId", foreignGroup));
        assertThat(group.getStatusCode().value()).isEqualTo(400);
        assertThat(group.getBody().get("message").asText()).contains("分组");
    }

    @Test
    void insufficientGrainBlocksGeneration() {
        ResponseEntity<JsonNode> response = postRaw("/api/v1/image-generations", token, Map.of(
                "projectId", projectId, "prompt", "超量", "spec", "1024x1024", "mode", "TEXT2IMG", "count", 10));
        // 100 算粒只够 10 张，刚好吃满；先花掉再试一次应被拒
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        ResponseEntity<JsonNode> second = postRaw("/api/v1/image-generations", token, Map.of(
                "projectId", projectId, "prompt", "超量", "spec", "1024x1024", "mode", "TEXT2IMG", "count", 1));
        assertThat(second.getStatusCode().value()).isEqualTo(400);
        assertThat(second.getBody().get("code").asText()).isEqualTo("GRANULE_INSUFFICIENT");
    }

    @Test
    void retryRequeuesFailedGenerationWithoutDoubleCharging() {
        String generationId = post("/api/v1/image-generations", token, Map.of(
                "projectId", projectId, "prompt", "补跑验证", "spec", "480x480", "mode", "TEXT2IMG", "count", 1))
                .getBody().get("id").asText();

        // 模拟一次失败的尝试：任务置失败，账务已退回
        jdbc.update("UPDATE image_generation_job SET status = 'FAILED', last_error = '模拟失败' "
                + "WHERE generation_id = ?", generationId);
        jdbc.update("UPDATE grain_wallet SET available = available + 10, frozen = frozen - 10");
        jdbc.update("UPDATE image_generation SET status = 'FAILED' WHERE id = ?", generationId);

        JsonNode retried = post("/api/v1/image-generations/" + generationId + "/retry", token, Map.of()).getBody();
        assertThat(retried.get("status").asText()).isEqualTo("FAILED");

        drain();

        JsonNode detail = get("/api/v1/image-generations/" + generationId, token).getBody();
        assertThat(detail.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(detail.get("settledGrain").asLong()).isEqualTo(10);
        assertThat(detail.get("outputs")).hasSize(1);

        JsonNode wallet = get("/api/v1/grain-wallet", token).getBody();
        assertThat(wallet.get("available").asLong()).isEqualTo(90);
        assertThat(wallet.get("frozen").asLong()).isZero();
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
            throw new IllegalStateException("响应不是合法 JSON", ex);
        }
    }
}
