package cn.itence.geo.channel;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 渠道事件：按稳定事件标识去重，支持重复与乱序回调的重放。 */
@Component
public class ChannelEventRepository {

    private final JdbcTemplate jdbc;

    public ChannelEventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record EventRow(String id, String eventId, String tenantId, String itemId, String channel,
                           String payload, Instant receivedAt, boolean processed) {
    }

    public void insertEvent(String id, String eventId, String tenantId, String itemId, String channel,
                            String payload, Instant receivedAt) {
        jdbc.update("INSERT INTO channel_event (id, event_id, tenant_id, item_id, channel, payload, received_at, "
                        + "processed) VALUES (?, ?, ?, ?, ?, ?, ?, 0)",
                id, eventId, tenantId, itemId, channel, payload, Timestamp.from(receivedAt));
    }

    public List<EventRow> listUnprocessed(String tenantId, int limit) {
        return jdbc.query("SELECT id, event_id, tenant_id, item_id, channel, payload, received_at, processed "
                        + "FROM channel_event WHERE processed = 0 AND (? IS NULL OR tenant_id = ?) "
                        + "ORDER BY received_at, id LIMIT ?",
                (rs, rowNum) -> new EventRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant(), false),
                tenantId, tenantId, limit);
    }

    public int markProcessed(String id) {
        return jdbc.update("UPDATE channel_event SET processed = 1 WHERE id = ? AND processed = 0", id);
    }

    /** 事件统计：总数、已归并、待归并。 */
    public Map<String, Long> counts(String tenantId) {
        return jdbc.query("SELECT COUNT(*) AS total, COALESCE(SUM(processed), 0) AS processed "
                        + "FROM channel_event WHERE tenant_id = ?",
                rs -> {
                    Map<String, Long> result = new LinkedHashMap<>();
                    if (rs.next()) {
                        long total = rs.getLong(1);
                        long processed = rs.getLong(2);
                        result.put("total", total);
                        result.put("processed", processed);
                        result.put("pending", total - processed);
                    }
                    return result;
                }, tenantId);
    }
}
