package cn.itence.geo.creation;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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

/** 企业知识库：列表、创建、追加版本、版本历史与默认库标记。 */
@RestController
@RequestMapping("/api/v1")
public class KnowledgeController {

    private final KnowledgeService service;
    private final OperatorResolver operators;

    public KnowledgeController(KnowledgeService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record FieldsRequest(
            @Size(max = 255) String fullName,
            @Size(max = 128) String shortName,
            @Size(max = 512) String business,
            @Size(max = 8000) String advantages,
            @Size(max = 8000) String cases,
            @Size(max = 8000) String qualifications,
            @Size(max = 8000) String extra,
            @Size(max = 8000) String sources) {

        KnowledgeSnapshot toSnapshot() {
            return new KnowledgeSnapshot(fullName, shortName, business, advantages, cases,
                    qualifications, extra, sources);
        }
    }

    public record CreateRequest(@NotBlank @Size(max = 128) String name, Boolean isDefault,
                                @Valid FieldsRequest fields) {
    }

    public record VersionRequest(@Valid FieldsRequest fields, Boolean isDefault,
                                 @Pattern(regexp = "^(ACTIVE|ARCHIVED)$") String status) {
    }

    public record PatchRequest(Boolean isDefault, @Pattern(regexp = "^(ACTIVE|ARCHIVED)$") String status) {
    }

    @GetMapping("/projects/{projectId}/knowledge-bases")
    public List<KnowledgeService.BaseResponse> list(@PathVariable String projectId,
                                                    @RequestParam(required = false) String status,
                                                    HttpServletRequest request) {
        return service.list(operators.require(request), projectId, status);
    }

    @PostMapping("/projects/{projectId}/knowledge-bases")
    public ResponseEntity<KnowledgeService.BaseResponse> create(@PathVariable String projectId,
                                                                @Valid @RequestBody CreateRequest body,
                                                                HttpServletRequest request) {
        KnowledgeService.BaseResponse created = service.create(operators.require(request), projectId,
                new KnowledgeService.CreateCommand(body.name(), body.isDefault(),
                        body.fields() == null ? null : body.fields().toSnapshot()));
        return ResponseEntity.status(201).body(created);
    }

    @GetMapping("/knowledge-bases/{id}")
    public KnowledgeService.BaseResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @PostMapping("/knowledge-bases/{id}/versions")
    public KnowledgeService.BaseResponse addVersion(@PathVariable String id,
                                                    @Valid @RequestBody VersionRequest body,
                                                    HttpServletRequest request) {
        return service.addVersion(operators.require(request), id,
                new KnowledgeService.VersionCommand(
                        body.fields() == null ? null : body.fields().toSnapshot(),
                        body.isDefault(), body.status()));
    }

    @GetMapping("/knowledge-bases/{id}/versions")
    public List<KnowledgeService.VersionResponse> versions(@PathVariable String id, HttpServletRequest request) {
        return service.versions(operators.require(request), id);
    }

    @PatchMapping("/knowledge-bases/{id}")
    public KnowledgeService.BaseResponse patch(@PathVariable String id,
                                               @RequestBody PatchRequest body,
                                               HttpServletRequest request) {
        return service.setDefault(operators.require(request), id,
                Boolean.TRUE.equals(body.isDefault()), body.status());
    }
}
