package cn.itence.geo.media;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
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
 * 素材处理队列的口径用例：同素材只排一个未完成任务、失败退避、租约过期收复与次数上限。
 * 只依赖真实 MySQL，不碰对象存储；真实派生见 {@link MediaVariantIntegrationTest}。
 */
@EnabledIf("databaseConfigured")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MediaProcessingQueueIntegrationTest {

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

    @Autowired
    MediaProcessingRepository jobs;

    private String token;
    private String projectId;
    private String tenantId;
    private String memberId;

    @BeforeEach
    void reset() {
        DbCleaner.cleanBusinessData(jdbc);
        post("/api/v1/auth/bootstrap", null, Map.of(
                "tenantName", "队列租户", "adminUsername", "admin", "adminPassword", "Admin@12345",
                "adminDisplayName", "管理员"));
        token = post("/api/v1/auth/login", null, Map.of("username", "admin", "password", "Admin@12345"))
                .getBody().get("token").asText();
        tenantId = jdbc.queryForObject("SELECT id FROM tenant LIMIT 1", String.class);
        memberId = jdbc.queryForObject("SELECT id FROM tenant_member LIMIT 1", String.class);
        projectId = post("/api/v1/projects", token, Map.of("name", "队列客户")).getBody().get("id").asText();
    }

    @Test
    void activeJobIsReusedAndNewJobAllowedAfterCompletion() {
        String assetId = insertAsset("queue-a.png");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

        String first = jobs.enqueue(tenantId, projectId, assetId, "DERIVE", memberId, now).orElseThrow();
        String second = jobs.enqueue(tenantId, projectId, assetId, "REGENERATE", memberId, now).orElseThrow();
        assertThat(second).isEqualTo(first);
        assertThat(jobs.countForAsset(assetId)).isEqualTo(1);

        List<MediaProcessingJob> claimed = jobs.claim(5, Duration.ofSeconds(30), 3, now);
        assertThat(claimed).hasSize(1);
        assertThat(claimed.get(0).status()).isEqualTo("RUNNING");
        assertThat(claimed.get(0).attempts()).isEqualTo(1);

        assertThat(jobs.complete(first, 1, now)).isTrue();
        assertThat(jobs.find(first).orElseThrow().status()).isEqualTo("READY");
        String third = jobs.enqueue(tenantId, projectId, assetId, "REGENERATE", memberId, now).orElseThrow();
        assertThat(third).isNotEqualTo(first);
        assertThat(jobs.countForAsset(assetId)).isEqualTo(2);
    }

    @Test
    void failBacksOffAndStopsAtMaxAttempts() {
        String assetId = insertAsset("queue-b.png");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String jobId = jobs.enqueue(tenantId, projectId, assetId, "DERIVE", memberId, now).orElseThrow();

        MediaProcessingJob first = jobs.claim(5, Duration.ofSeconds(30), 2, now).get(0);
        jobs.fail(first, "对象存储不可用", 2, Duration.ofSeconds(60), now);

        MediaProcessingJob waiting = jobs.find(jobId).orElseThrow();
        assertThat(waiting.status()).isEqualTo("PENDING");
        assertThat(waiting.lastError()).isEqualTo("对象存储不可用");
        assertThat(waiting.availableAt()).isAfterOrEqualTo(now.plusSeconds(60));
        assertThat(jobs.claim(5, Duration.ofSeconds(30), 2, now)).isEmpty();

        MediaProcessingJob second = jobs.claim(5, Duration.ofSeconds(30), 2, now.plusSeconds(61)).get(0);
        assertThat(second.attempts()).isEqualTo(2);
        jobs.fail(second, "对象存储仍不可用", 2, Duration.ofSeconds(60), now.plusSeconds(61));

        MediaProcessingJob failed = jobs.find(jobId).orElseThrow();
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.lastError()).isEqualTo("对象存储仍不可用");
        // 失败后允许再次提交重算
        assertThat(jobs.enqueue(tenantId, projectId, assetId, "REGENERATE", memberId, now)).isPresent();
    }

    @Test
    void processingExtendsLeaseOnlyForCurrentAttempt() {
        String assetId = insertAsset("queue-extend.png");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String jobId = jobs.enqueue(tenantId, projectId, assetId, "DERIVE", memberId, now).orElseThrow();

        MediaProcessingJob claimed = jobs.claim(5, Duration.ofSeconds(30), 3, now).get(0);
        Instant extendedAt = now.plusSeconds(10);
        assertThat(jobs.extendLease(jobId, claimed.attempts(), Duration.ofSeconds(60), extendedAt)).isTrue();
        assertThat(jobs.find(jobId).orElseThrow().leaseExpiresAt())
                .isAfterOrEqualTo(extendedAt.plusSeconds(59));
        // 旧一次尝试不能续租已重新认领的任务
        assertThat(jobs.extendLease(jobId, claimed.attempts() - 1, Duration.ofSeconds(60), extendedAt)).isFalse();
    }

    @Test
    void expiredLeaseIsReclaimedOrFailedAtLimit() {
        String assetId = insertAsset("queue-c.png");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String jobId = jobs.enqueue(tenantId, projectId, assetId, "DERIVE", memberId, now).orElseThrow();

        jobs.claim(5, Duration.ofSeconds(1), 3, now);
        List<MediaProcessingJob> reclaimed = jobs.claim(5, Duration.ofSeconds(1), 3, now.plusSeconds(2));
        assertThat(reclaimed).hasSize(1);
        assertThat(reclaimed.get(0).id()).isEqualTo(jobId);
        assertThat(reclaimed.get(0).attempts()).isEqualTo(2);

        // 上限 2：租约再次过期时直接置失败，不再回到队列
        assertThat(jobs.claim(5, Duration.ofSeconds(1), 2, now.plusSeconds(4))).isEmpty();
        MediaProcessingJob failed = jobs.find(jobId).orElseThrow();
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.lastError()).contains("处理租约超时");
    }

    private String insertAsset(String name) {
        String id = UUID.randomUUID().toString();
        Instant now = Instant.now();
        jdbc.update("INSERT INTO media_asset (id, tenant_id, project_id, group_id, source, original_name, object_key, "
                        + "content_type, size_bytes, width, height, checksum, status, created_by, created_at, "
                        + "updated_at, completed_at) "
                        + "VALUES (?, ?, ?, NULL, 'MANUAL', ?, ?, 'image/png', 2048, 100, 100, NULL, 'READY', ?, ?, ?, ?)",
                id, tenantId, projectId, name, projectId + "/media/" + id + "/" + name, memberId,
                Timestamp.from(now), Timestamp.from(now), Timestamp.from(now));
        return id;
    }

    private ResponseEntity<JsonNode> post(String path, String bearer, Map<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String effectiveBearer = bearer == null ? token : bearer;
        if (effectiveBearer != null) {
            headers.setBearerAuth(effectiveBearer);
        }
        ResponseEntity<String> raw = rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers),
                String.class);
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
