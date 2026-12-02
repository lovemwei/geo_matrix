package cn.itence.geo.common.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 会话令牌存取：明文令牌不落库，仅存 SHA-256。
 */
@Component
public class SessionDao {

    private final JdbcTemplate jdbc;

    public SessionDao(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void create(String tokenHash, String memberId, Instant expiresAt) {
        jdbc.update(
                "INSERT INTO auth_session (token_hash, member_id, expires_at, created_at) VALUES (?, ?, ?, ?)",
                tokenHash, memberId, Timestamp.from(expiresAt), Timestamp.from(Instant.now()));
    }

    public Optional<AuthenticatedOperator> findActiveOperator(String tokenHash, Instant now) {
        List<AuthenticatedOperator> rows = jdbc.query(
                "SELECT m.id, m.tenant_id, m.role, m.username, m.display_name "
                        + "FROM auth_session s JOIN tenant_member m ON m.id = s.member_id "
                        + "WHERE s.token_hash = ? AND s.expires_at > ? AND m.status = 'ACTIVE'",
                (rs, rowNum) -> new AuthenticatedOperator(
                        rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)),
                tokenHash, Timestamp.from(now));
        return rows.stream().findFirst();
    }

    public void delete(String tokenHash) {
        jdbc.update("DELETE FROM auth_session WHERE token_hash = ?", tokenHash);
    }

    public void purgeExpired(Instant now) {
        jdbc.update("DELETE FROM auth_session WHERE expires_at <= ?", Timestamp.from(now));
    }
}
