package cn.itence.geo.common.auth;

/**
 * 已认证操作者：由会话令牌解析得出，控制器与权限判断统一使用。
 */
public record AuthenticatedOperator(String memberId, String tenantId, String tenantRole,
                                    String username, String displayName) {
}
