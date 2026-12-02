package cn.itence.geo.common.error;

/**
 * 携带稳定错误码的业务异常。可展示给前端的摘要放 message，处理建议放 hint。
 */
public final class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;
    private final String hint;

    public BusinessException(ErrorCode errorCode, String message) {
        this(errorCode, message, null);
    }

    public BusinessException(ErrorCode errorCode, String message, String hint) {
        super(message);
        this.errorCode = errorCode;
        this.hint = hint;
    }

    public ErrorCode getErrorCode() {
        return errorCode;
    }

    public String getHint() {
        return hint;
    }
}
