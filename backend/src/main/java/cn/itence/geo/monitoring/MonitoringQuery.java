package cn.itence.geo.monitoring;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.channel.ChannelEventRepository;
import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.creation.CreationRepository;
import cn.itence.geo.creation.GrainRepository;
import cn.itence.geo.project.ProjectAccessGuard;
import cn.itence.geo.publishing.PreviewRepository;

/**
 * 运行可见性（设计文档 §11）：可执行队列积压与最老延迟、阻塞与待确认数量、
 * 回调事件、模型任务失败率、账号与算粒状态。
 */
@Component
public class MonitoringQuery {

    private final PreviewRepository items;
    private final ChannelRepository channels;
    private final ChannelEventRepository events;
    private final CreationRepository creations;
    private final GrainRepository grain;
    private final ProjectAccessGuard guard;

    public MonitoringQuery(PreviewRepository items, ChannelRepository channels, ChannelEventRepository events,
                           CreationRepository creations, GrainRepository grain, ProjectAccessGuard guard) {
        this.items = items;
        this.channels = channels;
        this.events = events;
        this.creations = creations;
        this.grain = grain;
        this.guard = guard;
    }

    public record PublishMetrics(long queueBacklog, long oldestDelaySeconds, Map<String, Long> statusCounts,
                                 long unknownCount, long manualRequiredCount, long blockedCount,
                                 long attemptsTotal, long attemptsFailed, double attemptFailureRate) {
    }

    public record CreationMetrics(long jobsTotal, long jobsFailed, long jobsPending, double failureRate) {
    }

    public record Monitoring(Instant generatedAt, String projectId, PublishMetrics publish,
                             CreationMetrics creation, Map<String, Long> channelEvents,
                             Map<String, Long> accounts, Map<String, Long> grain,
                             Map<String, Long> recovery) {
    }

    @Transactional(readOnly = true)
    public Monitoring query(AuthenticatedOperator operator, String projectId) {
        var project = guard.requireViewable(operator, projectId);
        String tenantId = operator.tenantId();
        Instant now = Instant.now();

        PublishMetrics publish = publishMetrics(tenantId, now);
        CreationMetrics creation = creationMetrics(tenantId);
        Map<String, Long> channelEvents = events.counts(tenantId);
        Map<String, Long> accounts = accountMetrics(tenantId, project.id());
        Map<String, Long> grainMetrics = grainMetrics(tenantId);
        Map<String, Long> recovery = recoveryMetrics(tenantId);
        return new Monitoring(now, project.id(), publish, creation, channelEvents, accounts, grainMetrics, recovery);
    }

    private PublishMetrics publishMetrics(String tenantId, Instant now) {
        long backlog = items.jdbcLong("SELECT COUNT(*) FROM publish_item i JOIN publish_plan p "
                + "ON p.id = i.plan_id AND p.tenant_id = i.tenant_id "
                + "WHERE i.tenant_id = ? AND i.status IN ('PENDING', 'RETRY_WAIT') AND i.scheduled_at <= ? "
                + "AND p.mode <> 'MANUAL' AND p.status IN ('SCHEDULED', 'ACTIVE')", tenantId, now);
        Instant oldest = jdbcOldest(tenantId, now);
        long delay = oldest == null ? 0 : Math.max(0, now.getEpochSecond() - oldest.getEpochSecond());
        Map<String, Long> statusCounts = statusCounts(tenantId);
        return new PublishMetrics(backlog, delay, statusCounts,
                statusCounts.getOrDefault("UNKNOWN", 0L),
                statusCounts.getOrDefault("MANUAL_REQUIRED", 0L),
                statusCounts.getOrDefault("BLOCKED", 0L),
                attemptsTotal(tenantId), attemptsFailed(tenantId), attemptFailureRate(tenantId));
    }

    private Instant jdbcOldest(String tenantId, Instant now) {
        return items.oldestDueScheduledAt(tenantId, now).orElse(null);
    }

    private CreationMetrics creationMetrics(String tenantId) {
        Long total = creations.jobTotal(tenantId);
        Long failed = creations.jobCountByStatus(tenantId, "FAILED");
        Long pending = creations.jobCountByStatus(tenantId, "PENDING");
        long t = total == null ? 0 : total;
        long f = failed == null ? 0 : failed;
        long p = pending == null ? 0 : pending;
        return new CreationMetrics(t, f, p, t == 0 ? 0.0 : Math.round(f * 10000.0 / t) / 10000.0);
    }

    private Map<String, Long> accountMetrics(String tenantId, String projectId) {
        var accounts = channels.listAccounts(tenantId, projectId, null, null, null, null);
        long available = accounts.stream().filter(a -> "ACTIVE".equals(a.status())
                && "ACTIVE".equals(a.authStatus()) && a.publishEnabled()).count();
        Map<String, Long> result = new LinkedHashMap<>();
        result.put("available", available);
        result.put("unavailable", accounts.size() - available);
        return result;
    }

    private Map<String, Long> grainMetrics(String tenantId) {
        GrainRepository.Wallet wallet = grain.wallet(tenantId);
        Map<String, Long> result = new LinkedHashMap<>();
        result.put("available", wallet.available());
        result.put("frozen", wallet.frozen());
        return result;
    }

    private Map<String, Long> recoveryMetrics(String tenantId) {
        return items.recoveryAttemptCounts(tenantId);
    }

    private Map<String, Long> statusCounts(String tenantId) {
        return items.statusCounts(tenantId);
    }

    private long attemptsTotal(String tenantId) {
        Long value = items.jdbcLong("SELECT COUNT(*) FROM publish_attempt WHERE tenant_id = ?", tenantId);
        return value == null ? 0 : value;
    }

    private long attemptsFailed(String tenantId) {
        Long value = items.jdbcLong("SELECT COUNT(*) FROM publish_attempt WHERE tenant_id = ? "
                + "AND result IN ('FAILED', 'RETRY_WAIT')", tenantId);
        return value == null ? 0 : value;
    }

    private double attemptFailureRate(String tenantId) {
        long total = attemptsTotal(tenantId);
        long failed = attemptsFailed(tenantId);
        return total == 0 ? 0.0 : Math.round(failed * 10000.0 / total) / 10000.0;
    }
}
