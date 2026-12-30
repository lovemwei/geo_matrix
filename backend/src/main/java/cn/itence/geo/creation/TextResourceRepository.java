package cn.itence.geo.creation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 文本资源与资源分组存取。 */
@Component
public class TextResourceRepository {

    private final JdbcTemplate jdbc;

    public TextResourceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(TextResource resource) {
        jdbc.update("INSERT INTO text_resource (id, tenant_id, project_id, group_id, kind, category, content, "
                        + "source, creation_job_id, output_no, status, created_by, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                resource.id(), resource.tenantId(), resource.projectId(), resource.groupId(), resource.kind(),
                resource.category(), resource.content(), resource.source(), resource.creationJobId(),
                resource.outputNo(), resource.status(), resource.createdBy(), Timestamp.from(resource.createdAt()));
    }

    public Optional<TextResource> findById(String id) {
        List<TextResource> rows = jdbc.query(selectSql() + " WHERE id = ?", mapper(), id);
        return rows.stream().findFirst();
    }

    public List<TextResource> list(String tenantId, String projectId, String kind, String category, String groupId,
                                   String source, String status) {
        StringBuilder sql = new StringBuilder(selectSql()).append(" WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (kind != null) {
            sql.append(" AND kind = ?");
            args.add(kind);
        }
        if (category != null) {
            sql.append(" AND category = ?");
            args.add(category);
        }
        if (groupId != null) {
            sql.append(" AND group_id = ?");
            args.add(groupId);
        }
        if (source != null) {
            sql.append(" AND source = ?");
            args.add(source);
        }
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY created_at DESC LIMIT 500");
        return jdbc.query(sql.toString(), mapper(), args.toArray());
    }

    /** 智能制图取标题：按分类取 ACTIVE 标题，顺序稳定便于冻结。 */
    public List<TextResource> pickTitles(String tenantId, String projectId, String category, int limit) {
        return jdbc.query(selectSql() + " WHERE tenant_id = ? AND project_id = ? AND kind = 'TITLE' "
                        + "AND category = ? AND status = 'ACTIVE' ORDER BY created_at, id LIMIT ?",
                mapper(), tenantId, projectId, category, limit);
    }

    /** 按来源任务读产物：智能制图的短文用任务号 + 序号入库。 */
    public List<TextResource> listByCreationJob(String jobId) {
        return jdbc.query(selectSql() + " WHERE creation_job_id = ? ORDER BY output_no", mapper(), jobId);
    }

    public List<Integer> outputNumbers(String jobId) {
        return jdbc.query("SELECT output_no FROM text_resource WHERE creation_job_id = ? ORDER BY output_no",
                (rs, rowNum) -> rs.getInt(1), jobId);
    }

    /** 已有分类：按项目与类型去重，页面筛选与归类下拉直接用。 */
    public List<String> listCategories(String tenantId, String projectId, String kind) {
        StringBuilder sql = new StringBuilder("SELECT DISTINCT category FROM text_resource "
                + "WHERE tenant_id = ? AND project_id = ? AND category IS NOT NULL AND category <> ''");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (kind != null) {
            sql.append(" AND kind = ?");
            args.add(kind);
        }
        sql.append(" ORDER BY category");
        return jdbc.query(sql.toString(), (rs, rowNum) -> rs.getString(1), args.toArray());
    }

    public void updateCategory(String id, String category) {
        jdbc.update("UPDATE text_resource SET category = ?, updated_at = ? WHERE id = ?",
                category, Timestamp.from(Instant.now()), id);
    }

    public void archive(String id) {
        jdbc.update("UPDATE text_resource SET status = 'ARCHIVED', updated_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), id);
    }

    public void insertGroup(ResourceGroup group) {
        jdbc.update("INSERT INTO resource_group (id, tenant_id, project_id, kind, name, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                group.id(), group.tenantId(), group.projectId(), group.kind(), group.name(),
                Timestamp.from(group.createdAt()));
    }

    public Optional<ResourceGroup> findGroup(String groupId) {
        List<ResourceGroup> rows = jdbc.query("SELECT id, tenant_id, project_id, kind, name, created_at "
                + "FROM resource_group WHERE id = ?", groupMapper(), groupId);
        return rows.stream().findFirst();
    }

    public Optional<ResourceGroup> findGroupByName(String projectId, String kind, String name) {
        List<ResourceGroup> rows = jdbc.query("SELECT id, tenant_id, project_id, kind, name, created_at "
                        + "FROM resource_group WHERE project_id = ? AND kind = ? AND name = ?",
                (rs, rowNum) -> new ResourceGroup(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant()),
                projectId, kind, name);
        return rows.stream().findFirst();
    }

    public List<ResourceGroup> listGroups(String tenantId, String projectId, String kind) {
        if (kind == null) {
            return jdbc.query("SELECT id, tenant_id, project_id, kind, name, created_at FROM resource_group "
                            + "WHERE tenant_id = ? AND project_id = ? ORDER BY created_at",
                    groupMapper(), tenantId, projectId);
        }
        return jdbc.query("SELECT id, tenant_id, project_id, kind, name, created_at FROM resource_group "
                        + "WHERE tenant_id = ? AND project_id = ? AND kind = ? ORDER BY created_at",
                groupMapper(), tenantId, projectId, kind);
    }

    private String selectSql() {
        return "SELECT id, tenant_id, project_id, group_id, kind, category, content, source, creation_job_id, "
                + "output_no, status, created_by, created_at, updated_at FROM text_resource";
    }

    private RowMapper<TextResource> mapper() {
        return (rs, rowNum) -> new TextResource(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getString(9), rs.getObject(10, Integer.class), rs.getString(11), rs.getString(12),
                rs.getTimestamp(13).toInstant(),
                rs.getTimestamp(14) == null ? null : rs.getTimestamp(14).toInstant());
    }

    private RowMapper<ResourceGroup> groupMapper() {
        return (rs, rowNum) -> new ResourceGroup(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant());
    }
}
