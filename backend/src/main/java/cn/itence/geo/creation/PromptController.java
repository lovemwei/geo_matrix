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

/** 提示词模板：系统模板 + 项目模板的列表、创建、追加版本、复制与归档。 */
@RestController
@RequestMapping("/api/v1/prompt-templates")
public class PromptController {

    private final PromptService service;
    private final OperatorResolver operators;

    public PromptController(PromptService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateRequest(
            @NotBlank String projectId,
            @NotBlank @Size(max = 128) String name,
            @NotBlank @Pattern(regexp = "^(TITLE|TOPIC|DESCRIPTION|IMAGE|CONTEXT)$") String type,
            @Pattern(regexp = "^(ALL|DOUYIN|XIAOHONGSHU|VIDEO_ACCOUNT)$") String channel,
            @Size(max = 255) String description,
            @NotBlank @Size(max = 8000) String body,
            List<String> variables) {
    }

    public record VersionRequest(@NotBlank @Size(max = 8000) String body, List<String> variables,
                                 @Size(max = 128) String name, @Size(max = 255) String description,
                                 @Pattern(regexp = "^(ACTIVE|ARCHIVED)$") String status) {
    }

    public record CopyRequest(@NotBlank String projectId, @Size(max = 128) String name) {
    }

    public record PatchRequest(@NotBlank @Pattern(regexp = "^(ACTIVE|ARCHIVED)$") String status) {
    }

    @GetMapping
    public List<PromptService.TemplateResponse> list(@RequestParam(required = false) String projectId,
                                                     @RequestParam(required = false) String type,
                                                     @RequestParam(required = false) String channel,
                                                     HttpServletRequest request) {
        return service.list(operators.require(request), projectId, type, channel);
    }

    @PostMapping
    public ResponseEntity<PromptService.TemplateResponse> create(@Valid @RequestBody CreateRequest body,
                                                                 HttpServletRequest request) {
        PromptService.TemplateResponse created = service.create(operators.require(request),
                new PromptService.CreateCommand(body.projectId(), body.name(), body.type(), body.channel(),
                        body.description(), body.body(), body.variables()));
        return ResponseEntity.status(201).body(created);
    }

    @PostMapping("/{id}/versions")
    public PromptService.TemplateResponse addVersion(@PathVariable String id,
                                                     @Valid @RequestBody VersionRequest body,
                                                     HttpServletRequest request) {
        return service.addVersion(operators.require(request), id,
                new PromptService.VersionCommand(body.body(), body.variables(), body.name(),
                        body.description(), body.status()));
    }

    @PostMapping("/{id}/copy")
    public ResponseEntity<PromptService.TemplateResponse> copy(@PathVariable String id,
                                                               @Valid @RequestBody CopyRequest body,
                                                               HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.copy(operators.require(request), id,
                body.projectId(), body.name()));
    }

    @GetMapping("/{id}/versions")
    public List<PromptService.VersionResponse> versions(@PathVariable String id, HttpServletRequest request) {
        return service.versions(operators.require(request), id);
    }

    @PatchMapping("/{id}")
    public PromptService.TemplateResponse patch(@PathVariable String id, @Valid @RequestBody PatchRequest body,
                                                HttpServletRequest request) {
        return service.archive(operators.require(request), id, body.status());
    }
}
