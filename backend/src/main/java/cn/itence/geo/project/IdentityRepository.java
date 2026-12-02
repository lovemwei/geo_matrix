package cn.itence.geo.project;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class IdentityRepository {

    private final JdbcTemplate jdbc;

    public IdentityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long countTenants() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM tenant", Long.class);
        return count == null ? 0 : count;
    }

    public void insertTenant(String id, String name, String timezone) {
        jdbc.update("INSERT INTO tenant (id, name, timezone, created_at) VALUES (?, ?, ?, ?)",
                id, name, timezone, Timestamp.from(Instant.now()));
    }

    public void insertMember(String id, String tenantId, String username, String displayName,
                             String passwordHash, String role) {
        jdbc.update("INSERT INTO tenant_member "
                        + "(id, tenant_id, username, display_name, password_hash, role, status, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', ?)",
                id, tenantId, username, displayName, passwordHash, role, Timestamp.from(Instant.now()));
    }

    public Optional<TenantMember> findByUsername(String username) {
        return queryOne("SELECT id, tenant_id, username, display_name, password_hash, role, status, created_at "
                + "FROM tenant_member WHERE username = ?", username);
    }

    public Optional<TenantMember> findById(String memberId) {
        return queryOne("SELECT id, tenant_id, username, display_name, password_hash, role, status, created_at "
                + "FROM tenant_member WHERE id = ?", memberId);
    }

    public List<TenantMember> listByTenant(String tenantId) {
        return jdbc.query(
                "SELECT id, tenant_id, username, display_name, password_hash, role, status, created_at "
                        + "FROM tenant_member WHERE tenant_id = ? ORDER BY created_at",
                memberRowMapper(), tenantId);
    }

    private Optional<TenantMember> queryOne(String sql, Object... args) {
        List<TenantMember> rows = jdbc.query(sql, memberRowMapper(), args);
        return rows.stream().findFirst();
    }

    private org.springframework.jdbc.core.RowMapper<TenantMember> memberRowMapper() {
        return (rs, rowNum) -> new TenantMember(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7),
                rs.getTimestamp(8).toInstant());
    }
}
