package cn.itence.geo.agent;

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
import jakarta.validation.constraints.Size;

/** 智能体中心：目录与系统提示词。 */
@RestController
@RequestMapping("/api/v1")
public class AgentController {

    private final AgentService service;
    private final OperatorResolver operators;

    public AgentController(AgentService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateRequest(@NotBlank String projectId,
                                @NotBlank @Size(max = 64) String name,
                                @NotBlank @Size(max = 64) String category,
                                @Size(max = 500) String description,
                                @NotBlank @Size(max = 2000) String systemPrompt,
                                @Size(max = 5) List<@NotBlank String> knowledgeBaseIds) {
    }

    public record UpdateRequest(@Size(max = 64) String name,
                                @Size(max = 64) String category,
                                @Size(max = 500) String description,
                                @Size(max = 2000) String systemPrompt,
                                @Size(max = 5) List<@NotBlank String> knowledgeBaseIds,
                                Boolean archive) {
    }

    @PostMapping("/agents")
    public ResponseEntity<AgentService.AgentResponse> create(@Valid @RequestBody CreateRequest body,
                                                              HttpServletRequest request) {
        return ResponseEntity.status(201).body(service.create(operators.require(request),
                new AgentService.CreateCommand(body.projectId(), body.name(), body.category(), body.description(),
                        body.systemPrompt(), body.knowledgeBaseIds())));
    }

    @GetMapping("/agents")
    public List<AgentService.AgentResponse> list(@RequestParam String projectId,
                                                 @RequestParam(required = false) String category,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) String status,
                                                 HttpServletRequest request) {
        return service.list(operators.require(request), projectId, category, keyword, status);
    }

    @GetMapping("/agents/categories")
    public List<String> categories(@RequestParam String projectId, HttpServletRequest request) {
        return service.listCategories(operators.require(request), projectId);
    }

    @GetMapping("/agents/{id}")
    public AgentService.AgentResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @PatchMapping("/agents/{id}")
    public AgentService.AgentResponse update(@PathVariable String id, @Valid @RequestBody UpdateRequest body,
                                             HttpServletRequest request) {
        return service.update(operators.require(request), id,
                new AgentService.UpdateCommand(body.name(), body.category(), body.description(), body.systemPrompt(),
                        body.knowledgeBaseIds(), body.archive()));
    }
}
