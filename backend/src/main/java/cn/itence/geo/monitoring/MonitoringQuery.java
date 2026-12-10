package cn.itence.geo.monitoring;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.channel.ChannelEventRepository;
import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.creation.CreationRepository;
import cn.itence.geo.creation.GrainRepository;
import cn.itence.geo.media.MediaProcessingRepository;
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
    private final MediaProcessingRepository mediaJobs;
    private final ProjectAccessGuard guard;

    public MonitoringQuery(PreviewRepository items, ChannelRepository channels, ChannelEventRepository events,
                           CreationRepository creations, GrainRepository grain,
                           MediaProcessingRepository mediaJobs, ProjectAccessGuard guard) {
        this.items = items;
        this.channels = channels;
        this.events = events;
        this.creations = creations;
        this.grain = grain;
        this.mediaJobs = mediaJobs;
        this.guard = guard;
    }

    public record PublishMetrics(long queueBacklog, long oldestDelaySeconds, Map<String, Long> statusCounts,
                                 long unknownCount, long manualRequiredCount, long blockedCount,
                                 long attemptsTotal, long attemptsFailed, double attemptFailureRate) {
    }

    public record CreationMetrics(long jobsTotal, long jobsFailed, long jobsPending, double failureRate) {
    }

    /** 素材处理队列：待处理、处理中、失败数量与最老待处理已等待秒数。 */
    public record MediaMetrics(long pending, long running, long failed, long oldestPendingSeconds) {
    }

    public record Monitoring(Instant generatedAt, String projectId, PublishMetrics publish,
                             CreationMetrics creation, MediaMetrics media, Map<String, Long> channelEvents,
                             Map<String, Long> accounts, Map<String, Long> grain,
                             Map<String, Long> recovery) {
    }

    public record NeedsAttention(String bucket, long count, List<PreviewRepository.ItemDetail> items) {
    }

    private static final List<PreviewRepository.RecordBucket> ATTENTION_BUCKETS = List.of(
            PreviewRepository.RecordBucket.UNKNOWN, PreviewRepository.RecordBucket.MANUAL,
            PreviewRepository.RecordBucket.EXCEPTION);

    /** 需人工介入的待确认、待人工处理与异常项。 */
    @Transactional(readOnly = true)
    public List<NeedsAttention> needsAttention(AuthenticatedOperator operator, String projectId, int limit) {
        var project = guard.requireViewable(operator, projectId);
        String tenantId = operator.tenantId();
        int size = Math.min(Math.max(limit, 1), 50);
        // 一次聚合拿到三类计数，避免按桶重复扫描
        Map<PreviewRepository.RecordBucket, Long> counts = items.countDetails(
                new PreviewRepository.RecordFilter(tenantId, project.id(), null, null, null, null, null));
        List<NeedsAttention> result = new ArrayList<>();
        for (PreviewRepository.RecordBucket bucket : ATTENTION_BUCKETS) {
            var filter = new PreviewRepository.RecordFilter(tenantId, project.id(), null, null, null, null, bucket);
            List<PreviewRepository.ItemDetail> recent = items.listDetails(filter, null, size);
            result.add(new NeedsAttention(bucket.name(), counts.getOrDefault(bucket, 0L), recent));
        }
        return result;
    }

    public record AccountAlert(String accountId, String displayName, String channel, String authStatus,
                               Instant authExpiresAt, String level) {
    }

    public record Notifications(Instant generatedAt, String projectId, List<NeedsAttention> publish,
                                List<AccountAlert> accounts) {
    }

    /** 通知汇总：发布侧需人工介入项加账号授权到期提醒。 */
    @Transactional(readOnly = true)
    public Notifications notifications(AuthenticatedOperator operator, String projectId, int authWarningDays) {
        var project = guard.requireViewable(operator, projectId);
        String tenantId = operator.tenantId();
        List<NeedsAttention> publish = needsAttention(operator, projectId, 20);
        List<AccountAlert> accounts = accountAlerts(tenantId, project.id(), authWarningDays);
        return new Notifications(Instant.now(), project.id(), publish, accounts);
    }

    /**
     * 账号授权提醒：已撤销或已失效的授权一律计入（这类账号最需要处理），
     * 仍在生效的授权只在到期日落入预警窗口时计入。
     */
    private List<AccountAlert> accountAlerts(String tenantId, String projectId, int warningDays) {
        var accounts = channels.listAccounts(tenantId, projectId, null, null, null, null);
        Instant now = Instant.now();
        Instant threshold = now.plus(Duration.ofDays(Math.max(warningDays, 0)));
        List<AccountAlert> alerts = new ArrayList<>();
        for (var account : accounts) {
            Instant expiresAt = account.authExpiresAt();
            String level = level(account.authStatus(), expiresAt, now, threshold);
            if (level == null) {
                continue;
            }
            alerts.add(new AccountAlert(account.id(), account.displayName(), account.channel(),
                    account.authStatus(), expiresAt, level));
        }
        return alerts;
    }

    private static String level(String authStatus, Instant expiresAt, Instant now, Instant threshold) {
        if ("REVOKED".equals(authStatus)) {
            return "revoked";
        }
        if (!"ACTIVE".equals(authStatus)) {
            return "expired";
        }
        if (expiresAt == null) {
            return null;
        }
        if (expiresAt.isBefore(now)) {
            return "expired";
        }
        return expiresAt.isAfter(threshold) ? null : "expiring";
    }

    @Transactional(readOnly = true)
    public Monitoring query(AuthenticatedOperator operator, String projectId) {
        var project = guard.requireViewable(operator, projectId);
        String tenantId = operator.tenantId();
        Instant now = Instant.now();

        PublishMetrics publish = publishMetrics(tenantId, now);
        CreationMetrics creation = creationMetrics(tenantId);
        MediaMetrics media = mediaMetrics(tenantId, now);
        Map<String, Long> channelEvents = events.counts(tenantId);
        Map<String, Long> accounts = accountMetrics(tenantId, project.id());
        Map<String, Long> grainMetrics = grainMetrics(tenantId);
        Map<String, Long> recovery = recoveryMetrics(tenantId);
        return new Monitoring(now, project.id(), publish, creation, media, channelEvents, accounts,
                grainMetrics, recovery);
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

    private MediaMetrics mediaMetrics(String tenantId, Instant now) {
        Map<String, Long> counts = mediaJobs.countsByStatus(tenantId);
        Instant oldest = mediaJobs.oldestPending(tenantId).orElse(null);
        long delay = oldest == null ? 0 : Math.max(0, now.getEpochSecond() - oldest.getEpochSecond());
        return new MediaMetrics(counts.getOrDefault("PENDING", 0L), counts.getOrDefault("RUNNING", 0L),
                counts.getOrDefault("FAILED", 0L), delay);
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
