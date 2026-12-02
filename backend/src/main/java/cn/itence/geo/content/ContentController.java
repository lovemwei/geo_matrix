package cn.itence.geo.content;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.auth.OperatorResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 稿件与审核：编辑、提交、审核、归档。 */
@RestController
@RequestMapping("/api/v1")
public class ContentController {

    private final ContentService service;
    private final OperatorResolver operators;

    public ContentController(ContentService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record FieldsRequest(@NotBlank @Size(max = 120) String title,
                                List<@Size(max = 40) String> topics,
                                @NotBlank @Size(max = 4000) String description,
                                List<String> mediaIds,
                                @Size(max = 64) String promotionArea) {
        ContentService.DraftFields toFields() {
            return new ContentService.DraftFields(title, topics, description, mediaIds, promotionArea);
        }
    }

    public record CreateRequest(@NotBlank String projectId, @Valid FieldsRequest content) {
    }

    public record RevisionRequest(@Valid FieldsRequest content) {
    }

    public record ReviewRequest(@NotBlank @Pattern(regexp = "^(APPROVED|REJECTED)$") String decision,
                                @Size(max = 255) String reason) {
    }

    @GetMapping("/content-drafts")
    public List<ContentService.DraftResponse> list(@RequestParam String projectId,
                                                   @RequestParam(required = false) String status,
                                                   HttpServletRequest request) {
        return service.list(operators.require(request), projectId, status);
    }

    @GetMapping("/content-drafts/{id}")
    public ContentService.DraftResponse detail(@PathVariable String id, HttpServletRequest request) {
        return service.detail(operators.require(request), id);
    }

    @PostMapping("/content-drafts")
    public ResponseEntity<ContentService.DraftResponse> create(@Valid @RequestBody CreateRequest body,
                                                               HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.create(operators.require(request), body.projectId(),
                body.content().toFields()));
    }

    @PostMapping("/content-drafts/{id}/revisions")
    public ContentService.DraftResponse addRevision(@PathVariable String id,
                                                    @Valid @RequestBody RevisionRequest body,
                                                    HttpServletRequest request) {
        return service.addRevision(operators.require(request), id, body.content().toFields());
    }

    @PostMapping("/content-drafts/{id}/submit")
    public ContentService.DraftResponse submit(@PathVariable String id, HttpServletRequest request) {
        return service.submit(operators.require(request), id);
    }

    @PostMapping("/content-drafts/{id}/archive")
    public ContentService.DraftResponse archive(@PathVariable String id, HttpServletRequest request) {
        return service.archive(operators.require(request), id);
    }

    @PostMapping("/content-revisions/{id}/review")
    public ContentService.DraftResponse review(@PathVariable String id, @Valid @RequestBody ReviewRequest body,
                                               HttpServletRequest request) {
        return service.review(operators.require(request), id, body.decision(), body.reason());
    }
}
