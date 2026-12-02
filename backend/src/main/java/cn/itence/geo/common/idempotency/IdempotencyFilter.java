package cn.itence.geo.common.idempotency;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.common.error.ErrorBody;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Idempotency-Key 幂等处理：
 * 同键同请求返回原结果（含错误响应），同键不同内容返回 409，并发同键返回 409 IN_PROGRESS，
 * IN_PROGRESS 超时后同请求可接管。适用于 JSON 写接口；SSE 或流式下载不走本过滤器。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 100)
public class IdempotencyFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyFilter.class);

    private final IdempotencyStore store;
    private final OperatorContextResolver operatorResolver;
    private final IdempotencyProperties properties;
    private final ObjectMapper objectMapper;

    public IdempotencyFilter(IdempotencyStore store, OperatorContextResolver operatorResolver,
                             IdempotencyProperties properties, ObjectMapper objectMapper) {
        this.store = store;
        this.operatorResolver = operatorResolver;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String method = request.getMethod();
        boolean writeMethod = "POST".equalsIgnoreCase(method)
                || "PUT".equalsIgnoreCase(method)
                || "PATCH".equalsIgnoreCase(method);
        if (!writeMethod) {
            return true;
        }
        String key = request.getHeader("Idempotency-Key");
        if (key == null || key.isBlank()) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith("/api/v1/")
                || "/api/v1/delivery-exports".equals(request.getServletPath())
                || ("POST".equalsIgnoreCase(method) && path.matches("/api/v1/publish-previews/[^/]+/confirm"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String key = request.getHeader("Idempotency-Key").trim();
        if (key.length() > 255) {
            writeError(response, ErrorCode.VALIDATION_FAILED, "Idempotency-Key 过长", null);
            return;
        }

        byte[] body = request.getInputStream().readAllBytes();
        String path = request.getRequestURI().substring(request.getContextPath().length());
        OperatorContextResolver.OperatorContext operator;
        try {
            operator = operatorResolver.resolve(request);
        } catch (RuntimeException resolveFailure) {
            // 会话查询依赖数据库，基础设施故障按统一错误体响应，而非容器错误页
            log.error("操作者身份解析失败", resolveFailure);
            writeError(response, ErrorCode.INTERNAL_ERROR, null, null);
            return;
        }
        String scope = request.getMethod().toUpperCase(Locale.ROOT) + " " + path;
        String scopeHash = RequestFingerprint.sha256Hex(RequestFingerprint.utf8(scope));
        String requestHash = RequestFingerprint.forHttpRequest(scope, request.getQueryString(), body);

        long rowId;
        try {
            rowId = store.begin(operator.tenantId(), operator.operatorId(), key, scope, scopeHash,
                    requestHash, Instant.now().plus(properties.getInProgressTimeout()));
        } catch (DuplicateKeyException duplicate) {
            IdempotencyStore.ExistingRecord existing = store.find(
                    operator.tenantId(), operator.operatorId(), scopeHash, key).orElseThrow(() -> duplicate);
            if (!existing.requestHash().equals(requestHash)) {
                writeError(response, ErrorCode.IDEMPOTENCY_KEY_CONFLICT, null, "该键已绑定其他请求内容，请换用新的 Idempotency-Key");
                return;
            }
            if (existing.completed()) {
                replay(response, existing);
                return;
            }
            boolean takeover = existing.expiresAt().isBefore(Instant.now())
                    && store.tryTakeoverExpired(existing.id(), Instant.now().plus(properties.getInProgressTimeout()));
            if (!takeover) {
                writeError(response, ErrorCode.IDEMPOTENCY_IN_PROGRESS, null, "前序同键请求仍在处理，稍后以同一键重试");
                return;
            }
            rowId = existing.id();
        } catch (RuntimeException storageFailure) {
            log.error("幂等记录写入失败 key={}", key, storageFailure);
            writeError(response, ErrorCode.INTERNAL_ERROR, null, null);
            return;
        }

        CachedBodyRequestWrapper cachedRequest = new CachedBodyRequestWrapper(request, body);
        ContentCachingResponseWrapper cachedResponse = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(cachedRequest, cachedResponse);
        } finally {
            persistResult(rowId, key, cachedResponse);
            cachedResponse.copyBodyToResponse();
        }
    }

    private void replay(HttpServletResponse response, IdempotencyStore.ExistingRecord existing) throws IOException {
        response.setStatus(existing.responseStatus() != null ? existing.responseStatus() : HttpServletResponse.SC_OK);
        if (existing.responseContentType() != null) {
            response.setContentType(existing.responseContentType());
        }
        if (existing.responseBody() != null) {
            byte[] bytes = existing.responseBody().getBytes(StandardCharsets.UTF_8);
            response.setContentLength(bytes.length);
            response.getOutputStream().write(bytes);
        }
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message, String hint)
            throws IOException {
        response.setStatus(code.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), ErrorBody.of(code, message, hint));
    }

    private void persistResult(long rowId, String key, ContentCachingResponseWrapper response) {
        try {
            String body = new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
            store.complete(rowId, response.getStatus(), body, response.getContentType());
        } catch (RuntimeException ex) {
            // 结果已发往客户端，落库失败只记日志；行保留 IN_PROGRESS，超时后允许同请求重新接管
            log.error("幂等结果落库失败 key={}", key, ex);
        }
    }

    /** 正文体只读一次并缓存，供指纹计算与下游控制器重复读取。 */
    static final class CachedBodyRequestWrapper extends HttpServletRequestWrapper {

        private final byte[] body;

        CachedBodyRequestWrapper(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream buffer = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return buffer.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public int read() {
                    return buffer.read();
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
