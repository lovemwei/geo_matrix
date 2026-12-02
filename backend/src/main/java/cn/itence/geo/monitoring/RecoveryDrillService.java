package cn.itence.geo.monitoring;

import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.channel.ChannelEventRepository;
import cn.itence.geo.creation.GrainRepository;
import cn.itence.geo.creation.GrainRepository.LedgerEntry;
import cn.itence.geo.publishing.ChannelEventReplayService;
import cn.itence.geo.publishing.PublishExecutionService;
import cn.itence.geo.publishing.PreviewRepository;

/**
 * 恢复演练（设计文档 §11 运行保障）：执行租约释放、超时转待确认、等待重试重排队，
 * 重放未归并的渠道事件，修复尝试计数，并核验算粒总账与已确认作品数。
 */
@Component
public class RecoveryDrillService {

    private final PreviewRepository items;
    private final ChannelEventRepository events;
    private final ChannelEventReplayService replay;
    private final PublishExecutionService execution;
    private final GrainRepository grain;

    public RecoveryDrillService(PreviewRepository items, ChannelEventRepository events,
                                ChannelEventReplayService replay, PublishExecutionService execution,
                                GrainRepository grain) {
        this.items = items;
        this.events = events;
        this.replay = replay;
        this.execution = execution;
        this.grain = grain;
    }

    public record RecoveryReport(int expiredLeases, int timeoutToUnknown, int retryRequeued,
                                 int eventsReplayed, int eventsRemaining, int attemptsRepaired,
                                 Instant completedAt) {
    }

    public record Verification(boolean grainConsistent, long ledgerEntries, long walletAvailable,
                               long walletFrozen, long recomputedAvailable, long recomputedFrozen,
                               long confirmedWorks, long attemptMismatches, Instant verifiedAt) {
    }

    /** 执行一轮完整恢复，返回各项处理数量。 */
    public RecoveryReport run(String tenantId) {
        var counts = execution.recoverExpiredDetailed(tenantId);
        int eventsReplayed = replay.replay(tenantId, 100);
        int attemptsRepaired = items.repairAttemptCounts(tenantId);
        int remaining = events.counts(tenantId).getOrDefault("pending", 0L).intValue();
        return new RecoveryReport(counts.expiredLeases(), counts.timeoutToUnknown(), counts.retryRequeued(),
                eventsReplayed, remaining, attemptsRepaired, Instant.now());
    }

    /** 核验算粒总账与已确认作品数，不修改数据。 */
    @Transactional(readOnly = true)
    public Verification verify(String tenantId) {
        List<LedgerEntry> ledger = grain.listLedgerAscending(tenantId);
        long available = 0;
        long frozen = 0;
        boolean consistent = true;
        for (LedgerEntry entry : ledger) {
            switch (entry.action()) {
                case "GRANT" -> available += entry.amount();
                case "RESERVE" -> {
                    available -= entry.amount();
                    frozen += entry.amount();
                }
                case "SETTLE" -> frozen -= entry.amount();
                case "RELEASE" -> frozen -= entry.amount();
                default -> consistent = false;
            }
            if (entry.availableAfter() != available || entry.frozenAfter() != frozen) {
                consistent = false;
            }
        }
        GrainRepository.Wallet wallet = grain.wallet(tenantId);
        long confirmed = items.jdbcLong("SELECT COUNT(*) FROM publish_item WHERE tenant_id = ? "
                + "AND status = 'SUCCEEDED'", tenantId);
        long mismatches = items.attemptMismatchCount(tenantId);
        return new Verification(consistent && wallet.available() == available && wallet.frozen() == frozen,
                ledger.size(), wallet.available(), wallet.frozen(), available, frozen,
                confirmed, mismatches, Instant.now());
    }
}
