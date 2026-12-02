package cn.itence.geo.common.idempotency;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 操作者上下文：幂等键的租户与操作者维度来源。登录落地后由认证实现替换默认解析器，
 * 幂等记录自动带上身份维度，无需改动过滤器与存储。
 */
public interface OperatorContextResolver {

    OperatorContext resolve(HttpServletRequest request);

    /**
     * tenantId 与 operatorId 为空串时表示尚未登录，参与唯一键不会与其他身份冲突。
     */
    record OperatorContext(String tenantId, String operatorId) {
    }
}
