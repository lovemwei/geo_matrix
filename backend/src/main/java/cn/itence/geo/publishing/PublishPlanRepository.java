package cn.itence.geo.publishing;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * 计划与版本存取。草稿更新使用 {@code revision} 条件更新，并发修改只有一个成功。
 */
@Component
public class PublishPlanRepository {

    private final JdbcTemplate jdbc;

    public PublishPlanRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record PlanVersion(String id, String planId, int revision, String snapshot,
                              String createdBy, Instant createdAt) {
    }

    public java.util.Optional<String> findTenantTimezone(String tenantId) {
        List<String> rows = jdbc.query("SELECT timezone FROM tenant WHERE id = ?",
                (rs, rowNum) -> rs.getString(1), tenantId);
        return rows.stream().findFirst();
    }

    public void insert(PublishPlan plan) {
        jdbc.update("INSERT INTO publish_plan "
                        + "(id, tenant_id, project_id, name, purpose, content_type, mode, timezone, status, "
                        + "revision, schedule_json, selection_json, created_by, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                plan.id(), plan.tenantId(), plan.projectId(), plan.name(), plan.purpose(),
                plan.contentType(), plan.mode(), plan.timezone(), plan.status(), plan.revision(),
                plan.scheduleJson(), plan.selectionJson(), plan.createdBy(), Timestamp.from(plan.createdAt()));
    }

    /** 确认后推进计划状态（DRAFT → SCHEDULED）。 */
    public void updateStatus(String planId, String status) {
        updateStatus(planId, status, Instant.now());
    }

    void updateStatus(String planId, String status, Instant changedAt) {
        jdbc.update("UPDATE publish_plan SET status = ?, updated_at = ? WHERE id = ?",
                status, Timestamp.from(changedAt), planId);
    }

    void updateExecutionStatus(String planId, String status) {
        jdbc.update("UPDATE publish_plan SET status = ?, updated_at = ? WHERE id = ? "
                        + "AND status IN ('SCHEDULED', 'ACTIVE', 'COMPLETED')",
                status, Timestamp.from(Instant.now()), planId);
    }

    public void insertVersion(String id, String planId, String tenantId, String projectId, int revision,
                              String snapshot, String createdBy, Instant createdAt) {
        jdbc.update("INSERT INTO publish_plan_version "
                        + "(id, plan_id, tenant_id, project_id, revision, snapshot, created_by, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, planId, tenantId, projectId, revision, snapshot, createdBy, Timestamp.from(createdAt));
    }

    public Optional<PublishPlan> findById(String planId) {
        List<PublishPlan> rows = jdbc.query(selectPlan("p") + " WHERE p.id = ?", planMapper(), planId);
        return rows.stream().findFirst();
    }

    void lockById(String planId) {
        jdbc.queryForObject("SELECT id FROM publish_plan WHERE id = ? FOR UPDATE", String.class, planId);
    }

    public List<PublishPlan> listByProject(String tenantId, String projectId, String status) {
        if (status == null) {
            return jdbc.query(selectPlan("p")
                            + " WHERE p.tenant_id = ? AND p.project_id = ? ORDER BY p.created_at DESC",
                    planMapper(), tenantId, projectId);
        }
        return jdbc.query(selectPlan("p")
                        + " WHERE p.tenant_id = ? AND p.project_id = ? AND p.status = ? ORDER BY p.created_at DESC",
                planMapper(), tenantId, projectId, status);
    }

    /** 租户管理员看全租户；其余按项目成员范围过滤。 */
    public List<PublishPlan> listVisible(String tenantId, String memberId, boolean tenantAdmin, String status) {
        String statusClause = status == null ? "" : " AND p.status = ?";
        Object[] args;
        String sql;
        if (tenantAdmin) {
            sql = selectPlan("p") + " WHERE p.tenant_id = ?" + statusClause + " ORDER BY p.created_at DESC";
            args = status == null ? new Object[] {tenantId} : new Object[] {tenantId, status};
        } else {
            sql = selectPlan("p") + " JOIN project_member pm ON pm.project_id = p.project_id"
                    + " WHERE p.tenant_id = ? AND pm.member_id = ?" + statusClause
                    + " ORDER BY p.created_at DESC";
            args = status == null
                    ? new Object[] {tenantId, memberId}
                    : new Object[] {tenantId, memberId, status};
        }
        return jdbc.query(sql, planMapper(), args);
    }

    /**
     * 条件更新草稿。返回 0 表示 revision 已被其他请求推进，调用方按冲突处理。
     */
    public int updateDraft(PublishPlan plan, int expectedRevision) {
        return jdbc.update("UPDATE publish_plan SET name = ?, purpose = ?, content_type = ?, mode = ?, "
                        + "timezone = ?, revision = ?, schedule_json = ?, selection_json = ?, updated_at = ? "
                        + "WHERE id = ? AND revision = ? AND status = 'DRAFT'",
                plan.name(), plan.purpose(), plan.contentType(), plan.mode(), plan.timezone(),
                plan.revision(), plan.scheduleJson(), plan.selectionJson(), Timestamp.from(plan.updatedAt()),
                plan.id(), expectedRevision);
    }

    public List<PlanVersion> listVersions(String planId) {
        return jdbc.query("SELECT id, plan_id, revision, snapshot, created_by, created_at "
                        + "FROM publish_plan_version WHERE plan_id = ? ORDER BY revision DESC",
                (rs, rowNum) -> new PlanVersion(rs.getString(1), rs.getString(2), rs.getInt(3),
                        rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant()),
                planId);
    }

    private String selectPlan(String alias) {
        return "SELECT " + alias + ".id, " + alias + ".tenant_id, " + alias + ".project_id, " + alias + ".name, "
                + alias + ".purpose, " + alias + ".content_type, " + alias + ".mode, " + alias + ".timezone, "
                + alias + ".status, " + alias + ".revision, " + alias + ".schedule_json, "
                + alias + ".selection_json, " + alias + ".created_by, " + alias + ".created_at, "
                + alias + ".updated_at FROM publish_plan " + alias;
    }

    private RowMapper<PublishPlan> planMapper() {
        return (rs, rowNum) -> new PublishPlan(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getInt(10),
                rs.getString(11), rs.getString(12), rs.getString(13),
                rs.getTimestamp(14).toInstant(),
                rs.getTimestamp(15) == null ? null : rs.getTimestamp(15).toInstant());
    }
}
