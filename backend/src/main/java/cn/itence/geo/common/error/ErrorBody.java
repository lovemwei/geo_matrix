package cn.itence.geo.common.error;

/**
 * 统一错误响应体：稳定 code、可展示摘要、可选动作提示。
 */
public record ErrorBody(String code, String message, String hint) {

    public static ErrorBody of(ErrorCode code, String message, String hint) {
        String resolved = message != null ? message : code.getDefaultMessage();
        return new ErrorBody(code.getCode(), resolved, hint);
    }

    public static ErrorBody of(ErrorCode code) {
        return of(code, code.getDefaultMessage(), null);
    }
}
