package cn.itence.geo.project;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

@Component
public class ProjectService {

    private final ProjectRepository projects;
    private final IdentityRepository identities;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public ProjectService(ProjectRepository projects, IdentityRepository identities,
                          ProjectAccessGuard guard, AuditRecorder audit) {
        this.projects = projects;
        this.identities = identities;
        this.guard = guard;
        this.audit = audit;
    }

    public record MemberInput(String memberId, ProjectRole role) {
    }

    public record ProjectResponse(String id, String tenantId, String name, String displayName,
                                  String status, Instant createdAt, Instant updatedAt,
                                  List<ProjectMemberView> members) {
    }

    public ProjectResponse create(AuthenticatedOperator operator, String name, String displayName,
                                  List<MemberInput> members) {
        requireAdmin(operator);
        validateMembers(operator.tenantId(), members);

        Instant now = Instant.now();
        ClientProject project = new ClientProject(UUID.randomUUID().toString(), operator.tenantId(),
                name, displayName, "ACTIVE", now, null);
        try {
            projects.insert(project);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同租户下已存在同名项目");
        }
        replaceMembers(project.id(), members);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "project.created", "project", project.id(), null,
                Map.of("name", name, "memberCount", members == null ? 0 : members.size())));
        return toResponse(project);
    }

    public List<ProjectResponse> list(AuthenticatedOperator operator) {
        List<ClientProject> visible = TenantRole.ADMIN.name().equals(operator.tenantRole())
                ? projects.listByTenant(operator.tenantId())
                : projects.listByMember(operator.memberId());
        return visible.stream().map(this::toResponse).collect(Collectors.toList());
    }

    public ProjectResponse get(AuthenticatedOperator operator, String projectId) {
        return toResponse(guard.requireViewable(operator, projectId));
    }

    public ProjectResponse patch(AuthenticatedOperator operator, String projectId,
                                 String name, String displayName, String status) {
        ClientProject current = guard.requireAdminProject(operator, projectId);
        String nextName = name != null ? name : current.name();
        String nextDisplayName = displayName != null ? displayName : current.displayName();
        String nextStatus = status != null ? status : current.status();
        ClientProject updated = new ClientProject(current.id(), current.tenantId(), nextName,
                nextDisplayName, nextStatus, current.createdAt(), Instant.now());
        try {
            projects.update(updated.id(), updated.name(), updated.displayName(), updated.status());
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同租户下已存在同名项目");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "ARCHIVED".equals(nextStatus) && !"ARCHIVED".equals(current.status())
                        ? "project.archived" : "project.updated",
                "project", projectId, null, Map.of("name", nextName, "status", nextStatus)));
        return toResponse(updated);
    }

    public ProjectResponse updateMembers(AuthenticatedOperator operator, String projectId,
                                         List<MemberInput> members) {
        guard.requireAdminProject(operator, projectId);
        validateMembers(operator.tenantId(), members);
        projects.deleteMembers(projectId);
        replaceMembers(projectId, members);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "project.members.updated", "project", projectId, null,
                Map.of("memberCount", members.size())));
        return toResponse(projects.findById(projectId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null)));
    }

    private void requireAdmin(AuthenticatedOperator operator) {
        if (!TenantRole.ADMIN.name().equals(operator.tenantRole())) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, null);
        }
    }

    private void validateMembers(String tenantId, List<MemberInput> members) {
        if (members == null) {
            return;
        }
        for (MemberInput input : members) {
            TenantMember member = identities.findById(input.memberId())
                    .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED,
                            "项目成员不存在: " + input.memberId()));
            if (!tenantId.equals(member.tenantId())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "项目成员不属于本租户: " + member.username());
            }
        }
    }

    private void replaceMembers(String projectId, List<MemberInput> members) {
        if (members == null) {
            return;
        }
        for (MemberInput input : members) {
            projects.insertMember(UUID.randomUUID().toString(), projectId, input.memberId(),
                    input.role().name());
        }
    }

    private ProjectResponse toResponse(ClientProject project) {
        return new ProjectResponse(project.id(), project.tenantId(), project.name(),
                project.displayName(), project.status(), project.createdAt(), project.updatedAt(),
                projects.listMembers(project.id()));
    }
}
