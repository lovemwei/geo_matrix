package cn.itence.geo.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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

import cn.itence.geo.common.audit.AuditRecorder;

/**
 * 真实 MySQL 8.0.35 上的幂等与审计集成验证（对应 S1 验收：同键同请求返回原结果、
 * 同键不同内容返回 409，并发同键业务只执行一次）。
 *
 * 本项目不使用 Docker：需预先创建测试库，并设置 GEO_TEST_DB_URL/GEO_TEST_DB_USER/
 * GEO_TEST_DB_PASSWORD 三个环境变量后运行；未设置时自动跳过。
 * 测试键带运行前缀（RUN_ID），不会与历史数据串扰。
 */
@EnabledIf("testDatabaseConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdempotencyAndAuditIntegrationTest {

    /** 本机库跨次运行防串扰 */
    private static final String RUN_ID = Long.toHexString(System.currentTimeMillis());

    static boolean testDatabaseConfigured() {
        return env("GEO_TEST_DB_URL") != null;
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> env("GEO_TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> env("GEO_TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> env("GEO_TEST_DB_PASSWORD"));
    }

    @Autowired
    TestRestTemplate rest;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AuditRecorder auditRecorder;

    @Autowired
    ObjectMapper objectMapper;

    @BeforeEach
    void resetCalls() {
        TestEchoController.CALLS.set(0);
    }

    @Test
    void sameKeySameRequestReplaysOriginalResult() throws Exception {
        ResponseEntity<String> first = postEcho(key("replay"), "{\"a\":1}");
        ResponseEntity<String> second = postEcho(key("replay"), "{\"a\":1}");

        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(callSeq(second)).isEqualTo(1);
        assertThat(TestEchoController.CALLS.get()).isEqualTo(1);
    }

    @Test
    void sameKeyDifferentBodyReturns409Conflict() {
        ResponseEntity<String> first = postEcho(key("conflict"), "{\"a\":1}");
        ResponseEntity<String> second = postEcho(key("conflict"), "{\"a\":2}");

        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(second.getStatusCode().value()).isEqualTo(409);
        assertThat(errorCode(second)).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
        assertThat(TestEchoController.CALLS.get()).isEqualTo(1);
    }

    @Test
    void slowEndpointGuarantees409InProgressForConcurrentSameKey() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Callable<ResponseEntity<String>> task = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                return postSlowEcho(key("slow"), "{\"a\":1}");
            };
            Future<ResponseEntity<String>> first = pool.submit(task);
            Future<ResponseEntity<String>> second = pool.submit(task);
            ResponseEntity<String> r1 = first.get(15, TimeUnit.SECONDS);
            ResponseEntity<String> r2 = second.get(15, TimeUnit.SECONDS);

            List<Integer> statuses = List.of(r1.getStatusCode().value(), r2.getStatusCode().value());
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            ResponseEntity<String> conflict = r1.getStatusCode().value() == 409 ? r1 : r2;
            assertThat(errorCode(conflict)).isEqualTo("IDEMPOTENCY_IN_PROGRESS");
            assertThat(TestEchoController.CALLS.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void errorResponseIsReplayedForSameKey() {
        ResponseEntity<String> first = post("/api/v1/test-idempotency/business-error", key("error"), "{}");
        ResponseEntity<String> second = post("/api/v1/test-idempotency/business-error", key("error"), "{}");

        assertThat(first.getStatusCode().value()).isEqualTo(400);
        assertThat(second.getStatusCode().value()).isEqualTo(400);
        assertThat(second.getBody()).isEqualTo(first.getBody());
        assertThat(errorCode(second)).isEqualTo("VALIDATION_FAILED");
        assertThat(TestEchoController.CALLS.get()).isEqualTo(1);
    }

    @Test
    void requestsWithoutKeyAreNotDeduplicated() {
        postEcho(null, "{\"a\":1}");
        postEcho(null, "{\"a\":1}");

        assertThat(TestEchoController.CALLS.get()).isEqualTo(2);
    }

    @Test
    void sameKeyOnDifferentScopeExecutesIndependently() {
        ResponseEntity<String> echo = postEcho(key("scope"), "{\"a\":1}");
        ResponseEntity<String> slowEcho = postSlowEcho(key("scope"), "{\"a\":1}");

        assertThat(echo.getStatusCode().value()).isEqualTo(200);
        assertThat(slowEcho.getStatusCode().value()).isEqualTo(200);
        assertThat(TestEchoController.CALLS.get()).isEqualTo(2);
    }

    @Test
    void replayedResponseKeepsCorsHeaders() {
        HttpHeaders headers = jsonHeaders(key("cors"));
        headers.setOrigin("http://127.0.0.1:5173");
        String url = "/api/v1/test-idempotency/echo";

        ResponseEntity<String> first = rest.exchange(url, HttpMethod.POST, new HttpEntity<>("{\"a\":1}", headers), String.class);
        ResponseEntity<String> second = rest.exchange(url, HttpMethod.POST, new HttpEntity<>("{\"a\":1}", headers), String.class);

        assertThat(first.getHeaders().getAccessControlAllowOrigin()).isEqualTo("http://127.0.0.1:5173");
        // 重放由幂等过滤器直接写出：CORS 过滤器必须在外层，否则浏览器读不到该响应
        assertThat(second.getHeaders().getAccessControlAllowOrigin()).isEqualTo("http://127.0.0.1:5173");
        assertThat(second.getBody()).isEqualTo(first.getBody());
    }

    @Test
    void idempotencyRecordRowBecomesCompleted() {
        postEcho(key("row"), "{\"a\":9}");

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, response_status, response_content_type, scope FROM idempotency_record WHERE idem_key = ?",
                key("row"));
        assertThat(row.get("status")).isEqualTo("COMPLETED");
        assertThat(row.get("response_status")).isEqualTo(200);
        assertThat((String) row.get("response_content_type")).contains("application/json");
        assertThat((String) row.get("scope")).startsWith("POST /api/v1/");
    }

    @Test
    void auditRecorderPersistsEntry() {
        auditRecorder.record(new AuditRecorder.AuditEntry(
                key("tenant"), "operator-1", key("test-action"), "project", "project-1", "req-1",
                Map.of("reason", "集成测试", "count", 3)));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT tenant_id, operator_id, action, entity_type, entity_id, request_id, detail "
                        + "FROM audit_log WHERE tenant_id = ? AND action = ?",
                key("tenant"), key("test-action"));
        assertThat(row.get("operator_id")).isEqualTo("operator-1");
        assertThat(row.get("entity_type")).isEqualTo("project");
        assertThat(row.get("entity_id")).isEqualTo("project-1");
        assertThat(row.get("request_id")).isEqualTo("req-1");
        assertThat((String) row.get("detail")).contains("reason").contains("集成测试");
    }

    private String key(String suffix) {
        return RUN_ID + "-" + suffix;
    }

    private static String env(String name) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? null : value;
    }

    private ResponseEntity<String> postEcho(String key, String body) {
        return post("/api/v1/test-idempotency/echo", key, body);
    }

    private ResponseEntity<String> postSlowEcho(String key, String body) {
        return post("/api/v1/test-idempotency/slow-echo", key, body);
    }

    private ResponseEntity<String> post(String path, String key, String body) {
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, jsonHeaders(key)), String.class);
    }

    private HttpHeaders jsonHeaders(String key) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (key != null) {
            headers.set("Idempotency-Key", key);
        }
        return headers;
    }

    private int callSeq(ResponseEntity<String> response) throws Exception {
        JsonNode node = objectMapper.readTree(response.getBody());
        return node.get("callSeq").asInt();
    }

    private String errorCode(ResponseEntity<String> response) {
        try {
            return objectMapper.readTree(response.getBody()).get("code").asText();
        } catch (Exception ex) {
            throw new AssertionError("错误响应不是合法 JSON: " + response.getBody(), ex);
        }
    }
}
