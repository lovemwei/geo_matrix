package cn.itence.geo.project;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthProperties;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.auth.PasswordHasher;
import cn.itence.geo.common.auth.SessionDao;
import cn.itence.geo.common.auth.TokenGenerator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.common.idempotency.RequestFingerprint;

@Component
public class AuthService {

    private final IdentityRepository identities;
    private final SessionDao sessions;
    private final PasswordHasher hasher;
    private final AuthProperties properties;
    private final AuditRecorder audit;

    public AuthService(IdentityRepository identities, SessionDao sessions, PasswordHasher hasher,
                       AuthProperties properties, AuditRecorder audit) {
        this.identities = identities;
        this.sessions = sessions;
        this.hasher = hasher;
        this.properties = properties;
        this.audit = audit;
    }

    public record BootstrapResult(String tenantId, String adminMemberId) {
    }

    public record LoginResult(String token, Instant expiresAt, AuthenticatedOperator operator) {
    }

    /**
     * 初始化首个租户与其管理员。仅当租户表为空时允许执行，避免多租户部署被误开初始化口子。
     */
    public BootstrapResult bootstrap(String tenantName, String timezone, String adminUsername,
                                     String adminPassword, String adminDisplayName) {
        if (identities.countTenants() > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "已存在租户，初始化仅允许执行一次");
        }
        String tenantId = UUID.randomUUID().toString();
        identities.insertTenant(tenantId, tenantName, timezone);
        String memberId = UUID.randomUUID().toString();
        identities.insertMember(memberId, tenantId, adminUsername, adminDisplayName,
                hasher.hash(adminPassword), TenantRole.ADMIN.name());
        audit.record(new AuditRecorder.AuditEntry(tenantId, memberId, "tenant.bootstrap",
                "tenant", tenantId, null, Map.of("tenantName", tenantName, "adminUsername", adminUsername)));
        return new BootstrapResult(tenantId, memberId);
    }

    public LoginResult login(String username, String password) {
        sessions.purgeExpired(Instant.now());
        TenantMember member = identities.findByUsername(username).orElse(null);
        // 统一文案不区分账号不存在与密码错误，避免枚举有效用户名
        if (member == null || !"ACTIVE".equals(member.status())
                || !hasher.matches(password, member.passwordHash())) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED, "用户名或密码错误");
        }
        String token = TokenGenerator.newToken();
        Instant expiresAt = Instant.now().plus(properties.getTokenTtl());
        sessions.create(RequestFingerprint.sha256Hex(RequestFingerprint.utf8(token)), member.id(), expiresAt);
        AuthenticatedOperator operator = new AuthenticatedOperator(
                member.id(), member.tenantId(), member.role(), member.username(), member.displayName());
        return new LoginResult(token, expiresAt, operator);
    }
}
