package cn.itence.geo.project;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.auth.OperatorResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/projects")
public class ProjectController {

    private final ProjectService service;
    private final OperatorResolver operators;

    public ProjectController(ProjectService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateProjectRequest(
            @NotBlank @Size(max = 128) String name,
            @Size(max = 128) String displayName,
            List<ProjectService.MemberInput> members) {
    }

    public record PatchProjectRequest(
            @Size(max = 128) String name,
            @Size(max = 128) String displayName,
            @Pattern(regexp = "^(ACTIVE|ARCHIVED)$") String status) {
    }

    public record UpdateMembersRequest(@Valid List<ProjectService.MemberInput> members) {
    }

    @PostMapping
    public ResponseEntity<ProjectService.ProjectResponse> create(@Valid @RequestBody CreateProjectRequest request,
                                                                 HttpServletRequest httpRequest) {
        ProjectService.ProjectResponse created = service.create(operators.require(httpRequest),
                request.name(), request.displayName(), request.members());
        return ResponseEntity.status(201).body(created);
    }

    @GetMapping
    public List<ProjectService.ProjectResponse> list(HttpServletRequest request) {
        return service.list(operators.require(request));
    }

    @GetMapping("/{id}")
    public ProjectService.ProjectResponse get(@PathVariable String id, HttpServletRequest request) {
        return service.get(operators.require(request), id);
    }

    @PatchMapping("/{id}")
    public ProjectService.ProjectResponse patch(@PathVariable String id,
                                                @Valid @RequestBody PatchProjectRequest request,
                                                HttpServletRequest httpRequest) {
        return service.patch(operators.require(httpRequest), id,
                request.name(), request.displayName(), request.status());
    }

    @PutMapping("/{id}/members")
    public ProjectService.ProjectResponse updateMembers(@PathVariable String id,
                                                        @Valid @RequestBody UpdateMembersRequest request,
                                                        HttpServletRequest httpRequest) {
        return service.updateMembers(operators.require(httpRequest), id, request.members());
    }
}
