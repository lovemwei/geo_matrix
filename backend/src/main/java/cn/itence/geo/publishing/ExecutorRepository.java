package cn.itence.geo.publishing;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * 执行终端的持久化：配对码、设备、账号授权范围与终端认领。
 * 认领沿用发布项自身的租约与尝试记录，服务端与终端共用同一套状态守卫。
 */
@Component
public class ExecutorRepository {

    private static final String DEVICE_COLUMNS = "id, tenant_id, project_id, name, platform, version, status, "
            + "credential_hash, last_error, created_by, created_at, revoked_at, last_heartbeat_at";

    private final JdbcTemplate jdbc;

    public ExecutorRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record PairCodeRow(String id, String tenantId, String projectId, String codeHash, String accountIdsJson,
                              String status, Instant expiresAt, Instant consumedAt, String deviceId,
                              String createdBy, Instant createdAt) {
    }

    public record DeviceRow(String id, String tenantId, String projectId, String name, String platform,
                            String version, String status, String credentialHash, String lastError,
                            String createdBy, Instant createdAt, Instant revokedAt, Instant lastHeartbeatAt) {
    }

    public record GrantRow(String accountId, String accountName, String accountIdentifier, String channel,
                           String status) {
    }

    /** 终端认领到的一条任务：带尝试标识，供 begin 与 report 回传。 */
    public record TerminalTask(String itemId, String attemptId, int attemptNo, int leaseEpoch, String tenantId,
                               String projectId, String planId, String planName, String channelAccountId,
                               String accountName, String accountIdentifier, String channel, String contentType,
                               Instant scheduledAt, String title, String description, Instant leaseExpiresAt) {
    }

    /** 回传上下文：尝试与发布项的当前租约、状态，用于校验回传是否属于本次租约。 */
    public record AttemptContext(String attemptId, int attemptNo, Integer attemptLeaseEpoch, String attemptResult,
                                 String itemStatus, String externalBusinessKey, String channel,
                                 PreviewRepository.ClaimedItem item) {
    }

    // ------------------------------------------------------------------ 配对码

    public void insertPairCode(PairCodeRow row) {
        jdbc.update("INSERT INTO executor_pair_code (id, tenant_id, project_id, code_hash, account_ids, status, "
                        + "expires_at, consumed_at, device_id, created_by, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.tenantId(), row.projectId(), row.codeHash(), row.accountIdsJson(), row.status(),
                Timestamp.from(row.expiresAt()),
                row.consumedAt() == null ? null : Timestamp.from(row.consumedAt()), row.deviceId(), row.createdBy(),
                Timestamp.from(row.createdAt()));
    }

    public Optional<PairCodeRow> findPairCodeByHash(String codeHash) {
        return jdbc.query("SELECT id, tenant_id, project_id, code_hash, account_ids, status, expires_at, consumed_at, "
                        + "device_id, created_by, created_at FROM executor_pair_code WHERE code_hash = ?",
                (rs, rowNum) -> new PairCodeRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(),
                        rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toInstant(),
                        rs.getString(9), rs.getString(10), rs.getTimestamp(11).toInstant()),
                codeHash).stream().findFirst();
    }

    /** 一次性消费：只有未使用且未过期的配对码可以换设备凭据。 */
    public int consumePairCode(String pairCodeId, String deviceId, Instant now) {
        return jdbc.update("UPDATE executor_pair_code SET status = 'CONSUMED', consumed_at = ?, device_id = ? "
                        + "WHERE id = ? AND status = 'PENDING' AND consumed_at IS NULL AND expires_at > ?",
                Timestamp.from(now), deviceId, pairCodeId, Timestamp.from(now));
    }

    // ------------------------------------------------------------------ 设备

    /** 写入设备：pair_code_id 回填签发它的配对码，配对码侧同时记录 device_id，两侧可互相追溯。 */
    public void insertDevice(DeviceRow row, String pairCodeId) {
        jdbc.update("INSERT INTO executor_device (id, tenant_id, project_id, name, platform, version, status, "
                        + "credential_hash, pair_code_id, last_heartbeat_at, last_error, created_by, created_at, "
                        + "revoked_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                row.id(), row.tenantId(), row.projectId(), row.name(), row.platform(), row.version(), row.status(),
                row.credentialHash(), pairCodeId, null, null, row.createdBy(), Timestamp.from(row.createdAt()), null);
    }

    public Optional<DeviceRow> findDevice(String deviceId) {
        return jdbc.query("SELECT " + DEVICE_COLUMNS + " FROM executor_device WHERE id = ?", deviceMapper(), deviceId)
                .stream().findFirst();
    }

    public Optional<DeviceRow> findDeviceByCredential(String credentialHash) {
        return jdbc.query("SELECT " + DEVICE_COLUMNS + " FROM executor_device WHERE credential_hash = ?",
                deviceMapper(), credentialHash).stream().findFirst();
    }

    public List<DeviceRow> listDevices(String tenantId, String projectId) {
        return jdbc.query("SELECT " + DEVICE_COLUMNS + " FROM executor_device WHERE tenant_id = ? AND project_id = ? "
                + "ORDER BY created_at DESC", deviceMapper(), tenantId, projectId);
    }

    private RowMapper<DeviceRow> deviceMapper() {
        return (rs, rowNum) -> new DeviceRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getString(10), rs.getTimestamp(11).toInstant(),
                rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant(),
                rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant());
    }

    /** 心跳：只更新心跳时间与版本，不动 last_error（否则管理端的"最近错误"列永远为空）。 */
    public void touchHeartbeat(String deviceId, String version, Instant now) {
        jdbc.update("UPDATE executor_device SET last_heartbeat_at = ?, version = COALESCE(?, version) "
                        + "WHERE id = ? AND status = 'ACTIVE'",
                Timestamp.from(now), version, deviceId);
    }

    /** 记录或清除设备侧异常（版本过低等），供管理端展示。 */
    public void updateDeviceError(String deviceId, String error) {
        jdbc.update("UPDATE executor_device SET last_error = ? WHERE id = ?", crop(error), deviceId);
    }

    /** 撤销设备：立即停止新认领与新发送许可，同时作废账号授权范围。 */
    public void revokeDevice(String deviceId, Instant now) {
        jdbc.update("UPDATE executor_device SET status = 'REVOKED', revoked_at = ?, last_error = '设备已撤销' "
                + "WHERE id = ? AND status = 'ACTIVE'", Timestamp.from(now), deviceId);
        jdbc.update("UPDATE executor_account_grant SET status = 'REVOKED', revoked_at = ? "
                + "WHERE device_id = ? AND status = 'ACTIVE'", Timestamp.from(now), deviceId);
    }

    // ------------------------------------------------------------------ 授权范围

    public void upsertGrant(String deviceId, String tenantId, String projectId, String accountId, Instant now) {
        jdbc.update("INSERT INTO executor_account_grant (id, tenant_id, project_id, device_id, channel_account_id, "
                        + "status, created_at) VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?) "
                        + "ON DUPLICATE KEY UPDATE status = 'ACTIVE', revoked_at = NULL",
                UUID.randomUUID().toString(), tenantId, projectId, deviceId, accountId, Timestamp.from(now));
    }

    public int revokeMissingGrants(String deviceId, List<String> keepAccountIds, Instant now) {
        if (keepAccountIds == null || keepAccountIds.isEmpty()) {
            return jdbc.update("UPDATE executor_account_grant SET status = 'REVOKED', revoked_at = ? "
                    + "WHERE device_id = ? AND status = 'ACTIVE'", Timestamp.from(now), deviceId);
        }
        String placeholders = String.join(",", Collections.nCopies(keepAccountIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(now));
        args.add(deviceId);
        args.addAll(keepAccountIds);
        return jdbc.update("UPDATE executor_account_grant SET status = 'REVOKED', revoked_at = ? "
                + "WHERE device_id = ? AND status = 'ACTIVE' AND channel_account_id NOT IN (" + placeholders + ")",
                args.toArray());
    }

    public List<GrantRow> listGrants(String deviceId) {
        return jdbc.query("SELECT a.id, a.display_name, a.account_identifier, a.channel, g.status "
                        + "FROM executor_account_grant g JOIN channel_account a ON a.id = g.channel_account_id "
                        + "WHERE g.device_id = ? ORDER BY a.display_name",
                (rs, rowNum) -> new GrantRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)), deviceId);
    }

    public List<String> activeGrantAccountIds(String deviceId) {
        return jdbc.queryForList("SELECT channel_account_id FROM executor_account_grant "
                + "WHERE device_id = ? AND status = 'ACTIVE'", String.class, deviceId);
    }

    /** 计划涉及的账号：启动终端前核对设备授权范围是否覆盖全部账号。 */
    public List<String> planAccountIds(String planId) {
        return jdbc.queryForList("SELECT DISTINCT channel_account_id FROM publish_item WHERE plan_id = ?",
                String.class, planId);
    }

    // ------------------------------------------------------------------ 认领

    /**
     * 终端认领：只返回设备已授权账号、计划处于进行中且已到点的发布项，行锁与 SKIP LOCKED 防并发重复认领。
     * 认领后写入租约代数、租约到期与待开始的尝试，返回尝试标识供 begin 与 report 使用。
     */
    public List<TerminalTask> claimTerminal(DeviceRow device, int limit, Instant now, Duration ttl) {
        List<TerminalTask> rows = jdbc.query("SELECT i.id, i.tenant_id, i.project_id, i.plan_id, p.name, "
                        + "i.channel_account_id, a.display_name, a.account_identifier, a.channel, i.content_type, "
                        + "i.scheduled_at, i.attempts, i.lease_epoch, r.title, r.description "
                        + "FROM publish_item i "
                        + "JOIN publish_plan p ON p.id = i.plan_id AND p.tenant_id = i.tenant_id "
                        + "AND p.project_id = i.project_id "
                        + "JOIN channel_account a ON a.id = i.channel_account_id AND a.tenant_id = i.tenant_id "
                        + "JOIN executor_account_grant g ON g.channel_account_id = i.channel_account_id "
                        + "AND g.device_id = ? AND g.status = 'ACTIVE' AND g.tenant_id = i.tenant_id "
                        + "JOIN content_revision r ON r.id = i.draft_revision_id AND r.draft_id = i.draft_id "
                        + "WHERE i.status = 'PENDING' AND p.mode = 'TERMINAL' "
                        + "AND p.status IN ('ACTIVE', 'SCHEDULED') "
                        + "AND i.scheduled_at <= ? "
                        + "ORDER BY i.scheduled_at, i.id LIMIT ? FOR UPDATE OF i SKIP LOCKED",
                (rs, rowNum) -> new TerminalTask(rs.getString(1), null, rs.getInt(12), rs.getInt(13),
                        rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                        rs.getTimestamp(11).toInstant(), rs.getString(14), rs.getString(15), null),
                device.id(), Timestamp.from(now), limit);
        List<TerminalTask> claimed = new ArrayList<>();
        for (TerminalTask row : rows) {
            int attemptNo = row.attemptNo() + 1;
            int epoch = row.leaseEpoch() + 1;
            Instant expiresAt = now.plus(ttl);
            int updated = jdbc.update("UPDATE publish_item SET status = 'LEASED', lease_owner = ?, lease_epoch = ?, "
                            + "lease_expires_at = ?, attempts = ?, dispatched_at = NULL, external_business_key = NULL, "
                            + "executor_device_id = ?, updated_at = ? "
                            + "WHERE id = ? AND status = 'PENDING' AND lease_epoch = ?",
                    device.id(), epoch, Timestamp.from(expiresAt), attemptNo, device.id(), Timestamp.from(now),
                    row.itemId(), row.leaseEpoch());
            if (updated != 1) {
                continue;
            }
            String attemptId = UUID.randomUUID().toString();
            jdbc.update("INSERT INTO publish_attempt (id, item_id, tenant_id, project_id, attempt_no, result, "
                            + "external_id, receipt_url, receipt_note, error, event_id, channel, lease_epoch, "
                            + "started_at, finished_at) VALUES (?, ?, ?, ?, ?, 'LEASED', NULL, NULL, NULL, NULL, "
                            + "NULL, ?, ?, ?, NULL)",
                    attemptId, row.itemId(), row.tenantId(), row.projectId(), attemptNo, row.channel(), epoch,
                    Timestamp.from(now));
            claimed.add(new TerminalTask(row.itemId(), attemptId, attemptNo, epoch, row.tenantId(), row.projectId(),
                    row.planId(), row.planName(), row.channelAccountId(), row.accountName(), row.accountIdentifier(),
                    row.channel(), row.contentType(), row.scheduledAt(), row.title(), row.description(), expiresAt));
        }
        return claimed;
    }

    /** 读取回传上下文：尝试必须属于该设备认领的发布项。 */
    public Optional<AttemptContext> findAttempt(String attemptId, String deviceId) {
        return jdbc.query("SELECT pa.id, pa.attempt_no, pa.lease_epoch, pa.result, i.status, i.external_business_key, "
                        + "a.channel, i.id, i.tenant_id, i.project_id, i.plan_id, i.draft_id, i.draft_revision_id, "
                        + "i.draft_version, i.channel_account_id, i.content_type, i.scheduled_at, i.attempts, "
                        + "i.lease_epoch FROM publish_attempt pa JOIN publish_item i ON i.id = pa.item_id "
                        + "JOIN channel_account a ON a.id = i.channel_account_id AND a.tenant_id = i.tenant_id "
                        + "WHERE pa.id = ? AND i.executor_device_id = ?",
                (rs, rowNum) -> new AttemptContext(rs.getString(1), rs.getInt(2), rs.getObject(3, Integer.class),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        new PreviewRepository.ClaimedItem(rs.getString(8), rs.getString(9), rs.getString(10),
                                rs.getString(11), rs.getString(12), rs.getString(13), rs.getInt(14),
                                rs.getString(15), rs.getString(16), rs.getTimestamp(17).toInstant(),
                                rs.getInt(18), rs.getInt(19))),
                attemptId, deviceId).stream().findFirst();
    }

    private static String crop(String error) {
        if (error == null) {
            return null;
        }
        return error.length() > 500 ? error.substring(0, 500) : error;
    }
}
