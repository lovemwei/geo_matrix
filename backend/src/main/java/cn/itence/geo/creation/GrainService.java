package cn.itence.geo.creation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 算粒：估算、预占、结算与退回。
 * 预占动可用与冻结、结算只动冻结、退回把冻结转回可用；全部操作按业务键幂等。
 */
@Component
public class GrainService {

    private final GrainRepository repository;
    private final GrainProperties prices;
    private final AuditRecorder audit;

    public GrainService(GrainRepository repository, GrainProperties prices, AuditRecorder audit) {
        this.repository = repository;
        this.prices = prices;
        this.audit = audit;
    }

    public record Quote(Map<String, Long> unitPrices, Map<String, Long> subtotals, long total) {
    }

    public record WalletView(long available, long frozen) {
    }

    /** 估算：按类型单价 × 数量，返回分项与合计。 */
    public Quote quote(int titles, int topics, int descriptions, int images) {
        Map<String, Long> units = new LinkedHashMap<>();
        Map<String, Long> subtotals = new LinkedHashMap<>();
        long total = 0;
        long title = prices.priceOf("TITLE") * titles;
        long topic = prices.priceOf("TOPIC") * topics;
        long description = prices.priceOf("DESCRIPTION") * descriptions;
        long image = prices.priceOf("IMAGE") * images;
        if (titles > 0) {
            units.put("TITLE", prices.priceOf("TITLE"));
            subtotals.put("TITLE", title);
            total += title;
        }
        if (topics > 0) {
            units.put("TOPIC", prices.priceOf("TOPIC"));
            subtotals.put("TOPIC", topic);
            total += topic;
        }
        if (descriptions > 0) {
            units.put("DESCRIPTION", prices.priceOf("DESCRIPTION"));
            subtotals.put("DESCRIPTION", description);
            total += description;
        }
        if (images > 0) {
            units.put("IMAGE", prices.priceOf("IMAGE"));
            subtotals.put("IMAGE", image);
            total += image;
        }
        return new Quote(units, subtotals, total);
    }

    @Transactional
    public void reserve(String tenantId, String businessKey, long amount, String requestId) {
        reserve(tenantId, businessKey, amount, "creation_request", requestId);
    }

    @Transactional
    public void reserve(String tenantId, String businessKey, long amount, String refType, String requestId) {
        if (amount <= 0) {
            return;
        }
        repository.ensureWallet(tenantId);
        GrainRepository.Wallet wallet = repository.lockWallet(tenantId);
        if (wallet.available() < amount) {
            throw new BusinessException(ErrorCode.GRANULE_INSUFFICIENT,
                    "可用算粒 " + wallet.available() + "，本次需要 " + amount,
                    "联系管理员充值或减少生成量");
        }
        long available = wallet.available() - amount;
        long frozen = wallet.frozen() + amount;
        repository.updateWallet(tenantId, available, frozen);
        writeLedger(tenantId, businessKey, "RESERVE", amount, available, frozen, refType, requestId);
    }

    @Transactional
    public void settle(String tenantId, String businessKey, long amount, String jobId) {
        settle(tenantId, businessKey, amount, "creation_job", jobId);
    }

    @Transactional
    public void settle(String tenantId, String businessKey, long amount, String refType, String jobId) {
        if (amount <= 0) {
            return;
        }
        GrainRepository.Wallet wallet = repository.lockWallet(tenantId);
        long frozen = Math.max(0, wallet.frozen() - amount);
        repository.updateWallet(tenantId, wallet.available(), frozen);
        writeLedger(tenantId, businessKey, "SETTLE", amount, wallet.available(), frozen, refType, jobId);
    }

    @Transactional
    public void release(String tenantId, String businessKey, long amount, String jobId) {
        release(tenantId, businessKey, amount, "creation_job", jobId);
    }

    @Transactional
    public void release(String tenantId, String businessKey, long amount, String refType, String jobId) {
        if (amount <= 0) {
            return;
        }
        GrainRepository.Wallet wallet = repository.lockWallet(tenantId);
        long frozen = Math.max(0, wallet.frozen() - amount);
        long available = wallet.available() + amount;
        repository.updateWallet(tenantId, available, frozen);
        writeLedger(tenantId, businessKey, "RELEASE", amount, available, frozen, refType, jobId);
    }

    @Transactional
    public WalletView grant(AuthenticatedOperator operator, long amount) {
        if (amount <= 0 || amount > 1_000_000) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "充值数量需在 1 到 1000000 之间");
        }
        repository.ensureWallet(operator.tenantId());
        GrainRepository.Wallet wallet = repository.lockWallet(operator.tenantId());
        long available = wallet.available() + amount;
        repository.updateWallet(operator.tenantId(), available, wallet.frozen());
        writeLedger(operator.tenantId(), "grant:" + UUID.randomUUID(), "GRANT", amount,
                available, wallet.frozen(), "operator", operator.memberId());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "grain.granted",
                "tenant", operator.tenantId(), null, Map.of("amount", amount, "availableAfter", available)));
        return new WalletView(available, wallet.frozen());
    }

    public WalletView wallet(String tenantId) {
        GrainRepository.Wallet wallet = repository.wallet(tenantId);
        return new WalletView(wallet.available(), wallet.frozen());
    }

    public List<GrainRepository.LedgerEntry> ledger(String tenantId, int limit) {
        return repository.listLedger(tenantId, Math.min(Math.max(limit, 1), 200));
    }

    private void writeLedger(String tenantId, String businessKey, String action, long amount,
                             long availableAfter, long frozenAfter, String refType, String refId) {
        try {
            repository.insertLedger(UUID.randomUUID().toString(), tenantId, businessKey, action, amount,
                    availableAfter, frozenAfter, refType, refId, null);
        } catch (DuplicateKeyException duplicate) {
            // 同一业务键同一动作只记一次：重复回调或重试不重复计费
        }
    }
}
