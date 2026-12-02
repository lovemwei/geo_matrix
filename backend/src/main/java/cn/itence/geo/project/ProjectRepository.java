package cn.itence.geo.project;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class ProjectRepository {

    private final JdbcTemplate jdbc;

    public ProjectRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(ClientProject project) {
        jdbc.update("INSERT INTO client_project "
                        + "(id, tenant_id, name, display_name, status, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                project.id(), project.tenantId(), project.name(), project.displayName(),
                project.status(), Timestamp.from(project.createdAt()));
    }

    public Optional<ClientProject> findById(String projectId) {
        List<ClientProject> rows = jdbc.query(projectSql() + " WHERE id = ?", projectRowMapper(), projectId);
        return rows.stream().findFirst();
    }

    public List<ClientProject> listByTenant(String tenantId) {
        return jdbc.query(projectSql() + " WHERE tenant_id = ? ORDER BY created_at DESC", projectRowMapper(), tenantId);
    }

    public List<ClientProject> listByMember(String memberId) {
        return jdbc.query(
                "SELECT p.id, p.tenant_id, p.name, p.display_name, p.status, p.created_at, p.updated_at "
                        + "FROM client_project p JOIN project_member pm ON pm.project_id = p.id "
                        + "WHERE pm.member_id = ? ORDER BY p.created_at DESC",
                projectRowMapper(), memberId);
    }

    public Optional<String> findMemberRole(String projectId, String memberId) {
        List<String> roles = jdbc.query(
                "SELECT role FROM project_member WHERE project_id = ? AND member_id = ?",
                (rs, rowNum) -> rs.getString(1), projectId, memberId);
        return roles.stream().findFirst();
    }

    public boolean isMember(String projectId, String memberId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM project_member WHERE project_id = ? AND member_id = ?",
                Integer.class, projectId, memberId);
        return count != null && count > 0;
    }

    public void update(String projectId, String name, String displayName, String status) {
        jdbc.update("UPDATE client_project SET name = ?, display_name = ?, status = ?, updated_at = ? WHERE id = ?",
                name, displayName, status, Timestamp.from(Instant.now()), projectId);
    }

    public void insertMember(String id, String projectId, String memberId, String role) {
        jdbc.update("INSERT INTO project_member (id, project_id, member_id, role, created_at) VALUES (?, ?, ?, ?, ?)",
                id, projectId, memberId, role, Timestamp.from(Instant.now()));
    }

    public void deleteMembers(String projectId) {
        jdbc.update("DELETE FROM project_member WHERE project_id = ?", projectId);
    }

    public List<ProjectMemberView> listMembers(String projectId) {
        return jdbc.query(
                "SELECT pm.project_id, pm.member_id, m.username, m.display_name, pm.role "
                        + "FROM project_member pm JOIN tenant_member m ON m.id = pm.member_id "
                        + "WHERE pm.project_id = ? ORDER BY m.username",
                (rs, rowNum) -> new ProjectMemberView(
                        rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)),
                projectId);
    }

    private String projectSql() {
        return "SELECT id, tenant_id, name, display_name, status, created_at, updated_at FROM client_project";
    }

    private org.springframework.jdbc.core.RowMapper<ClientProject> projectRowMapper() {
        return (rs, rowNum) -> new ClientProject(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getTimestamp(6).toInstant(),
                rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant());
    }
}
