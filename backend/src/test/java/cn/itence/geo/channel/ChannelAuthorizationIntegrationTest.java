package cn.itence.geo.channel;

import static org.assertj.core.api.Assertions.assertThat;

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

/** 渠道官方授权：发起、提交授权码换取令牌、state 校验、过期拒绝与撤销清理。 */
@EnabledIf("dbConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "geo.channel.token-secret=integration-test-token-secret")
class ChannelAuthorizationIntegrationTest {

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

    @Autowired
    ChannelTokenCipher cipher;

    private String adminToken;
    private String projectId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "授权租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        adminToken = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", adminToken, Map.of("name", "授权客户"))
                .getBody().get("id").asText();
    }

    @Test
    void authorizationStoresEncryptedTokenAndActivatesAccount() {
        String accountId = registerAccount();
        JsonNode started = startAuthorization(accountId);
        String state = started.get("state").asText();
        assertThat(started.get("authorizeUrl").asText()).contains(state);

        JsonNode account = complete(started.get("authorizationId").asText(), "auth-code-1", state).getBody();
        assertThat(account.get("authStatus").asText()).isEqualTo("ACTIVE");
        assertThat(account.get("source").asText()).isEqualTo("OAUTH");
        assertThat(account.get("authProvider").asText()).isEqualTo("stub");
        assertThat(account.get("authExpiresAt").isNull()).isFalse();

        // 令牌不落明文：数据库只存加密引用，且能用同一密钥解密回原始令牌
        String stored = jdbc.queryForObject("SELECT auth_token_ref FROM channel_account WHERE id = ?",
                String.class, accountId);
        assertThat(stored).isNotBlank();
        assertThat(stored).doesNotContain("stub-token-");
        assertThat(cipher.decrypt(stored)).startsWith("stub-token-");
    }

    @Test
    void wrongStateIsRejected() {
        String accountId = registerAccount();
        JsonNode started = startAuthorization(accountId);
        ResponseEntity<JsonNode> response = complete(started.get("authorizationId").asText(), "auth-code", "wrong-state");
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().get("code").asText()).isEqualTo("CHANNEL_AUTHORIZATION_INVALID");
        assertThat(jdbc.queryForObject("SELECT auth_token_ref FROM channel_account WHERE id = ?", String.class,
                accountId)).isNull();
    }

    @Test
    void expiredAuthorizationIsRejected() {
        String accountId = registerAccount();
        JsonNode started = startAuthorization(accountId);
        String authId = started.get("authorizationId").asText();
        jdbc.update("UPDATE channel_authorization SET expires_at = DATE_SUB(NOW(6), INTERVAL 1 MINUTE) WHERE id = ?",
                authId);

        ResponseEntity<JsonNode> response = complete(authId, "auth-code", started.get("state").asText());
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getBody().get("code").asText()).isEqualTo("CHANNEL_AUTHORIZATION_INVALID");
    }

    @Test
    void revokeClearsTokenClosesSwitchAndInvalidatesPendingSession() {
        String accountId = registerAccount();
        JsonNode started = startAuthorization(accountId);
        String authId = started.get("authorizationId").asText();
        complete(authId, "auth-code", started.get("state").asText());

        JsonNode revoked = post("/api/v1/channel-accounts/" + accountId + "/revoke", adminToken, Map.of()).getBody();
        assertThat(revoked.get("authStatus").asText()).isEqualTo("REVOKED");
        assertThat(revoked.get("publishEnabled").asBoolean()).isFalse();
        assertThat(revoked.get("authProvider").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT auth_token_ref FROM channel_account WHERE id = ?", String.class,
                accountId)).isNull();

        // 撤销后仍待完成的旧会话不能把账号重新置为已授权
        JsonNode pending = startAuthorization(accountId);
        post("/api/v1/channel-accounts/" + accountId + "/revoke", adminToken, Map.of());
        ResponseEntity<JsonNode> stale = complete(pending.get("authorizationId").asText(), "auth-code",
                pending.get("state").asText());
        assertThat(stale.getStatusCode().value()).isEqualTo(409);
    }

    @Test
    void reauthorizationAfterRevokeIsAllowed() {
        String accountId = registerAccount();
        JsonNode first = startAuthorization(accountId);
        complete(first.get("authorizationId").asText(), "auth-code", first.get("state").asText());
        post("/api/v1/channel-accounts/" + accountId + "/revoke", adminToken, Map.of());

        ResponseEntity<JsonNode> second = post("/api/v1/channel-authorizations", adminToken,
                Map.of("projectId", projectId, "accountId", accountId));
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        assertThat(second.getBody().get("authorizationId").asText()).isNotBlank();
    }

    @Test
    void completingAnAlreadyAuthorizedAccountIsRejected() {
        String accountId = registerAccount();
        JsonNode started = startAuthorization(accountId);
        complete(started.get("authorizationId").asText(), "auth-code", started.get("state").asText());

        ResponseEntity<JsonNode> again = post("/api/v1/channel-authorizations", adminToken,
                Map.of("projectId", projectId, "accountId", accountId));
        assertThat(again.getStatusCode().value()).isEqualTo(409);
    }

    private JsonNode startAuthorization(String accountId) {
        return post("/api/v1/channel-authorizations", adminToken,
                Map.of("projectId", projectId, "accountId", accountId)).getBody();
    }

    private ResponseEntity<JsonNode> complete(String authorizationId, String code, String state) {
        return post("/api/v1/channel-authorizations/" + authorizationId + "/complete", adminToken,
                Map.of("code", code, "state", state));
    }

    private String registerAccount() {
        return post("/api/v1/channel-accounts/manual", adminToken, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "auth-" + System.nanoTime(),
                "displayName", "授权账号", "dailyLimit", 5)).getBody().get("id").asText();
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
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
