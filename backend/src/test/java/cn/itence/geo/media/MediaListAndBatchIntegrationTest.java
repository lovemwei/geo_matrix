package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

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
 * 素材列表游标分页与批量重算的口径用例。直插记录造数据，不依赖对象存储，
 * 因此只需真实 MySQL（CI 与本机都能跑）；真实派生的成功路径见 {@link MediaVariantIntegrationTest}。
 */
@EnabledIf("databaseConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MediaListAndBatchIntegrationTest {

    static boolean databaseConfigured() {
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

    private String token;
    private String projectId;
    private String tenantId;
    private String memberId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "分页租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        JsonNode login = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody();
        token = login.get("token").asText();
        tenantId = jdbc.queryForObject("SELECT id FROM tenant LIMIT 1", String.class);
        memberId = jdbc.queryForObject("SELECT id FROM tenant_member LIMIT 1", String.class);
        projectId = post("/api/v1/projects", token, Map.of("name", "分页客户")).getBody().get("id").asText();
    }

    @Test
    void paginatesByCreatedAtThenIdWithCursor() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS).minus(10, ChronoUnit.MINUTES);
        String oldest = insertAsset(projectId, "a.png", "image/png", "READY", base);
        String middle = insertAsset(projectId, "b.png", "image/png", "READY", base.plus(1, ChronoUnit.MINUTES));
        String newest = insertAsset(projectId, "c.png", "image/png", "READY", base.plus(2, ChronoUnit.MINUTES));
        // 同一时刻的两条按 id 倒序，保证翻页稳定
        String[] tied = {insertAsset(projectId, "d.png", "image/png", "READY", base.minus(1, ChronoUnit.MINUTES)),
                insertAsset(projectId, "e.png", "image/png", "READY", base.minus(1, ChronoUnit.MINUTES))};
        List<String> tiedOrder = java.util.Arrays.stream(tied).sorted(Comparator.reverseOrder()).toList();
        String otherProject = post("/api/v1/projects", token, Map.of("name", "别的客户")).getBody()
                .get("id").asText();
        insertAsset(otherProject, "x.png", "image/png", "READY", base.plus(3, ChronoUnit.MINUTES));

        JsonNode firstPage = get("/api/v1/media-assets?projectId=" + projectId + "&limit=2").getBody();
        assertThat(ids(firstPage)).containsExactly(newest, middle);

        JsonNode secondPage = get("/api/v1/media-assets?projectId=" + projectId + "&limit=2&beforeId=" + middle)
                .getBody();
        assertThat(ids(secondPage)).containsExactly(oldest, tiedOrder.get(0));

        JsonNode thirdPage = get("/api/v1/media-assets?projectId=" + projectId
                + "&limit=2&beforeId=" + tiedOrder.get(0)).getBody();
        assertThat(ids(thirdPage)).containsExactly(tiedOrder.get(1));

        JsonNode emptyPage = get("/api/v1/media-assets?projectId=" + projectId
                + "&limit=2&beforeId=" + tiedOrder.get(1)).getBody();
        assertThat(emptyPage).isEmpty();

        // 不带 limit 时按默认 200 返回本项目全部素材，不会串项目
        assertThat(ids(get("/api/v1/media-assets?projectId=" + projectId).getBody()))
                .containsExactly(newest, middle, oldest, tiedOrder.get(0), tiedOrder.get(1));
    }

    @Test
    void filtersByNameWithoutSilentTruncation() {
        insertAsset(projectId, "cover-spring.png", "image/png", "READY", Instant.now());
        insertAsset(projectId, "cover-summer.png", "image/png", "READY", Instant.now());
        insertAsset(projectId, "banner.png", "image/png", "READY", Instant.now());

        JsonNode matched = get("/api/v1/media-assets?projectId=" + projectId + "&status=READY&name=cover")
                .getBody();
        assertThat(matched).hasSize(2);
        java.util.List<String> names = new java.util.ArrayList<>();
        matched.forEach((node) -> names.add(node.get("originalName").asText()));
        assertThat(names).containsExactlyInAnyOrder("cover-spring.png", "cover-summer.png");

        assertThat(get("/api/v1/media-assets?projectId=" + projectId + "&name=nothing-here").getBody()).isEmpty();
        assertThat(get("/api/v1/media-assets?projectId=" + projectId + "&name=" + "a".repeat(65))
                .getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void rejectsInvalidCursorAndLimit() {
        String assetId = insertAsset(projectId, "a.png", "image/png", "READY", Instant.now());
        String otherProject = post("/api/v1/projects", token, Map.of("name", "别的客户")).getBody()
                .get("id").asText();
        String foreignAsset = insertAsset(otherProject, "x.png", "image/png", "READY", Instant.now());

        assertThat(get("/api/v1/media-assets?projectId=" + projectId + "&limit=0").getStatusCode().value())
                .isEqualTo(400);
        assertThat(get("/api/v1/media-assets?projectId=" + projectId + "&limit=201").getStatusCode().value())
                .isEqualTo(400);

        ResponseEntity<JsonNode> missing = get("/api/v1/media-assets?projectId=" + projectId
                + "&beforeId=" + UUID.randomUUID());
        assertThat(missing.getStatusCode().value()).isEqualTo(400);
        assertThat(missing.getBody().get("message").asText()).contains("分页游标");

        ResponseEntity<JsonNode> foreign = get("/api/v1/media-assets?projectId=" + projectId
                + "&beforeId=" + foreignAsset);
        assertThat(foreign.getStatusCode().value()).isEqualTo(400);

        // 游标合法但状态过滤后无更多数据时返回空列表
        JsonNode filtered = get("/api/v1/media-assets?projectId=" + projectId
                + "&status=ARCHIVED&beforeId=" + assetId).getBody();
        assertThat(filtered).isEmpty();
    }

    @Test
    void batchRegenerateQueuesAndReportsWithoutLongTransaction() {
        String pending = insertAsset(projectId, "pending.png", "image/png", "PENDING", Instant.now());
        String pdf = insertAsset(projectId, "manual.pdf", "application/pdf", "READY", Instant.now());
        String ready = insertAsset(projectId, "ready.png", "image/png", "READY", Instant.now());
        String otherProject = post("/api/v1/projects", token, Map.of("name", "别的客户")).getBody()
                .get("id").asText();
        String foreign = insertAsset(otherProject, "foreign.png", "image/png", "READY", Instant.now());

        JsonNode result = post("/api/v1/media-assets/variants/regenerate", token, Map.of(
                "projectId", projectId, "assetIds", List.of(pending, pdf, ready, foreign, pending))).getBody();
        assertThat(result.get("requested").asInt()).isEqualTo(4);
        assertThat(result.get("queued").asInt()).isEqualTo(1);
        assertThat(result.get("skipped").asInt()).isEqualTo(2);
        assertThat(result.get("failures")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM media_processing_job WHERE asset_id = ?",
                Integer.class, ready)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM media_processing_job WHERE asset_id = ?",
                Integer.class, pending)).isZero();
        assertThat(result.get("failures").get(0).get("assetId").asText()).isEqualTo(foreign);
        assertThat(result.get("failures").get(0).get("message").asText()).contains("不属于该项目");

        // 空清单与超限清单在参数校验阶段拒绝
        assertThat(post("/api/v1/media-assets/variants/regenerate", token, Map.of(
                "projectId", projectId, "assetIds", List.of())).getStatusCode().value()).isEqualTo(400);
        List<String> tooMany = IntStream.range(0, 101).mapToObj(index -> UUID.randomUUID().toString()).toList();
        assertThat(post("/api/v1/media-assets/variants/regenerate", token, Map.of(
                "projectId", projectId, "assetIds", tooMany)).getStatusCode().value()).isEqualTo(400);
    }

    private String insertAsset(String project, String name, String contentType, String status, Instant createdAt) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO media_asset (id, tenant_id, project_id, group_id, source, original_name, object_key, "
                        + "content_type, size_bytes, width, height, checksum, status, created_by, created_at, "
                        + "updated_at, completed_at) "
                        + "VALUES (?, ?, ?, NULL, 'MANUAL', ?, ?, ?, 2048, 100, 100, NULL, ?, ?, ?, ?, ?)",
                id, tenantId, project, name, project + "/media/" + id + "/" + name, contentType, status, memberId,
                Timestamp.from(createdAt), Timestamp.from(createdAt),
                "READY".equals(status) ? Timestamp.from(createdAt) : null);
        return id;
    }

    private List<String> ids(JsonNode list) {
        return java.util.stream.StreamSupport.stream(list.spliterator(), false)
                .map(node -> node.get("id").asText()).toList();
    }

    private ResponseEntity<JsonNode> get(String path) {
        return call(HttpMethod.GET, path, null, null);
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
        return call(HttpMethod.POST, path, bearer, body);
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String bearer,
                                          Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String effectiveBearer = bearer == null ? token : bearer;
        if (effectiveBearer != null) {
            headers.setBearerAuth(effectiveBearer);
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
