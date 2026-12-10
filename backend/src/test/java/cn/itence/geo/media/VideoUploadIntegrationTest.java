package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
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

/** 视频入库：规格探测写入时长与分辨率、封面帧生成缩略图并可内联读取。 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VideoUploadIntegrationTest {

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
    MediaProcessingProcessor processor;

    private String token;
    private String projectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "视频租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "视频客户")).getBody().get("id").asText();
    }

    @Test
    void completingVideoRecordsSpecsAndCover() throws Exception {
        byte[] mp4 = VideoProbeTest.encodeMp4(640, 360, 10);
        String assetId = upload("clip.mp4", "video/mp4", mp4);

        // 规格与封面由 Worker 处理：先跑一轮队列
        assertThat(processor.processOnce(5)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM media_processing_job WHERE asset_id = ? AND status = 'READY'",
                Integer.class, assetId)).isEqualTo(1);

        JsonNode asset = findAsset(assetId);
        assertThat(asset.get("durationMs").asLong()).isBetween(800L, 1300L);
        assertThat(asset.get("width").asInt()).isEqualTo(640);
        assertThat(asset.get("height").asInt()).isEqualTo(360);

        JsonNode variants = get("/api/v1/media-assets/" + assetId + "/variants", token).getBody();
        JsonNode cover = null;
        for (JsonNode variant : variants) {
            if ("THUMBNAIL".equals(variant.get("kind").asText())) {
                cover = variant;
            }
        }
        assertThat(cover).isNotNull();
        assertThat(cover.get("status").asText()).isEqualTo("READY");
        assertThat(cover.get("contentType").asText()).isEqualTo("image/jpeg");

        ResponseEntity<byte[]> thumbnail = rest.exchange("/api/v1/media-assets/" + assetId + "/thumbnail",
                HttpMethod.GET, new HttpEntity<>(headers(token)), byte[].class);
        assertThat(thumbnail.getStatusCode().value()).isEqualTo(200);
        assertThat(thumbnail.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(thumbnail.getBody()).isNotNull();
        assertThat(thumbnail.getBody().length).isGreaterThan(100);

        // 重算封面：排队后再跑一轮，结果仍可读
        JsonNode regenerated = post("/api/v1/media-assets/" + assetId + "/variants", token, Map.of()).getBody();
        assertThat(regenerated).hasSize(1);
        assertThat(processor.processOnce(5)).isEqualTo(1);
        assertThat(get("/api/v1/media-assets/" + assetId + "/variants", token).getBody().get(0)
                .get("status").asText()).isEqualTo("READY");
    }

    private JsonNode findAsset(String assetId) {
        JsonNode assets = get("/api/v1/media-assets?projectId=" + projectId, token).getBody();
        for (JsonNode asset : assets) {
            if (assetId.equals(asset.get("id").asText())) {
                return asset;
            }
        }
        throw new AssertionError("未找到素材: " + assetId);
    }

    private String upload(String fileName, String contentType, byte[] content) {
        JsonNode ticket = post("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", projectId, "fileName", fileName, "contentType", contentType,
                "sizeBytes", content.length)).getBody();
        HttpHeaders putHeaders = new HttpHeaders();
        putHeaders.setContentType(MediaType.parseMediaType(contentType));
        rest.exchange(URI.create(ticket.get("uploadUrl").asText()), HttpMethod.PUT,
                new HttpEntity<>(content, putHeaders), String.class);
        return post("/api/v1/media-assets/uploads/" + ticket.get("assetId").asText() + "/complete", token,
                Map.of()).getBody().get("id").asText();
    }

    private HttpHeaders headers(String bearer) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        return headers;
    }

    private ResponseEntity<JsonNode> get(String path, String bearer) {
        return call(HttpMethod.GET, path, bearer, null);
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
        return call(HttpMethod.POST, path, bearer, body);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String bearer,
                                          Map<String, Object> body) {
        ResponseEntity<String> raw = rest.exchange(path, method, new HttpEntity<>(body, headers(bearer)),
                String.class);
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
