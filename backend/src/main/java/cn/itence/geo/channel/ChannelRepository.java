package cn.itence.geo.channel;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 渠道账号、分组与额度桶存取。 */
@Component
public class ChannelRepository {

    private static final String RESERVED_ITEMS = " FROM publish_item WHERE tenant_id = ? AND project_id = ? "
            + "AND scheduled_at >= ? AND scheduled_at < ? "
            + "AND status NOT IN ('SKIPPED', 'CANCELED', 'FAILED')";

    private final JdbcTemplate jdbc;

    public ChannelRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertAccount(ChannelAccount account) {
        jdbc.update("INSERT INTO channel_account (id, tenant_id, project_id, channel, account_identifier, "
                        + "display_name, home_url, source, auth_status, publish_enabled, daily_limit, last_sync_at, "
                        + "status, auth_token_ref, auth_expires_at, auth_provider, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?, ?, ?, ?, ?)",
                account.id(), account.tenantId(), account.projectId(), account.channel(),
                account.accountIdentifier(), account.displayName(), account.homeUrl(), account.source(),
                account.authStatus(), account.publishEnabled() ? 1 : 0, account.dailyLimit(), account.status(),
                account.authTokenRef(),
                account.authExpiresAt() == null ? null : Timestamp.from(account.authExpiresAt()),
                account.authProvider(), account.createdBy(), Timestamp.from(account.createdAt()),
                account.updatedAt() == null ? null : Timestamp.from(account.updatedAt()));
    }

    public Optional<ChannelAccount> findAccount(String accountId) {
        List<ChannelAccount> rows = jdbc.query(accountSql() + " WHERE id = ?", accountMapper(), accountId);
        return rows.stream().findFirst();
    }

    public List<ChannelAccount> listAccounts(String tenantId, String projectId, String channel,
                                             String authStatus, String status, String groupId) {
        StringBuilder sql = new StringBuilder(accountSql()).append(" WHERE a.tenant_id = ? AND a.project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (channel != null) {
            sql.append(" AND a.channel = ?");
            args.add(channel);
        }
        if (authStatus != null) {
            sql.append(" AND a.auth_status = ?");
            args.add(authStatus);
        }
        if (status != null) {
            sql.append(" AND a.status = ?");
            args.add(status);
        }
        if (groupId != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM account_group_member m WHERE m.group_id = ? AND m.account_id = a.id)");
            args.add(groupId);
        }
        sql.append(" ORDER BY a.created_at DESC");
        return jdbc.query(sql.toString(), accountMapper(), args.toArray());
    }

    public Optional<ChannelAccount> lockAccount(String tenantId, String projectId, String accountId) {
        return jdbc.query(accountSql() + " WHERE a.id = ? AND a.tenant_id = ? AND a.project_id = ? FOR UPDATE",
                accountMapper(), accountId, tenantId, projectId).stream().findFirst();
    }

    public void updateAccount(String accountId, String displayName, String homeUrl, Boolean publishEnabled,
                              Integer dailyLimit, String authStatus, String status) {
        jdbc.update("UPDATE channel_account SET display_name = COALESCE(?, display_name), "
                        + "home_url = COALESCE(?, home_url), "
                        + "publish_enabled = COALESCE(?, publish_enabled), "
                        + "daily_limit = COALESCE(?, daily_limit), "
                        + "auth_status = COALESCE(?, auth_status), "
                        + "status = COALESCE(?, status), updated_at = ? WHERE id = ?",
                displayName, homeUrl, publishEnabled == null ? null : (publishEnabled ? 1 : 0), dailyLimit,
                authStatus, status, Timestamp.from(Instant.now()), accountId);
    }

    /** 保存授权结果：令牌引用、到期时间与授权实现。 */
    public void updateAuthorization(String accountId, String tokenRef, Instant expiresAt, String provider) {
        jdbc.update("UPDATE channel_account SET auth_token_ref = ?, auth_expires_at = ?, auth_provider = ?, "
                        + "source = 'OAUTH', auth_status = 'ACTIVE', updated_at = ? WHERE id = ?",
                tokenRef, expiresAt == null ? null : Timestamp.from(expiresAt), provider,
                Timestamp.from(Instant.now()), accountId);
    }

    /** 撤销授权时清除令牌与到期时间。 */
    public void clearAuthorization(String accountId) {
        jdbc.update("UPDATE channel_account SET auth_token_ref = NULL, auth_expires_at = NULL, "
                + "auth_provider = NULL, updated_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), accountId);
    }

    public String tenantTimezone(String tenantId) {
        List<String> rows = jdbc.query("SELECT timezone FROM tenant WHERE id = ?",
                (rs, rowNum) -> rs.getString(1), tenantId);
        return rows.stream().findFirst().orElse("Asia/Shanghai");
    }

    /** 按发布项定位租户，供渠道回调接收使用。 */
    public Optional<String> tenantIdOfItem(String itemId, String channel) {
        return jdbc.query("SELECT i.tenant_id FROM publish_item i JOIN channel_account a ON a.id = i.channel_account_id "
                        + "AND a.tenant_id = i.tenant_id AND a.project_id = i.project_id WHERE i.id = ? AND a.channel = ?",
                (rs, rowNum) -> rs.getString(1), itemId, channel).stream().findFirst();
    }

    public void insertBucket(String id, String tenantId, String projectId, String accountId, int dailyLimit,
                             String timezone, LocalDate date) {
        jdbc.update("INSERT INTO quota_bucket (id, tenant_id, project_id, account_id, daily_limit, used_today, "
                        + "quota_date, timezone, updated_at) VALUES (?, ?, ?, ?, ?, 0, ?, ?, ?)",
                id, tenantId, projectId, accountId, dailyLimit, Date.valueOf(date), timezone,
                Timestamp.from(Instant.now()));
    }

    public void updateBucketLimit(String accountId, int dailyLimit) {
        jdbc.update("UPDATE quota_bucket SET daily_limit = ?, updated_at = ? WHERE account_id = ?",
                dailyLimit, Timestamp.from(Instant.now()), accountId);
    }

    public record ReservedSlot(String accountId, Instant scheduledAt) {
    }

    public List<ReservedSlot> reservedSlots(String tenantId, String projectId, Instant from, Instant until) {
        return jdbc.query("SELECT channel_account_id, scheduled_at" + RESERVED_ITEMS,
                (rs, rowNum) -> new ReservedSlot(rs.getString(1), rs.getTimestamp(2).toInstant()),
                tenantId, projectId, Timestamp.from(from), Timestamp.from(until));
    }

    public int reservedCount(ChannelAccount account, Instant from, Instant until) {
        return jdbc.queryForObject("SELECT COUNT(*)" + RESERVED_ITEMS + " AND channel_account_id = ?",
                Integer.class, account.tenantId(), account.projectId(), Timestamp.from(from), Timestamp.from(until),
                account.id());
    }

    public void insertGroup(AccountGroup group) {
        jdbc.update("INSERT INTO account_group (id, tenant_id, project_id, name, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                group.id(), group.tenantId(), group.projectId(), group.name(), group.version(),
                Timestamp.from(group.createdAt()),
                group.updatedAt() == null ? null : Timestamp.from(group.updatedAt()));
    }

    public Optional<AccountGroup> findGroup(String groupId) {
        List<AccountGroup> rows = jdbc.query("SELECT id, tenant_id, project_id, name, version, created_at, updated_at "
                        + "FROM account_group WHERE id = ?",
                (rs, rowNum) -> new AccountGroup(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getTimestamp(6).toInstant(),
                        rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant(), listMembers(rs.getString(1))),
                groupId);
        return rows.stream().findFirst();
    }

    public List<AccountGroup> listGroups(String tenantId, String projectId) {
        return jdbc.query("SELECT id, tenant_id, project_id, name, version, created_at, updated_at "
                        + "FROM account_group WHERE tenant_id = ? AND project_id = ? ORDER BY created_at",
                (rs, rowNum) -> new AccountGroup(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getInt(5), rs.getTimestamp(6).toInstant(),
                        rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant(), listMembers(rs.getString(1))),
                tenantId, projectId);
    }

    public List<String> listMembers(String groupId) {
        return jdbc.query("SELECT account_id FROM account_group_member WHERE group_id = ? ORDER BY added_at",
                (rs, rowNum) -> rs.getString(1), groupId);
    }

    public void clearMembers(String groupId) {
        jdbc.update("DELETE FROM account_group_member WHERE group_id = ?", groupId);
    }

    public void addMember(String groupId, String accountId) {
        jdbc.update("INSERT INTO account_group_member (group_id, account_id, added_at) VALUES (?, ?, ?)",
                groupId, accountId, Timestamp.from(Instant.now()));
    }

    public void bumpVersion(String groupId, int version) {
        jdbc.update("UPDATE account_group SET version = ?, updated_at = ? WHERE id = ?",
                version, Timestamp.from(Instant.now()), groupId);
    }

    private String accountSql() {
        return "SELECT a.id, a.tenant_id, a.project_id, a.channel, a.account_identifier, a.display_name, "
                + "a.home_url, a.source, a.auth_status, a.publish_enabled, a.daily_limit, a.last_sync_at, a.status, "
                + "a.auth_token_ref, a.auth_expires_at, a.auth_provider, a.created_by, a.created_at, a.updated_at "
                + "FROM channel_account a";
    }

    private RowMapper<ChannelAccount> accountMapper() {
        return (rs, rowNum) -> new ChannelAccount(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getBoolean(10), rs.getInt(11),
                rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant(),
                rs.getString(13), rs.getString(14),
                rs.getTimestamp(15) == null ? null : rs.getTimestamp(15).toInstant(), rs.getString(16),
                rs.getString(17), rs.getTimestamp(18).toInstant(),
                rs.getTimestamp(19) == null ? null : rs.getTimestamp(19).toInstant());
    }
}
