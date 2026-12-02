package cn.itence.geo.publishing;

import java.io.IOException;
import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.auth.OperatorResolver;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.common.idempotency.RequestFingerprint;
import cn.itence.geo.publishing.PublishPreviewService.ConfirmCommand;
import cn.itence.geo.publishing.PublishPreviewService.ConfirmationKey;
import jakarta.servlet.http.HttpServletRequest;

/** 预览、确认与发布项查询。确认接口支持 Idempotency-Key 重放。 */
@RestController
@RequestMapping("/api/v1")
public class PublishPreviewController {

    private final PublishPreviewService service;
    private final OperatorResolver operators;
    private final ObjectMapper objectMapper;

    public PublishPreviewController(PublishPreviewService service, OperatorResolver operators,
                                    ObjectMapper objectMapper) {
        this.service = service;
        this.operators = operators;
        this.objectMapper = objectMapper;
    }

    public record PreviewRequest(Integer planRevision) {
    }

    @PostMapping("/publish-plans/{id}/preview")
    public ResponseEntity<PublishPreviewService.PreviewResponse> preview(
            @PathVariable String id, @RequestBody(required = false) PreviewRequest body,
            HttpServletRequest request) {
        Integer revision = body == null ? null : body.planRevision();
        return ResponseEntity.status(201).body(service.preview(operators.require(request), id, revision));
    }

    @GetMapping("/publish-previews/{id}")
    public PublishPreviewService.PreviewResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @GetMapping("/publish-plans/{id}/previews/{previewId}/candidates")
    public PublishPreviewService.CandidatePage candidates(@PathVariable String id, @PathVariable String previewId,
                                                          @RequestParam(defaultValue = "0") int offset,
                                                          @RequestParam(defaultValue = "50") int limit,
                                                          HttpServletRequest request) {
        return service.candidates(operators.require(request), id, previewId, offset, limit);
    }

    @PostMapping("/publish-previews/{id}/confirm")
    public PublishPreviewService.ConfirmResponse confirm(@PathVariable String id,
                                                         @RequestBody(required = false) byte[] body,
                                                         HttpServletRequest request) {
        var operator = operators.require(request);
        String key = request.getHeader("Idempotency-Key");
        ConfirmationKey confirmationKey = null;
        if (key != null && !key.isBlank()) {
            key = key.trim();
            if (key.length() > 255) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "Idempotency-Key 过长");
            }
            String scope = "POST " + request.getRequestURI().substring(request.getContextPath().length());
            confirmationKey = new ConfirmationKey(key, scope,
                    RequestFingerprint.forHttpRequest(scope, request.getQueryString(), body));
        }
        ConfirmCommand command = null;
        if (body != null && body.length > 0) {
            try {
                command = objectMapper.readValue(body, ConfirmCommand.class);
            } catch (IOException ex) {
                throw new BusinessException(ErrorCode.MALFORMED_REQUEST, "确认参数格式无法解析");
            }
        }
        return service.confirm(operator, id, command == null ? new ConfirmCommand(null, List.of()) : command,
                confirmationKey);
    }

    @GetMapping("/publish-items")
    public List<PreviewRepository.ItemRow> items(@RequestParam String projectId,
                                                 @RequestParam(required = false) String status,
                                                 HttpServletRequest request) {
        return service.items(operators.require(request), projectId, status);
    }
}
