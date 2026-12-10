package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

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
 * 素材派生端到端：直传入库后自动生成缩略图与压缩版、缩略图内联读取、下载签名与重算。
 * 需要真实 MySQL 与 S3 兼容存储。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MediaVariantIntegrationTest {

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
                "tenantName", "派生租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "派生素材客户"))
                .getBody().get("id").asText();
    }

    @Test
    void completingImageUploadQueuesVariantsAndWorkerCompletesThem() throws Exception {
        byte[] png = png(900, 600);
        String assetId = upload("cover.png", "image/png", png);

        // 入库只排队：派生行先占位为 PENDING，由 Worker 处理
        JsonNode queued = get("/api/v1/media-assets/" + assetId + "/variants", token).getBody();
        assertThat(queued).hasSize(2);
        for (JsonNode variant : queued) {
            assertThat(variant.get("status").asText()).isEqualTo("PENDING");
        }
        assertThat(processor.processOnce(10)).isEqualTo(1);

        JsonNode variants = get("/api/v1/media-assets/" + assetId + "/variants", token).getBody();
        assertThat(variants).hasSize(2);
        JsonNode thumbnail = find(variants, "THUMBNAIL");
        assertThat(thumbnail.get("status").asText()).isEqualTo("READY");
        assertThat(thumbnail.get("width").asInt()).isEqualTo(320);
        assertThat(thumbnail.get("height").asInt()).isEqualTo(213);

        ResponseEntity<byte[]> preview = rest.exchange("/api/v1/media-assets/" + assetId + "/thumbnail",
                HttpMethod.GET, new HttpEntity<>(headers(token)), byte[].class);
        assertThat(preview.getStatusCode().value()).isEqualTo(200);
        assertThat(preview.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(preview.getBody()).isNotNull();
        assertThat(preview.getBody().length).isGreaterThan(100);

        JsonNode link = get("/api/v1/media-assets/" + assetId + "/download?kind=COMPRESSED", token).getBody();
        assertThat(link.get("kind").asText()).isEqualTo("COMPRESSED");
        assertThat(link.get("url").asText()).contains("compressed.jpg");

        JsonNode original = get("/api/v1/media-assets/" + assetId + "/download", token).getBody();
        assertThat(original.get("url").asText()).contains("cover.png");

        // 重算同样只排队，处理完仍是两条派生
        JsonNode requeued = post("/api/v1/media-assets/" + assetId + "/variants", token, Map.of()).getBody();
        assertThat(requeued).hasSize(2);
        assertThat(processor.processOnce(10)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM media_variant WHERE asset_id = ?", Integer.class,
                assetId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM media_processing_job WHERE asset_id = ? AND status = 'READY'",
                Integer.class, assetId)).isEqualTo(2);
    }

    @Test
    void unparseableVideoRecordsFailedCoverAndCanRetry() {
        String assetId = upload("clip.mp4", "video/mp4", new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p'});
        assertThat(processor.processOnce(10)).isEqualTo(1);

        JsonNode variants = get("/api/v1/media-assets/" + assetId + "/variants", token).getBody();
        assertThat(variants).hasSize(1);
        assertThat(variants.get(0).get("kind").asText()).isEqualTo("THUMBNAIL");
        assertThat(variants.get(0).get("status").asText()).isEqualTo("FAILED");
        assertThat(variants.get(0).get("error").asText()).contains("MP4");

        // 封面解析失败时缩略图接口给失败原因，而不是"生成中"
        ResponseEntity<byte[]> cover = rest.exchange("/api/v1/media-assets/" + assetId + "/thumbnail",
                HttpMethod.GET, new HttpEntity<>(headers(token)), byte[].class);
        assertThat(cover.getStatusCode().value()).isEqualTo(400);

        // 失败后可以再次排队重算，解析不了仍然记失败
        ResponseEntity<JsonNode> retried = post("/api/v1/media-assets/" + assetId + "/variants", token, Map.of());
        assertThat(retried.getStatusCode().value()).isEqualTo(200);
        assertThat(processor.processOnce(10)).isEqualTo(1);
        assertThat(retried.getBody().get(0).get("status").asText()).isEqualTo("FAILED");
        assertThat(get("/api/v1/media-assets/" + assetId + "/variants", token).getBody().get(0)
                .get("status").asText()).isEqualTo("FAILED");
    }

    @Test
    void batchRegenerateQueuesEachAssetIndependently() {
        String image = upload("batch-a.png", "image/png", png(640, 480));
        String brokenVideo = upload("batch-b.mp4", "video/mp4", new byte[]{0, 0, 0, 24, 'f', 't', 'y', 'p'});
        assertThat(processor.processOnce(10)).isEqualTo(2);

        JsonNode result = post("/api/v1/media-assets/variants/regenerate", token, Map.of(
                "projectId", projectId,
                "assetIds", List.of(image, brokenVideo, "00000000-0000-4000-8000-000000000000"))).getBody();
        assertThat(result.get("requested").asInt()).isEqualTo(3);
        assertThat(result.get("queued").asInt()).isEqualTo(2);
        assertThat(result.get("skipped").asInt()).isZero();
        assertThat(result.get("failures")).hasSize(1);
        assertThat(result.get("failures").get(0).get("message").asText()).contains("不属于该项目");

        assertThat(processor.processOnce(10)).isEqualTo(2);
        JsonNode variants = get("/api/v1/media-assets/" + image + "/variants", token).getBody();
        assertThat(find(variants, "THUMBNAIL").get("status").asText()).isEqualTo("READY");
        assertThat(find(variants, "COMPRESSED").get("status").asText()).isEqualTo("READY");
    }

    @Test
    void thumbnailOfMissingAssetIsNotFound() {
        assertThat(get("/api/v1/media-assets/00000000-0000-4000-8000-000000000000/thumbnail", token)
                .getStatusCode().value()).isEqualTo(404);
    }

    private JsonNode find(JsonNode variants, String kind) {
        for (JsonNode variant : variants) {
            if (kind.equals(variant.get("kind").asText())) {
                return variant;
            }
        }
        throw new AssertionError("缺少派生: " + kind);
    }

    private String upload(String fileName, String contentType, byte[] content) {
        JsonNode ticket = post("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", projectId, "fileName", fileName, "contentType", contentType,
                "sizeBytes", content.length)).getBody();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(contentType));
        rest.exchange(URI.create(ticket.get("uploadUrl").asText()), HttpMethod.PUT,
                new HttpEntity<>(content, headers), String.class);
        return post("/api/v1/media-assets/uploads/" + ticket.get("assetId").asText() + "/complete", token,
                Map.of()).getBody().get("id").asText();
    }

    private byte[] png(int width, int height) {
        try {
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            java.awt.Graphics2D graphics = image.createGraphics();
            graphics.setColor(new java.awt.Color(35, 105, 81));
            graphics.fillRect(0, 0, width, height);
            graphics.dispose();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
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
        ResponseEntity<String> raw = rest.exchange(path, method,
                new HttpEntity<>(body, headers(bearer)), String.class);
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
