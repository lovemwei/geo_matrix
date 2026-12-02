package cn.itence.geo.channel;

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

/** 渠道账号、发布开关、撤销授权、当日额度与分组版本控制在真实 MySQL 上的验证。 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ChannelAccountIntegrationTest {

    static boolean dbConfigured() {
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
    private String otherProjectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "渠道租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "账号客户", "displayName", "账号"))
                .getBody().get("id").asText();
        otherProjectId = post("/api/v1/projects", token, Map.of("name", "别家客户", "displayName", "别家"))
                .getBody().get("id").asText();
    }

    @Test
    void registerAccountCreatesQuotaBucketAndRejectsDuplicates() {
        JsonNode account = post("/api/v1/channel-accounts/manual", token, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "https://www.douyin.com/user/abc/",
                "displayName", "甲账号", "dailyLimit", 15)).getBody();
        assertThat(account.get("accountIdentifier").asText()).isEqualTo("www.douyin.com/user/abc");
        assertThat(account.get("authStatus").asText()).isEqualTo("ACTIVE");
        assertThat(account.get("publishEnabled").asBoolean()).isTrue();
        assertThat(account.get("dailyLimit").asInt()).isEqualTo(15);

        ResponseEntity<JsonNode> duplicate = postRaw("/api/v1/channel-accounts/manual", token, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "www.douyin.com/user/abc",
                "displayName", "重复账号"));
        assertThat(duplicate.getStatusCode().value()).isEqualTo(409);

        JsonNode quota = get("/api/v1/channel-accounts/" + account.get("id").asText() + "/quota", token).getBody();
        assertThat(quota.get("dailyLimit").asInt()).isEqualTo(15);
        assertThat(quota.get("used").asInt()).isZero();
        assertThat(quota.get("remaining").asInt()).isEqualTo(15);
        assertThat(quota.get("timezone").asText()).isEqualTo("Asia/Shanghai");
    }

    @Test
    void publishSwitchAndRevokeAreIndependent() {
        String accountId = register("DOUYIN", "dy-1", "抖音一号");
        JsonNode paused = call(HttpMethod.PATCH, "/api/v1/channel-accounts/" + accountId, token,
                Map.of("publishEnabled", false)).getBody();
        assertThat(paused.get("publishEnabled").asBoolean()).isFalse();
        assertThat(paused.get("authStatus").asText()).isEqualTo("ACTIVE");

        JsonNode revoked = post("/api/v1/channel-accounts/" + accountId + "/revoke", token, Map.of()).getBody();
        assertThat(revoked.get("authStatus").asText()).isEqualTo("REVOKED");
        assertThat(revoked.get("publishEnabled").asBoolean()).isFalse();

        ResponseEntity<JsonNode> invalid = call(HttpMethod.PATCH, "/api/v1/channel-accounts/" + accountId, token,
                Map.of("authStatus", "REVOKED", "publishEnabled", true));
        assertThat(invalid.getStatusCode().value()).isEqualTo(400);
    }

    @Test
    void accountListFiltersByChannelAndProjectIsolation() {
        register("DOUYIN", "dy-1", "抖音一号");
        register("XIAOHONGSHU", "xhs-1", "小红书一号");

        JsonNode douyin = get("/api/v1/channel-accounts?projectId=" + projectId + "&channel=DOUYIN", token).getBody();
        assertThat(douyin).hasSize(1);
        assertThat(douyin.get(0).get("channel").asText()).isEqualTo("DOUYIN");

        String otherAccount = post("/api/v1/channel-accounts/manual", token, Map.of(
                "projectId", otherProjectId, "channel", "DOUYIN", "identifier", "other-1",
                "displayName", "别家账号")).getBody().get("id").asText();

        String operatorToken = createOperatorAndLogin();
        assertThat(get("/api/v1/channel-accounts/" + otherAccount + "/quota", operatorToken)
                .getStatusCode().value()).isEqualTo(404);
        assertThat(get("/api/v1/channel-accounts?projectId=" + otherProjectId, operatorToken)
                .getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void groupMembersUseVersionControl() {
        String first = register("DOUYIN", "dy-1", "抖音一号");
        String second = register("DOUYIN", "dy-2", "抖音二号");
        JsonNode group = post("/api/v1/account-groups", token, Map.of("projectId", projectId, "name", "主力账号"))
                .getBody();
        String groupId = group.get("id").asText();
        assertThat(group.get("version").asInt()).isEqualTo(1);

        JsonNode updated = call(HttpMethod.PUT, "/api/v1/account-groups/" + groupId + "/members", token,
                Map.of("version", 1, "accountIds", List.of(first, second))).getBody();
        assertThat(updated.get("version").asInt()).isEqualTo(2);
        assertThat(updated.get("accountIds")).hasSize(2);

        ResponseEntity<JsonNode> stale = call(HttpMethod.PUT, "/api/v1/account-groups/" + groupId + "/members",
                token, Map.of("version", 1, "accountIds", List.of(first)));
        assertThat(stale.getStatusCode().value()).isEqualTo(409);
        assertThat(stale.getBody().get("code").asText()).isEqualTo("ACCOUNT_GROUP_VERSION_STALE");

        String foreign = post("/api/v1/channel-accounts/manual", token, Map.of(
                "projectId", otherProjectId, "channel", "DOUYIN", "identifier", "other-2",
                "displayName", "别家账号")).getBody().get("id").asText();
        ResponseEntity<JsonNode> wrongProject = call(HttpMethod.PUT,
                "/api/v1/account-groups/" + groupId + "/members", token,
                Map.of("version", 2, "accountIds", List.of(foreign)));
        assertThat(wrongProject.getStatusCode().value()).isEqualTo(400);
    }

    private String register(String channel, String identifier, String name) {
        return post("/api/v1/channel-accounts/manual", token, Map.of(
                "projectId", projectId, "channel", channel, "identifier", identifier,
                "displayName", name)).getBody().get("id").asText();
    }

    private String createOperatorAndLogin() {
        String tenantId = get("/api/v1/auth/me", token).getBody().get("tenantId").asText();
        post("/api/v1/tenants/" + tenantId + "/members", token, Map.of(
                "username", "op1", "displayName", "运营甲", "password", "Operator@123", "role", "OPERATOR"));
        return post("/api/v1/auth/login", null, Map.of("username", "op1", "password", "Operator@123"))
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
