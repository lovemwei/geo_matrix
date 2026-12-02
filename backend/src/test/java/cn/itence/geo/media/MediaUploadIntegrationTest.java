package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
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

import cn.itence.geo.support.DbCleaner;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 媒体入库端到端：签名直传 → 完成校验 → 列表 → 归档，另含经 API 中转的上传路径。
 * 需要真实 MySQL 与 S3 兼容存储（开发期为本机 SeaweedFS），任一未配置时自动跳过。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MediaUploadIntegrationTest {

    /** 1×1 透明 PNG，避免测试依赖二进制夹具 */
    private static final byte[] PNG_BYTES = Base64.getDecoder().decode(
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

    private String token;
    private String projectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);

        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "媒体租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "媒体客户", "displayName", "媒体")).getBody()
                .get("id").asText();
    }

    @Test
    void presignedUploadThenCompleteArchivesIntoGroup() {
        String groupId = post("/api/v1/media-groups", token, Map.of("projectId", projectId, "name", "首图"))
                .getBody().get("id").asText();

        JsonNode ticket = post("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", projectId, "fileName", "banner.png", "contentType", "image/png",
                "sizeBytes", PNG_BYTES.length)).getBody();
        assertThat(ticket.get("uploadUrl").asText()).startsWith("http");
        assertThat(ticket.get("objectKey").asText()).contains("/media/");

        // 直传到对象存储（签名 URL）
        HttpHeaders putHeaders = new HttpHeaders();
        putHeaders.setContentType(MediaType.IMAGE_PNG);
        ResponseEntity<String> put = rest.exchange(URI.create(ticket.get("uploadUrl").asText()),
                HttpMethod.PUT, new HttpEntity<>(PNG_BYTES, putHeaders), String.class);
        assertThat(put.getStatusCode().is2xxSuccessful()).isTrue();

        String assetId = ticket.get("assetId").asText();
        JsonNode completed = post("/api/v1/media-assets/uploads/" + assetId + "/complete", token, Map.of()).getBody();
        assertThat(completed.get("status").asText()).isEqualTo("READY");
        assertThat(completed.get("sizeBytes").asLong()).isEqualTo(PNG_BYTES.length);
        assertThat(completed.get("checksum").asText()).isNotBlank();

        JsonNode ready = get("/api/v1/media-assets?projectId=" + projectId + "&status=READY", token).getBody();
        assertThat(ready).hasSize(1);

        JsonNode archived = call(HttpMethod.PATCH, "/api/v1/media-assets/" + assetId, token,
                Map.of("groupId", groupId, "archive", true)).getBody();
        assertThat(archived.get("status").asText()).isEqualTo("ARCHIVED");
        assertThat(archived.get("groupId").asText()).isEqualTo(groupId);

        JsonNode groups = get("/api/v1/media-groups?projectId=" + projectId, token).getBody();
        assertThat(groups).hasSize(1);
    }

    @Test
    void directUploadThroughApiAlsoValidates() {
        JsonNode ticket = post("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", projectId, "fileName", "proxy.png", "contentType", "image/png",
                "sizeBytes", PNG_BYTES.length)).getBody();
        String assetId = ticket.get("assetId").asText();

        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("file", new ByteArrayResource(PNG_BYTES) {
            @Override
            public String getFilename() {
                return "proxy.png";
            }
        });
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        ResponseEntity<String> response = rest.exchange("/api/v1/media-assets/" + assetId + "/content",
                HttpMethod.POST, new HttpEntity<>(form, headers), String.class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        JsonNode body = readTree(response.getBody());
        assertThat(body.get("status").asText()).isEqualTo("READY");
        assertThat(body.get("sizeBytes").asLong()).isEqualTo(PNG_BYTES.length);
    }

    @Test
    void mismatchedTypeOrOversizeIsRejected() {
        ResponseEntity<JsonNode> svg = postRaw("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", projectId, "fileName", "x.svg", "contentType", "image/svg+xml", "sizeBytes", 10));
        assertThat(svg.getStatusCode().value()).isEqualTo(400);

        ResponseEntity<JsonNode> mismatch = postRaw("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", projectId, "fileName", "x.exe", "contentType", "image/png", "sizeBytes", 10));
        assertThat(mismatch.getStatusCode().value()).isEqualTo(400);

        ResponseEntity<JsonNode> tooBig = postRaw("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", projectId, "fileName", "big.png", "contentType", "image/png",
                "sizeBytes", 16L * 1024 * 1024));
        assertThat(tooBig.getStatusCode().value()).isEqualTo(400);
        assertThat(tooBig.getBody().get("message").asText()).contains("上限");
    }

    @Test
    void completingWithoutUploadedObjectFails() {
        JsonNode ticket = post("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", projectId, "fileName", "ghost.png", "contentType", "image/png",
                "sizeBytes", PNG_BYTES.length)).getBody();
        ResponseEntity<JsonNode> response = postRaw(
                "/api/v1/media-assets/uploads/" + ticket.get("assetId").asText() + "/complete", token, Map.of());
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        assertThat(response.getBody().get("code").asText()).isEqualTo("VALIDATION_FAILED");
        assertThat(response.getBody().get("message").asText()).contains("尚未上传");
    }

    private ResponseEntity<JsonNode> get(String path, String bearer) {
        return call(HttpMethod.GET, path, bearer, null);
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
        return call(HttpMethod.POST, path, bearer, body);
    }

    private ResponseEntity<JsonNode> postRaw(String path, String bearer, Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        ResponseEntity<String> raw = rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
        return ResponseEntity.status(raw.getStatusCode()).body(readTree(raw.getBody()));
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