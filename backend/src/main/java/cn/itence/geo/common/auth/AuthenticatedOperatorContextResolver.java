package cn.itence.geo.common.auth;

import org.springframework.stereotype.Component;

import cn.itence.geo.common.idempotency.OperatorContextResolver;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 幂等键的租户与操作者维度来源：已登录时写入真实身份，未登录保持空串。
 * 登录落地后幂等记录自动带上身份维度，无需改动过滤器与存储。
 */
@Component
public class AuthenticatedOperatorContextResolver implements OperatorContextResolver {

    private final OperatorResolver operatorResolver;

    public AuthenticatedOperatorContextResolver(OperatorResolver operatorResolver) {
        this.operatorResolver = operatorResolver;
    }

    @Override
    public OperatorContext resolve(HttpServletRequest request) {
        return operatorResolver.resolve(request)
                .map(operator -> new OperatorContext(operator.tenantId(), operator.memberId()))
                .orElse(new OperatorContext("", ""));
    }
}
