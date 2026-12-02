package cn.itence.geo.creation;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/** 提示词模板与版本存取。 */
@Component
public class PromptRepository {

    private final JdbcTemplate jdbc;

    public PromptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertTemplate(PromptTemplate template) {
        jdbc.update("INSERT INTO prompt_template (id, scope, tenant_id, project_id, name, type, channel, "
                        + "description, current_version, status, created_by, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                template.id(), template.scope(), template.tenantId(), template.projectId(), template.name(),
                template.type(), template.channel(), template.description(), template.currentVersion(),
                template.status(), null, Timestamp.from(template.createdAt()),
                template.updatedAt() == null ? null : Timestamp.from(template.updatedAt()));
    }

    public void insertVersion(String id, String templateId, String tenantId, String projectId, int versionNo,
                              String body, String variablesJson, String createdBy, Instant createdAt) {
        jdbc.update("INSERT INTO prompt_version (id, template_id, tenant_id, project_id, version_no, body, "
                        + "variables, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, templateId, tenantId, projectId, versionNo, body, variablesJson, createdBy,
                Timestamp.from(createdAt));
    }

    public Optional<PromptTemplate> findTemplate(String templateId) {
        List<PromptTemplate> rows = jdbc.query(selectTemplateSql() + " WHERE t.id = ?", templateMapper(), templateId);
        return rows.stream().findFirst();
    }

    public List<PromptTemplate> listTemplates(String projectId, String type, String channel) {
        StringBuilder sql = new StringBuilder(selectTemplateSql())
                .append(" WHERE (t.scope = 'SYSTEM'");
        List<Object> args = new ArrayList<>();
        if (projectId != null) {
            sql.append(" OR t.project_id = ?");
            args.add(projectId);
        }
        sql.append(") AND t.status = 'ACTIVE'");
        if (type != null) {
            sql.append(" AND t.type = ?");
            args.add(type);
        }
        if (channel != null) {
            sql.append(" AND t.channel = ?");
            args.add(channel);
        }
        sql.append(" ORDER BY t.scope DESC, t.created_at");
        return jdbc.query(sql.toString(), templateMapper(), args.toArray());
    }

    public Optional<PromptTemplate> findSystemByType(String type) {
        List<PromptTemplate> rows = jdbc.query(selectTemplateSql()
                        + " WHERE t.scope = 'SYSTEM' AND t.status = 'ACTIVE' AND t.type = ? ORDER BY t.created_at LIMIT 1",
                templateMapper(), type);
        return rows.stream().findFirst();
    }

    public void updateTemplate(String templateId, int currentVersion, String name, String description,
                               String status, Instant updatedAt) {
        jdbc.update("UPDATE prompt_template SET current_version = ?, name = ?, description = ?, status = ?, "
                        + "updated_at = ? WHERE id = ?",
                currentVersion, name, description, status, Timestamp.from(updatedAt), templateId);
    }

    public List<PromptVersion> listVersions(String templateId) {
        return jdbc.query("SELECT id, template_id, version_no, body, variables, created_by, created_at "
                        + "FROM prompt_version WHERE template_id = ? ORDER BY version_no DESC",
                versionMapper(), templateId);
    }

    public Optional<PromptVersion> findVersion(String templateId, int versionNo) {
        List<PromptVersion> rows = jdbc.query("SELECT id, template_id, version_no, body, variables, created_by, "
                        + "created_at FROM prompt_version WHERE template_id = ? AND version_no = ?",
                versionMapper(), templateId, versionNo);
        return rows.stream().findFirst();
    }

    private String selectTemplateSql() {
        return "SELECT t.id, t.scope, t.tenant_id, t.project_id, t.name, t.type, t.channel, t.description, "
                + "t.current_version, t.status, t.created_at, t.updated_at, v.body, v.variables "
                + "FROM prompt_template t LEFT JOIN prompt_version v "
                + "ON v.template_id = t.id AND v.version_no = t.current_version";
    }

    private RowMapper<PromptTemplate> templateMapper() {
        return (rs, rowNum) -> new PromptTemplate(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getInt(9), rs.getString(10),
                rs.getTimestamp(11).toInstant(),
                rs.getTimestamp(12) == null ? null : rs.getTimestamp(12).toInstant(),
                rs.getString(13), PromptService.readVariables(rs.getString(14)));
    }

    private RowMapper<PromptVersion> versionMapper() {
        return (rs, rowNum) -> new PromptVersion(rs.getString(1), rs.getString(2), rs.getInt(3),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant());
    }
}
