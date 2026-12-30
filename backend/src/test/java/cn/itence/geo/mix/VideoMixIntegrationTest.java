package cn.itence.geo.mix;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import org.jcodec.api.awt.AWTSequenceEncoder;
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
 * 快速成片端到端：多镜头直拼出片、按次结算、素材与参数校验。
 * 需要真实 MySQL 与 S3 兼容存储；素材与产物都是真实 MP4。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class VideoMixIntegrationTest {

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
    VideoMixTaskProcessor processor;

    private String token;
    private String projectId;
    private String otherProjectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "成片租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "成片客户")).getBody().get("id").asText();
        otherProjectId = post("/api/v1/projects", token, Map.of("name", "别家客户")).getBody().get("id").asText();
        post("/api/v1/grain-wallet/grant", token, Map.of("amount", 100));
    }

    @Test
    void composesClipsIntoSingleVideoAndSettlesOnce() throws Exception {
        String first = uploadVideo("镜头一.mp4", projectId);
        String second = uploadVideo("镜头二.mp4", projectId);

        JsonNode created = post("/api/v1/video-mix-tasks", token, Map.of(
                "projectId", projectId, "title", "老房改造开荒保洁", "script", "先勘察再报价，明码标价",
                "subtitleEnabled", true, "durationSeconds", 3, "spec", "320x320",
                "clipAssetIds", List.of(first, second))).getBody();
        assertThat(created.get("status").asText()).isEqualTo("PENDING");
        assertThat(created.get("estimatedGrain").asLong()).isEqualTo(20);
        assertThat(created.get("clipAssetIds")).hasSize(2);
        String taskId = created.get("id").asText();

        drain();

        JsonNode detail = get("/api/v1/video-mix-tasks/" + taskId, token).getBody();
        assertThat(detail.get("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(detail.get("settledGrain").asLong()).isEqualTo(20);
        String outputAssetId = detail.get("outputAssetId").asText();
        assertThat(outputAssetId).isNotBlank();

        JsonNode assets = get("/api/v1/media-assets?projectId=" + projectId + "&source=MIX", token).getBody();
        assertThat(assets).hasSize(1);
        assertThat(assets.get(0).get("contentType").asText()).isEqualTo("video/mp4");
        assertThat(assets.get(0).get("status").asText()).isEqualTo("READY");
        assertThat(assets.get(0).get("width").asInt()).isEqualTo(320);

        JsonNode wallet = get("/api/v1/grain-wallet", token).getBody();
        assertThat(wallet.get("available").asLong()).isEqualTo(80);
        assertThat(wallet.get("frozen").asLong()).isZero();
    }

    @Test
    void rejectsImageClipAndForeignAsset() throws Exception {
        String imageAsset = uploadPng("图片.png", projectId);
        ResponseEntity<JsonNode> image = postRaw("/api/v1/video-mix-tasks", token, Map.of(
                "projectId", projectId, "title", "用图片", "durationSeconds", 3, "spec", "320x320",
                "clipAssetIds", List.of(imageAsset)));
        assertThat(image.getStatusCode().value()).isEqualTo(400);
        assertThat(image.getBody().get("message").asText()).contains("视频素材");

        String foreignVideo = uploadVideo("别家.mp4", otherProjectId);
        ResponseEntity<JsonNode> foreign = postRaw("/api/v1/video-mix-tasks", token, Map.of(
                "projectId", projectId, "title", "越界素材", "durationSeconds", 3, "spec", "320x320",
                "clipAssetIds", List.of(foreignVideo)));
        assertThat(foreign.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void rejectsDurationOutOfRange() throws Exception {
        String clip = uploadVideo("时长校验.mp4", projectId);
        ResponseEntity<JsonNode> tooShort = postRaw("/api/v1/video-mix-tasks", token, Map.of(
                "projectId", projectId, "title", "太短", "durationSeconds", 1, "spec", "320x320",
                "clipAssetIds", List.of(clip)));
        assertThat(tooShort.getStatusCode().value()).isEqualTo(400);
    }

    private void drain() {
        for (int i = 0; i < 5; i++) {
            var task = processor.claim();
            if (task.isEmpty()) {
                return;
            }
            processor.process(task.get());
        }
    }

    /** 用 jcodec 生成 1 秒 320×320 的真实 MP4 作为素材，避免把二进制夹具塞进仓库。 */
    private byte[] sampleVideo() throws Exception {
        File temp = File.createTempFile("test-clip-", ".mp4");
        try {
            AWTSequenceEncoder encoder = AWTSequenceEncoder.createSequenceEncoder(temp, 5);
            for (int index = 0; index < 5; index++) {
                BufferedImage frame = new BufferedImage(320, 320, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = frame.createGraphics();
                try {
                    graphics.setColor(new Color(35 + index * 20, 105, 81));
                    graphics.fillRect(0, 0, 320, 320);
                    graphics.setColor(Color.WHITE);
                    graphics.drawString("clip " + index, 20, 40);
                } finally {
                    graphics.dispose();
                }
                encoder.encodeImage(frame);
            }
            encoder.finish();
            return Files.readAllBytes(temp.toPath());
        } finally {
            temp.delete();
        }
    }

    private String uploadVideo(String fileName, String targetProject) throws Exception {
        return upload(fileName, "video/mp4", sampleVideo(), targetProject);
    }

    private String uploadPng(String fileName, String targetProject) throws Exception {
        byte[] png = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");
        return upload(fileName, "image/png", png, targetProject);
    }

    private String upload(String fileName, String contentType, byte[] bytes, String targetProject) {
        JsonNode ticket = post("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", targetProject, "fileName", fileName, "contentType", contentType,
                "sizeBytes", bytes.length)).getBody();
        HttpHeaders putHeaders = new HttpHeaders();
        putHeaders.setContentType(MediaType.parseMediaType(contentType));
        ResponseEntity<String> put = rest.exchange(URI.create(ticket.get("uploadUrl").asText()), HttpMethod.PUT,
                new HttpEntity<>(bytes, putHeaders), String.class);
        assertThat(put.getStatusCode().is2xxSuccessful()).isTrue();
        String assetId = ticket.get("assetId").asText();
        JsonNode completed = post("/api/v1/media-assets/uploads/" + assetId + "/complete", token, Map.of()).getBody();
        assertThat(completed.get("status").asText()).isEqualTo("READY");
        return assetId;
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
        ResponseEntity<String> raw = rest.exchange(java.net.URI.create(path), method,
                new HttpEntity<>(body, headers), String.class);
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
