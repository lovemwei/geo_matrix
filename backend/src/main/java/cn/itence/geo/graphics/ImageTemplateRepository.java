package cn.itence.geo.graphics;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 模板与布局版本存取；修改模板时锁行更新 revision，再追加一版快照。 */
@Component
public class ImageTemplateRepository {

    private static final String COLUMNS = "id, tenant_id, project_id, name, width, height, status, revision, "
            + "created_by, created_at, updated_at";

    private final JdbcTemplate jdbc;

    public ImageTemplateRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(ImageTemplate template) {
        jdbc.update("INSERT INTO image_template (id, tenant_id, project_id, name, width, height, status, revision, "
                        + "created_by, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                template.id(), template.tenantId(), template.projectId(), template.name(), template.width(),
                template.height(), template.status(), template.revision(), template.createdBy(),
                Timestamp.from(template.createdAt()), Timestamp.from(template.updatedAt()));
    }

    public Optional<ImageTemplate> find(String id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM image_template WHERE id = ?", mapper(), id)
                .stream().findFirst();
    }

    public Optional<ImageTemplate> lock(String id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM image_template WHERE id = ? FOR UPDATE", mapper(), id)
                .stream().findFirst();
    }

    public void update(String id, String name, String status, int revision, Instant now) {
        jdbc.update("UPDATE image_template SET name = ?, status = ?, revision = ?, updated_at = ? WHERE id = ?",
                name, status, revision, Timestamp.from(now), id);
    }

    public List<ImageTemplate> list(String tenantId, String projectId, String status) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM image_template "
                + "WHERE tenant_id = ? AND project_id = ?");
        List<Object> args = new java.util.ArrayList<>(List.of(tenantId, projectId));
        if (status != null) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY created_at DESC");
        return jdbc.query(sql.toString(), mapper(), args.toArray());
    }

    public void insertVersion(ImageTemplateVersion version) {
        jdbc.update("INSERT INTO image_template_version (id, template_id, revision, layout_json, created_by, "
                        + "created_at) VALUES (?, ?, ?, ?, ?, ?)",
                version.id(), version.templateId(), version.revision(), version.layoutJson(),
                version.createdBy(), Timestamp.from(version.createdAt()));
    }

    public Optional<ImageTemplateVersion> findVersion(String templateId, int revision) {
        return jdbc.query("SELECT id, template_id, revision, layout_json, created_by, created_at "
                        + "FROM image_template_version WHERE template_id = ? AND revision = ?",
                versionMapper(), templateId, revision).stream().findFirst();
    }

    public List<ImageTemplateVersion> versions(String templateId) {
        return jdbc.query("SELECT id, template_id, revision, layout_json, created_by, created_at "
                        + "FROM image_template_version WHERE template_id = ? ORDER BY revision DESC",
                versionMapper(), templateId);
    }

    private RowMapper<ImageTemplate> mapper() {
        return (rs, rowNum) -> new ImageTemplate(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getString(4), rs.getInt(5), rs.getInt(6), rs.getString(7), rs.getInt(8), rs.getString(9),
                rs.getTimestamp(10).toInstant(), rs.getTimestamp(11).toInstant());
    }

    private RowMapper<ImageTemplateVersion> versionMapper() {
        return (rs, rowNum) -> new ImageTemplateVersion(rs.getString(1), rs.getString(2), rs.getInt(3),
                rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant());
    }
}
