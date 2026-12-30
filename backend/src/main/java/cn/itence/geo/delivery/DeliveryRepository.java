package cn.itence.geo.delivery;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * 私信、同步游标、自动回复规则与日志的存取。
 * 消息以（账号，平台消息号）唯一，重复同步直接跳过；自动回复日志以消息号唯一，保证一条消息只处理一次。
 */
@Component
public class DeliveryRepository {

    private final JdbcTemplate jdbc;

    public DeliveryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record SyncState(String accountId, String cursor, Instant lastSyncedAt, String lastError) {
    }

    public record ReplyLog(String id, String accountId, String ruleId, String messageId, String replyText,
                           String status, String error, Instant createdAt) {
    }

    public void insertMessage(ChannelMessage message) {
        jdbc.update("INSERT INTO channel_message (id, tenant_id, project_id, account_id, channel, conversation_id, "
                        + "external_message_id, direction, sender_name, content, sent_at, read_at, replied_at, "
                        + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                message.id(), message.tenantId(), message.projectId(), message.accountId(), message.channel(),
                message.conversationId(), message.externalMessageId(), message.direction(), message.senderName(),
                message.content(), Timestamp.from(message.sentAt()),
                message.readAt() == null ? null : Timestamp.from(message.readAt()),
                message.repliedAt() == null ? null : Timestamp.from(message.repliedAt()),
                Timestamp.from(message.createdAt()));
    }

    public Optional<ChannelMessage> findMessage(String id) {
        return jdbc.query(sql() + " WHERE id = ?", mapper(), id).stream().findFirst();
    }

    public List<ChannelMessage> listMessages(String tenantId, String projectId, String accountId,
                                              boolean unreadOnly, int limit) {
        StringBuilder sql = new StringBuilder(sql()).append(" WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (accountId != null) {
            sql.append(" AND account_id = ?");
            args.add(accountId);
        }
        if (unreadOnly) {
            sql.append(" AND read_at IS NULL");
        }
        sql.append(" ORDER BY sent_at DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), mapper(), args.toArray());
    }

    public long countUnread(String accountId) {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM channel_message WHERE account_id = ? "
                + "AND direction = 'IN' AND read_at IS NULL", Long.class, accountId);
        return value == null ? 0 : value;
    }

    public void markRead(String id) {
        jdbc.update("UPDATE channel_message SET read_at = ? WHERE id = ? AND read_at IS NULL",
                Timestamp.from(Instant.now()), id);
    }

    public void markReplied(String id, Instant repliedAt) {
        jdbc.update("UPDATE channel_message SET replied_at = ?, read_at = COALESCE(read_at, ?) WHERE id = ?",
                Timestamp.from(repliedAt), Timestamp.from(repliedAt), id);
    }

    /** 自动回复候选：收到的、还没有处理日志的消息；tenantId 非空时只扫描该租户。 */
    public List<ChannelMessage> pendingAutoReply(int limit, String tenantId) {
        StringBuilder sql = new StringBuilder(sql())
                .append(" LEFT JOIN auto_reply_log l ON l.message_id = m.id ")
                .append("WHERE m.direction = 'IN' AND m.replied_at IS NULL AND l.id IS NULL ");
        List<Object> args = new ArrayList<>();
        if (tenantId != null && !tenantId.isBlank()) {
            sql.append("AND m.tenant_id = ? ");
            args.add(tenantId.trim());
        }
        sql.append("ORDER BY m.sent_at LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), mapper(), args.toArray());
    }

    public Optional<SyncState> findSync(String accountId) {
        return jdbc.query("SELECT account_id, sync_cursor, last_synced_at, last_error FROM channel_message_sync "
                + "WHERE account_id = ?", (rs, rowNum) -> new SyncState(rs.getString(1), rs.getString(2),
                rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant(), rs.getString(4)),
                accountId).stream().findFirst();
    }

    public void upsertSync(String accountId, String tenantId, String projectId, String cursor, String error) {
        Instant now = Instant.now();
        Integer updated = jdbc.update("UPDATE channel_message_sync SET sync_cursor = ?, last_synced_at = ?, "
                        + "last_error = ?, updated_at = ? WHERE account_id = ?",
                cursor, Timestamp.from(now), error, Timestamp.from(now), accountId);
        if (updated != null && updated > 0) {
            return;
        }
        jdbc.update("INSERT INTO channel_message_sync (account_id, tenant_id, project_id, sync_cursor, "
                        + "last_synced_at, last_error, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                accountId, tenantId, projectId, cursor, Timestamp.from(now), error, Timestamp.from(now));
    }

    public void insertRule(AutoReplyRule rule) {
        jdbc.update("INSERT INTO auto_reply_rule (id, tenant_id, project_id, account_id, match_type, keywords, "
                        + "reply_text, enabled, priority, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                rule.id(), rule.tenantId(), rule.projectId(), rule.accountId(), rule.matchType(), rule.keywords(),
                rule.replyText(), rule.enabled(), rule.priority(), rule.createdBy(),
                Timestamp.from(rule.createdAt()), Timestamp.from(rule.createdAt()));
    }

    public void updateRule(AutoReplyRule rule) {
        jdbc.update("UPDATE auto_reply_rule SET account_id = ?, match_type = ?, keywords = ?, reply_text = ?, "
                        + "enabled = ?, priority = ?, updated_at = ? WHERE id = ?",
                rule.accountId(), rule.matchType(), rule.keywords(), rule.replyText(), rule.enabled(),
                rule.priority(), Timestamp.from(Instant.now()), rule.id());
    }

    public void deleteRule(String id) {
        jdbc.update("DELETE FROM auto_reply_rule WHERE id = ?", id);
    }

    public Optional<AutoReplyRule> findRule(String id) {
        return jdbc.query(ruleSql() + " WHERE id = ?", ruleMapper(), id).stream().findFirst();
    }

    public List<AutoReplyRule> listRules(String tenantId, String projectId) {
        return jdbc.query(ruleSql() + " WHERE tenant_id = ? AND project_id = ? ORDER BY priority, created_at",
                ruleMapper(), tenantId, projectId);
    }

    /** 匹配候选：账号专属规则优先，其次项目级规则；同层按优先级与创建时间。 */
    public List<AutoReplyRule> matchCandidates(String tenantId, String projectId, String accountId) {
        return jdbc.query(ruleSql() + " WHERE tenant_id = ? AND project_id = ? AND enabled = 1 "
                        + "AND (account_id IS NULL OR account_id = ?) ORDER BY priority, created_at",
                ruleMapper(), tenantId, projectId, accountId);
    }

    /** 抢占处理权：插入 PROCESSING 日志，唯一键冲突说明已被其他 Worker 处理。 */
    public boolean claimLog(String tenantId, String projectId, String accountId, String messageId) {
        try {
            jdbc.update("INSERT INTO auto_reply_log (id, tenant_id, project_id, account_id, rule_id, message_id, "
                            + "reply_text, status, error, created_at) VALUES (?, ?, ?, ?, NULL, ?, NULL, "
                            + "'PROCESSING', NULL, ?)",
                    java.util.UUID.randomUUID().toString(), tenantId, projectId, accountId, messageId,
                    Timestamp.from(Instant.now()));
            return true;
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            return false;
        }
    }

    /** 处理完成：把抢占的日志更新为最终状态，避免重复插入。 */
    public void finishLog(String messageId, String status, String ruleId, String replyText, String error) {
        jdbc.update("UPDATE auto_reply_log SET status = ?, rule_id = ?, reply_text = ?, error = ? "
                        + "WHERE message_id = ?",
                status, ruleId, replyText, error == null ? null
                        : (error.length() > 255 ? error.substring(0, 255) : error), messageId);
    }

    public List<ReplyLog> listLogs(String tenantId, String projectId, int limit) {
        return jdbc.query("SELECT id, account_id, rule_id, message_id, reply_text, status, error, created_at "
                        + "FROM auto_reply_log WHERE tenant_id = ? AND project_id = ? "
                        + "ORDER BY created_at DESC LIMIT ?",
                (rs, rowNum) -> new ReplyLog(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant()),
                tenantId, projectId, limit);
    }

    private String sql() {
        return "SELECT m.id, m.tenant_id, m.project_id, m.account_id, m.channel, m.conversation_id, "
                + "m.external_message_id, m.direction, m.sender_name, m.content, m.sent_at, m.read_at, "
                + "m.replied_at, m.created_at FROM channel_message m";
    }

    private RowMapper<ChannelMessage> mapper() {
        return (rs, rowNum) -> new ChannelMessage(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getString(10), rs.getTimestamp(11).toInstant(),
                rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant(),
                rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant(),
                rs.getTimestamp(14).toInstant());
    }

    private String ruleSql() {
        return "SELECT id, tenant_id, project_id, account_id, match_type, keywords, reply_text, enabled, priority, "
                + "created_by, created_at, updated_at FROM auto_reply_rule";
    }

    private RowMapper<AutoReplyRule> ruleMapper() {
        return (rs, rowNum) -> new AutoReplyRule(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getBoolean(8),
                rs.getInt(9), rs.getString(10), rs.getTimestamp(11).toInstant(),
                rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant());
    }
}
