package cn.itence.geo.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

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
 * 私信聚合与自动回复端到端：能力位、同步去重、已读、人工回复与规则匹配。
 * 使用本地渠道替身（同时开放读取与回复），需要真实 MySQL。
 */
@EnabledIf("infrastructureConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DeliveryIntegrationTest {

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
    AutoReplyProcessor processor;

    @Autowired
    DeliveryRepository repository;

    private String token;
    private String projectId;
    private String otherProjectId;
    private String accountId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "私信租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        projectId = post("/api/v1/projects", token, Map.of("name", "私信客户")).getBody().get("id").asText();
        otherProjectId = post("/api/v1/projects", token, Map.of("name", "别家客户")).getBody().get("id").asText();
        accountId = post("/api/v1/channel-accounts/manual", token, Map.of(
                "projectId", projectId, "channel", "DOUYIN", "identifier", "dy-001",
                "displayName", "抖音主号", "dailyLimit", 10)).getBody().get("id").asText();
    }

    @Test
    void capabilitySyncDedupeAndReply() {
        JsonNode capabilities = get("/api/v1/channel-messages/capabilities?projectId=" + projectId, token).getBody();
        assertThat(capabilities).hasSize(1);
        assertThat(capabilities.get(0).get("readEnabled").asBoolean()).isTrue();
        assertThat(capabilities.get(0).get("replyEnabled").asBoolean()).isTrue();

        JsonNode first = post("/api/v1/channel-messages/sync", token, Map.of(
                "projectId", projectId, "accountId", accountId)).getBody();
        assertThat(first.get("fetched").asInt()).isEqualTo(2);
        assertThat(first.get("stored").asInt()).isEqualTo(2);

        JsonNode second = post("/api/v1/channel-messages/sync", token, Map.of(
                "projectId", projectId, "accountId", accountId)).getBody();
        // 固定消息号重复拉取时跳过，只新增一条随机消息
        assertThat(second.get("fetched").asInt()).isEqualTo(2);
        assertThat(second.get("stored").asInt()).isEqualTo(1);

        JsonNode messages = get("/api/v1/channel-messages?projectId=" + projectId + "&limit=50", token).getBody();
        assertThat(messages).hasSize(3);
        String unreadId = messages.get(0).get("id").asText();

        JsonNode read = post("/api/v1/channel-messages/" + unreadId + "/read", token, Map.of()).getBody();
        assertThat(read.get("readAt").isNull()).isFalse();

        JsonNode replied = post("/api/v1/channel-messages/" + unreadId + "/replies", token,
                Map.of("content", "我们按面积报价，可以先发一下户型")).getBody();
        assertThat(replied.get("repliedAt").isNull()).isFalse();

        JsonNode after = get("/api/v1/channel-messages?projectId=" + projectId + "&limit=50", token).getBody();
        assertThat(after).hasSize(4);
        assertThat(after.get(0).get("direction").asText()).isEqualTo("OUT");
    }

    @Test
    void autoReplyMatchesKeywordOnce() {
        post("/api/v1/auto-reply-rules", token, Map.of(
                "projectId", projectId, "matchType", "KEYWORD", "keywords", java.util.List.of("收费", "价格"),
                "replyText", "我们按面积收费，先发户型可以给报价", "priority", 10));
        post("/api/v1/auto-reply-rules", token, Map.of(
                "projectId", projectId, "matchType", "DEFAULT",
                "replyText", "收到，稍后回复你", "priority", 500));

        post("/api/v1/channel-messages/sync", token, Map.of("projectId", projectId, "accountId", accountId));

        int first = processor.processBatch(20);
        assertThat(first).isGreaterThanOrEqualTo(2);

        JsonNode logs = get("/api/v1/auto-reply-logs?projectId=" + projectId + "&limit=50", token).getBody();
        assertThat(logs.size()).isGreaterThanOrEqualTo(2);
        boolean hasSent = false;
        for (JsonNode log : logs) {
            if ("SENT".equals(log.get("status").asText())) {
                hasSent = true;
            }
        }
        assertThat(hasSent).isTrue();

        int before = logs.size();
        processor.processBatch(20);
        JsonNode after = get("/api/v1/auto-reply-logs?projectId=" + projectId + "&limit=50", token).getBody();
        assertThat(after.size()).isEqualTo(before);

        // 命中的关键词规则应写入 OUT 消息
        JsonNode out = get("/api/v1/channel-messages?projectId=" + projectId + "&limit=50", token).getBody();
        long outs = 0;
        for (JsonNode row : out) {
            if ("OUT".equals(row.get("direction").asText())) {
                outs++;
            }
        }
        assertThat(outs).isGreaterThanOrEqualTo(1);
    }

    @Test
    void pendingAutoReplyCanBeScopedToTenant() {
        post("/api/v1/channel-messages/sync", token, Map.of("projectId", projectId, "accountId", accountId));
        String tenantId = jdbc.queryForObject("SELECT tenant_id FROM client_project WHERE id = ?",
                String.class, projectId);
        // 另一个租户也有一条待回复消息，用于验证分片过滤真正排除其他租户
        String otherTenantId = UUID.randomUUID().toString();
        String otherProjectId = UUID.randomUUID().toString();
        String otherAccountId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO tenant (id, name, timezone, created_at) VALUES (?, ?, ?, ?)",
                otherTenantId, "别家租户", "Asia/Shanghai", Timestamp.from(now));
        jdbc.update("INSERT INTO client_project (id, tenant_id, name, status, created_at) VALUES (?, ?, ?, ?, ?)",
                otherProjectId, otherTenantId, "别家项目", "ACTIVE", Timestamp.from(now));
        jdbc.update("INSERT INTO channel_account (id, tenant_id, project_id, channel, account_identifier, "
                        + "display_name, source, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                otherAccountId, otherTenantId, otherProjectId, "DOUYIN", "dy-other-tenant", "别家号", "MANUAL",
                UUID.randomUUID().toString(), Timestamp.from(now));
        repository.insertMessage(new ChannelMessage(UUID.randomUUID().toString(), otherTenantId, otherProjectId,
                otherAccountId, "DOUYIN", "conv-other", "msg-other-tenant", "IN", "客户",
                "其他租户的咨询", now, null, null, now));

        int all = repository.pendingAutoReply(20, null).size();
        assertThat(all).isEqualTo(3);
        assertThat(repository.pendingAutoReply(20, tenantId)).hasSize(2);
        assertThat(repository.pendingAutoReply(20, otherTenantId)).hasSize(1);
        assertThat(repository.pendingAutoReply(20, "00000000-0000-0000-0000-000000000000")).isEmpty();
    }

    @Test
    void rejectsForeignAccountAndRuleValidation() {
        String foreignAccount = post("/api/v1/channel-accounts/manual", token, Map.of(
                "projectId", otherProjectId, "channel", "DOUYIN", "identifier", "dy-other",
                "displayName", "别家号", "dailyLimit", 5)).getBody().get("id").asText();

        ResponseEntity<JsonNode> sync = postRaw("/api/v1/channel-messages/sync", token, Map.of(
                "projectId", projectId, "accountId", foreignAccount));
        assertThat(sync.getStatusCode().value()).isEqualTo(404);

        ResponseEntity<JsonNode> noKeyword = postRaw("/api/v1/auto-reply-rules", token, Map.of(
                "projectId", projectId, "matchType", "KEYWORD", "keywords", java.util.List.of(),
                "replyText", "缺少关键词"));
        assertThat(noKeyword.getStatusCode().value()).isEqualTo(400);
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
