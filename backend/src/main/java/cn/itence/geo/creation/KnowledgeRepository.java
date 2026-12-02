package cn.itence.geo.creation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 知识库与版本存取。 */
@Component
public class KnowledgeRepository {

    private final JdbcTemplate jdbc;

    public KnowledgeRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertBase(KnowledgeBase base) {
        jdbc.update("INSERT INTO knowledge_base (id, tenant_id, project_id, name, is_default, current_version, "
                        + "status, created_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                base.id(), base.tenantId(), base.projectId(), base.name(), base.isDefault() ? 1 : 0,
                base.currentVersion(), base.status(), base.createdBy(), Timestamp.from(base.createdAt()),
                base.updatedAt() == null ? null : Timestamp.from(base.updatedAt()));
    }

    public Optional<KnowledgeBase> findBase(String baseId) {
        List<KnowledgeBase> rows = jdbc.query("SELECT id, tenant_id, project_id, name, is_default, current_version, "
                + "status, created_by, created_at, updated_at FROM knowledge_base WHERE id = ?", baseMapper(), baseId);
        return rows.stream().findFirst();
    }

    public List<KnowledgeBase> listBases(String tenantId, String projectId, String status) {
        StringBuilder sql = new StringBuilder("SELECT id, tenant_id, project_id, name, is_default, current_version, "
                + "status, created_by, created_at, updated_at FROM knowledge_base WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new ArrayList<>(List.of(tenantId, projectId));
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY is_default DESC, created_at DESC");
        return jdbc.query(sql.toString(), baseMapper(), args.toArray());
    }

    public void insertVersion(String id, String baseId, String tenantId, String projectId, int versionNo,
                              String snapshotJson, String createdBy, Instant createdAt) {
        jdbc.update("INSERT INTO knowledge_version (id, base_id, tenant_id, project_id, version_no, snapshot, "
                        + "created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                id, baseId, tenantId, projectId, versionNo, snapshotJson, createdBy, Timestamp.from(createdAt));
    }

    public Optional<KnowledgeVersion> findVersion(String baseId, int versionNo) {
        List<KnowledgeVersion> rows = jdbc.query("SELECT id, base_id, version_no, snapshot, created_by, created_at "
                + "FROM knowledge_version WHERE base_id = ? AND version_no = ?", versionMapper(), baseId, versionNo);
        return rows.stream().findFirst();
    }

    public List<KnowledgeVersion> listVersions(String baseId) {
        return jdbc.query("SELECT id, base_id, version_no, snapshot, created_by, created_at "
                + "FROM knowledge_version WHERE base_id = ? ORDER BY version_no DESC", versionMapper(), baseId);
    }

    public void updateBase(String baseId, int currentVersion, boolean isDefault, String status, Instant updatedAt) {
        jdbc.update("UPDATE knowledge_base SET current_version = ?, is_default = ?, status = ?, updated_at = ? "
                + "WHERE id = ?", currentVersion, isDefault ? 1 : 0, status, Timestamp.from(updatedAt), baseId);
    }

    public void clearDefault(String projectId) {
        jdbc.update("UPDATE knowledge_base SET is_default = 0 WHERE project_id = ? AND is_default = 1", projectId);
    }

    private RowMapper<KnowledgeBase> baseMapper() {
        return (rs, rowNum) -> new KnowledgeBase(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getBoolean(5), rs.getInt(6), rs.getString(7), rs.getString(8), rs.getTimestamp(9).toInstant(),
                rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant());
    }

    private RowMapper<KnowledgeVersion> versionMapper() {
        return (rs, rowNum) -> new KnowledgeVersion(rs.getString(1), rs.getString(2), rs.getInt(3),
                rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant());
    }
}
