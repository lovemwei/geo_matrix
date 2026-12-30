package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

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
 * 素材批量下载：服务端校验归属与状态后流式打包 ZIP。
 * 需要真实 MySQL 与 S3 兼容存储（上传走签名直传）。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MediaBatchDownloadIntegrationTest {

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
    private String otherProjectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "打包租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "打包客户")).getBody().get("id").asText();
        otherProjectId = post("/api/v1/projects", token, Map.of("name", "别家客户")).getBody().get("id").asText();
    }

    @Test
    void packagesSelectedAssetsIntoZip() {
        String first = upload("首图.png");
        String second = upload("配图.png");

        ResponseEntity<byte[]> response = rest.exchange("/api/v1/media-assets/batch-download", HttpMethod.POST,
                new HttpEntity<>(Map.of("projectId", projectId, "assetIds", List.of(first, second)),
                        jsonHeaders()), byte[].class);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(String.valueOf(response.getHeaders().getContentType())).contains("zip");
        assertThat(String.valueOf(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)))
                .contains("media-batch-");

        List<String> names = entryNames(response.getBody());
        assertThat(names).hasSize(2);
        assertThat(names.get(0)).startsWith("media/01-").endsWith(".png");
        assertThat(names.get(1)).startsWith("media/02-").endsWith(".png");
    }

    @Test
    void returnsErrorInsteadOfBrokenZipWhenStorageReadFailsMidway() {
        String first = upload("首图.png");
        String second = upload("配图.png");
        // 模拟入库记录大小与实际对象不一致：打包第二张时才会暴露
        jdbc.update("UPDATE media_asset SET size_bytes = size_bytes + 1 WHERE id = ?", second);

        ResponseEntity<byte[]> response = rest.exchange("/api/v1/media-assets/batch-download", HttpMethod.POST,
                new HttpEntity<>(Map.of("projectId", projectId, "assetIds", List.of(first, second)),
                        jsonHeaders()), byte[].class);
        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(String.valueOf(response.getHeaders().getContentType())).doesNotContain("zip");
        assertThat(new String(response.getBody(), java.nio.charset.StandardCharsets.UTF_8))
                .contains("MEDIA_STORAGE_UNAVAILABLE");
    }

    @Test
    void rejectsEmptySelectionAndForeignAsset() {
        ResponseEntity<String> empty = rest.exchange("/api/v1/media-assets/batch-download", HttpMethod.POST,
                new HttpEntity<>(Map.of("projectId", projectId, "assetIds", List.of()), jsonHeaders()), String.class);
        assertThat(empty.getStatusCode().value()).isEqualTo(400);

        String otherAsset = upload("别家.png", otherProjectId);
        ResponseEntity<String> foreign = rest.exchange("/api/v1/media-assets/batch-download", HttpMethod.POST,
                new HttpEntity<>(Map.of("projectId", projectId, "assetIds", List.of(otherAsset)), jsonHeaders()),
                String.class);
        assertThat(foreign.getStatusCode().value()).isEqualTo(404);
    }

    private HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return headers;
    }

    /** 签名直传后完成校验，返回 READY 素材 ID。 */
    private String upload(String fileName) {
        return upload(fileName, projectId);
    }

    private String upload(String fileName, String targetProject) {
        JsonNode ticket = post("/api/v1/media-assets/uploads", token, Map.of(
                "projectId", targetProject, "fileName", fileName, "contentType", "image/png",
                "sizeBytes", PNG_BYTES.length)).getBody();
        HttpHeaders putHeaders = new HttpHeaders();
        putHeaders.setContentType(MediaType.IMAGE_PNG);
        ResponseEntity<String> put = rest.exchange(URI.create(ticket.get("uploadUrl").asText()), HttpMethod.PUT,
                new HttpEntity<>(PNG_BYTES, putHeaders), String.class);
        assertThat(put.getStatusCode().is2xxSuccessful()).isTrue();
        String assetId = ticket.get("assetId").asText();
        JsonNode completed = post("/api/v1/media-assets/uploads/" + assetId + "/complete", token, Map.of()).getBody();
        assertThat(completed.get("status").asText()).isEqualTo("READY");
        return assetId;
    }

    private List<String> entryNames(byte[] zipBytes) {
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                names.add(entry.getName());
            }
        } catch (Exception ex) {
            throw new IllegalStateException("返回内容不是合法的 ZIP", ex);
        }
        return names;
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        ResponseEntity<String> raw = rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
        try {
            return ResponseEntity.status(raw.getStatusCode()).body(objectMapper.readTree(
                    raw.getBody() == null ? "null" : raw.getBody()));
        } catch (Exception ex) {
            throw new IllegalStateException("响应不是合法 JSON", ex);
        }
    }
}
