package cn.itence.geo.common.error;

import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常兜底：任何未处理异常都落成统一 ErrorBody，不向前端泄露堆栈或渠道原始报错。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    ResponseEntity<ErrorBody> onBusiness(BusinessException ex) {
        return ResponseEntity.status(ex.getErrorCode().getStatus())
                .body(ErrorBody.of(ex.getErrorCode(), ex.getMessage(), ex.getHint()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorBody> onValidation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return badRequest(ErrorCode.VALIDATION_FAILED, detail);
    }

    @ExceptionHandler(BindException.class)
    ResponseEntity<ErrorBody> onBind(BindException ex) {
        String detail = ex.getFieldErrors().stream()
                .map(error -> error.getField() + ": " + error.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return badRequest(ErrorCode.VALIDATION_FAILED, detail);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ErrorBody> onMissingParameter(MissingServletRequestParameterException ex) {
        return badRequest(ErrorCode.VALIDATION_FAILED, "缺少参数: " + ex.getParameterName());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErrorBody> onTypeMismatch(MethodArgumentTypeMismatchException ex) {
        return badRequest(ErrorCode.VALIDATION_FAILED, "参数类型不匹配: " + ex.getName());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorBody> onUnreadable(HttpMessageNotReadableException ex) {
        return badRequest(ErrorCode.MALFORMED_REQUEST, null);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ErrorBody> onMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        return badRequest(ErrorCode.METHOD_NOT_ALLOWED, null);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<ErrorBody> onNoResource(NoResourceFoundException ex) {
        return badRequest(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorBody> onUnexpected(Exception ex) {
        // 未预期异常含堆栈与内部细节，只进日志，不回给客户端
        log.error("未处理异常", ex);
        return badRequest(ErrorCode.INTERNAL_ERROR, null);
    }

    private ResponseEntity<ErrorBody> badRequest(ErrorCode code, String message) {
        return ResponseEntity.status(code.getStatus())
                .body(ErrorBody.of(code, message, null));
    }
}
