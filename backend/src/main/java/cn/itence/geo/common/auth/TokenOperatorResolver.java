package cn.itence.geo.common.auth;

import java.time.Instant;
import java.util.Optional;

import org.springframework.stereotype.Component;

import cn.itence.geo.common.idempotency.RequestFingerprint;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Bearer 会话令牌解析。数据库异常向上抛出（基础设施故障按 500 处理），无令牌返回空。
 */
@Component
public class TokenOperatorResolver implements OperatorResolver {

    private final SessionDao sessions;

    public TokenOperatorResolver(SessionDao sessions) {
        this.sessions = sessions;
    }

    @Override
    public Optional<AuthenticatedOperator> resolve(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return Optional.empty();
        }
        String token = header.substring("Bearer ".length()).trim();
        if (token.isEmpty()) {
            return Optional.empty();
        }
        String tokenHash = RequestFingerprint.sha256Hex(RequestFingerprint.utf8(token));
        return sessions.findActiveOperator(tokenHash, Instant.now());
    }
}
