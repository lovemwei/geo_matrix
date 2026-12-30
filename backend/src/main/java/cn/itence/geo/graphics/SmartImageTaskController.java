package cn.itence.geo.graphics;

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
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 智能制图：按标题分类派生短文并套模板出图。 */
@RestController
@RequestMapping("/api/v1")
public class SmartImageTaskController {

    private final SmartImageTaskService service;
    private final OperatorResolver operators;

    public SmartImageTaskController(SmartImageTaskService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateRequest(@NotBlank String projectId,
                                @NotBlank @Size(max = 64) String titleCategory,
                                @NotBlank String templateId,
                                @Size(max = 36) String knowledgeBaseId,
                                @Min(100) @Max(600) Integer articleLength,
                                @Min(1) @Max(10) Integer count,
                                String groupId) {
    }

    @PostMapping("/smart-image-tasks")
    public ResponseEntity<SmartImageTaskService.TaskResponse> create(@Valid @RequestBody CreateRequest body,
                                                                     HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.create(operators.require(request),
                new SmartImageTaskService.CreateCommand(body.projectId(), body.titleCategory(), body.templateId(),
                        body.knowledgeBaseId(), body.articleLength(), body.count(), body.groupId())));
    }

    @GetMapping("/smart-image-tasks")
    public List<SmartImageTaskService.TaskResponse> list(@RequestParam String projectId,
                                                         @RequestParam(required = false) Integer limit,
                                                         HttpServletRequest request) {
        return service.list(operators.require(request), projectId, limit);
    }

    @GetMapping("/smart-image-tasks/{id}")
    public SmartImageTaskService.TaskResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @PostMapping("/smart-image-tasks/{id}/retry")
    public SmartImageTaskService.TaskResponse retry(@PathVariable String id, HttpServletRequest request) {
        return service.retry(operators.require(request), id);
    }
}
