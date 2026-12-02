package cn.itence.geo.creation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 算粒钱包与流水存取。流水追加写，业务键 + 动作唯一。 */
@Component
public class GrainRepository {

    private final JdbcTemplate jdbc;

    public GrainRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Wallet(long available, long frozen) {
    }

    public record LedgerEntry(String id, String businessKey, String action, long amount,
                              long availableAfter, long frozenAfter, String refType, String refId,
                              String detail, Instant createdAt) {
    }

    public void ensureWallet(String tenantId) {
        jdbc.update("INSERT IGNORE INTO grain_wallet (tenant_id, available, frozen, updated_at) VALUES (?, 0, 0, ?)",
                tenantId, Timestamp.from(Instant.now()));
    }

    public Wallet lockWallet(String tenantId) {
        List<Wallet> rows = jdbc.query("SELECT available, frozen FROM grain_wallet WHERE tenant_id = ? FOR UPDATE",
                (rs, rowNum) -> new Wallet(rs.getLong(1), rs.getLong(2)), tenantId);
        return rows.stream().findFirst().orElse(new Wallet(0, 0));
    }

    public Wallet wallet(String tenantId) {
        List<Wallet> rows = jdbc.query("SELECT available, frozen FROM grain_wallet WHERE tenant_id = ?",
                (rs, rowNum) -> new Wallet(rs.getLong(1), rs.getLong(2)), tenantId);
        return rows.stream().findFirst().orElse(new Wallet(0, 0));
    }

    public void updateWallet(String tenantId, long available, long frozen) {
        jdbc.update("UPDATE grain_wallet SET available = ?, frozen = ?, updated_at = ? WHERE tenant_id = ?",
                available, frozen, Timestamp.from(Instant.now()), tenantId);
    }

    public void insertLedger(String id, String tenantId, String businessKey, String action, long amount,
                             long availableAfter, long frozenAfter, String refType, String refId, String detail) {
        jdbc.update("INSERT INTO grain_ledger (id, tenant_id, business_key, action, amount, available_after, "
                        + "frozen_after, ref_type, ref_id, detail, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, tenantId, businessKey, action, amount, availableAfter, frozenAfter, refType, refId, detail,
                Timestamp.from(Instant.now()));
    }

    public List<LedgerEntry> listLedger(String tenantId, int limit) {
        return jdbc.query("SELECT id, business_key, action, amount, available_after, frozen_after, ref_type, "
                        + "ref_id, CAST(detail AS CHAR), created_at FROM grain_ledger WHERE tenant_id = ? "
                        + "ORDER BY created_at DESC LIMIT ?",
                (rs, rowNum) -> new LedgerEntry(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getString(7), rs.getString(8),
                        rs.getString(9), rs.getTimestamp(10).toInstant()),
                tenantId, limit);
    }

    /** 按时间升序读取全量流水，供恢复演练复核余额。 */
    public List<LedgerEntry> listLedgerAscending(String tenantId) {
        return jdbc.query("SELECT id, business_key, action, amount, available_after, frozen_after, ref_type, "
                        + "ref_id, CAST(detail AS CHAR), created_at FROM grain_ledger WHERE tenant_id = ? "
                        + "ORDER BY seq",
                (rs, rowNum) -> new LedgerEntry(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getLong(4), rs.getLong(5), rs.getLong(6), rs.getString(7), rs.getString(8),
                        rs.getString(9), rs.getTimestamp(10).toInstant()),
                tenantId);
    }
}
