package cn.itence.geo.graphics;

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
 * 模板制图端到端：建模板、按版本渲染到素材库、版本历史、归档与参数校验。
 * 渲染会写对象存储，因此需要真实 MySQL 与 S3 兼容存储。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ImageTemplateIntegrationTest {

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
                "tenantName", "制图租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "制图客户")).getBody().get("id").asText();
    }

    @Test
    void createsTemplateAndRendersBatchIntoMediaLibrary() {
        JsonNode created = post("/api/v1/image-templates", token, Map.of(
                "projectId", projectId, "name", "朋友圈方图", "width", 800, "height", 800)).getBody();
        assertThat(created.get("revision").asInt()).isEqualTo(1);
        assertThat(created.get("layout").get("slots")).hasSize(3);
        String templateId = created.get("id").asText();

        JsonNode rendered = post("/api/v1/image-templates/" + templateId + "/render", token, Map.of(
                "titles", List.of("本地疏通管道怎么选", "老房改造先查这三点"),
                "description", "持证上岗、明码标价，先沟通再上门",
                "brand", "示例品牌",
                "count", 1)).getBody();
        assertThat(rendered).hasSize(2);
        for (JsonNode asset : rendered) {
            assertThat(asset.get("source").asText()).isEqualTo("TEMPLATE");
            assertThat(asset.get("status").asText()).isEqualTo("READY");
            assertThat(asset.get("width").asInt()).isEqualTo(800);
            assertThat(asset.get("height").asInt()).isEqualTo(800);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM media_processing_job WHERE status = 'PENDING' "
                + "OR status = 'RUNNING'", Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM media_variant WHERE status = 'PENDING'",
                Integer.class)).isEqualTo(4);

        JsonNode listed = get("/api/v1/image-templates?projectId=" + projectId, token).getBody();
        assertThat(listed).hasSize(1);
        assertThat(listed.get(0).get("name").asText()).isEqualTo("朋友圈方图");

        // 改布局追加版本，渲染按最新版本走
        JsonNode updated = call(HttpMethod.PATCH, "/api/v1/image-templates/" + templateId, token, Map.of(
                "layout", Map.of(
                        "background", "#112233",
                        "slots", List.of(Map.of("field", "TITLE", "x", 0.1, "y", 0.1, "width", 0.8,
                                "fontSize", 48, "color", "#FFFFFF", "maxLines", 2))))).getBody();
        assertThat(updated.get("revision").asInt()).isEqualTo(2);
        assertThat(updated.get("layout").get("background").asText()).isEqualTo("#112233");

        JsonNode versions = get("/api/v1/image-templates/" + templateId + "/versions", token).getBody();
        assertThat(versions).hasSize(2);
        assertThat(versions.get(0).get("revision").asInt()).isEqualTo(2);

        // 描述与品牌名可留空：只渲染标题
        JsonNode titleOnly = post("/api/v1/image-templates/" + templateId + "/render", token, Map.of(
                "title", "只有标题的一张", "count", 2)).getBody();
        assertThat(titleOnly).hasSize(2);

        // 模板列表的状态取值需要收敛
        assertThat(get("/api/v1/image-templates?projectId=" + projectId + "&status=DELETED", token)
                .getStatusCode().value()).isEqualTo(400);

        // 大画布 + 多张会超出单次像素预算
        JsonNode large = post("/api/v1/image-templates", token, Map.of(
                "projectId", projectId, "name", "大画布", "width", 2048, "height", 2048)).getBody();
        ResponseEntity<JsonNode> overBudget = postRaw("/api/v1/image-templates/" + large.get("id").asText()
                + "/render", token, Map.of("title", "超预算", "count", 6));
        assertThat(overBudget.getStatusCode().value()).isEqualTo(400);
        assertThat(overBudget.getBody().get("message").asText()).contains("像素");
    }

    @Test
    void validatesTemplateAndRenderInputs() {
        ResponseEntity<JsonNode> badSize = postRaw("/api/v1/image-templates", token, Map.of(
                "projectId", projectId, "name", "超大图", "width", 4000, "height", 400));
        assertThat(badSize.getStatusCode().value()).isEqualTo(400);

        ResponseEntity<JsonNode> badLayout = postRaw("/api/v1/image-templates", token, Map.of(
                "projectId", projectId, "name", "坏颜色", "width", 600, "height", 600,
                "layout", Map.of("background", "green", "slots", List.of(Map.of("field", "TITLE")))));
        assertThat(badLayout.getStatusCode().value()).isEqualTo(400);
        assertThat(badLayout.getBody().get("message").asText()).contains("背景色");

        JsonNode created = post("/api/v1/image-templates", token, Map.of(
                "projectId", projectId, "name", "标准图", "width", 600, "height", 600)).getBody();
        String templateId = created.get("id").asText();
        String otherId = post("/api/v1/image-templates", token, Map.of(
                "projectId", projectId, "name", "另一张图", "width", 600, "height", 600)).getBody()
                .get("id").asText();

        assertThat(postRaw("/api/v1/image-templates", token, Map.of(
                "projectId", projectId, "name", "标准图", "width", 600, "height", 600))
                .getStatusCode().value()).isEqualTo(409);

        // 改名撞已有名称同样返回 409，而不是 500
        assertThat(call(HttpMethod.PATCH, "/api/v1/image-templates/" + otherId, token,
                Map.of("name", "标准图")).getStatusCode().value()).isEqualTo(409);

        ResponseEntity<JsonNode> noTitle = postRaw("/api/v1/image-templates/" + templateId + "/render", token,
                Map.of("brand", "示例品牌"));
        assertThat(noTitle.getStatusCode().value()).isEqualTo(400);

        ResponseEntity<JsonNode> tooMany = postRaw("/api/v1/image-templates/" + templateId + "/render", token,
                Map.of("titles", java.util.stream.IntStream.range(0, 21).mapToObj(i -> "标题" + i).toList()));
        assertThat(tooMany.getStatusCode().value()).isEqualTo(400);

        ResponseEntity<JsonNode> archived = call(HttpMethod.PATCH, "/api/v1/image-templates/" + templateId, token,
                Map.of("archive", true));
        assertThat(archived.getBody().get("status").asText()).isEqualTo("ARCHIVED");
        assertThat(postRaw("/api/v1/image-templates/" + templateId + "/render", token,
                Map.of("title", "归档后渲染")).getStatusCode().value()).isEqualTo(400);

        // 改名不应把归档模板悄悄恢复为可用，显式恢复后才回到 ACTIVE
        ResponseEntity<JsonNode> renamed = call(HttpMethod.PATCH, "/api/v1/image-templates/" + templateId, token,
                Map.of("name", "标准图（归档）"));
        assertThat(renamed.getBody().get("status").asText()).isEqualTo("ARCHIVED");
        ResponseEntity<JsonNode> restored = call(HttpMethod.PATCH, "/api/v1/image-templates/" + templateId, token,
                Map.of("archive", false));
        assertThat(restored.getBody().get("status").asText()).isEqualTo("ACTIVE");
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

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, String bearer,
                                          Map<String, Object> body) {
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
