package cn.itence.geo.common.auth;

import java.util.Optional;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import jakarta.servlet.http.HttpServletRequest;

/**
 * 会话令牌到操作者身份的解析入口。控制器通过 {@link #require(HttpServletRequest)}
 * 取得当前操作者，未登录统一抛 401。
 */
public interface OperatorResolver {

    Optional<AuthenticatedOperator> resolve(HttpServletRequest request);

    default AuthenticatedOperator require(HttpServletRequest request) {
        return resolve(request).orElseThrow(
                () -> new BusinessException(ErrorCode.UNAUTHENTICATED, null));
    }
}
