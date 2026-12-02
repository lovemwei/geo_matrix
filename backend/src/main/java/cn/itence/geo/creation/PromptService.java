package cn.itence.geo.creation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 提示词模板：系统模板只读、可复制为项目私有版本；每次修改追加版本，旧版本继续可查。
 */
@Component
public class PromptService {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final PromptRepository repository;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public PromptService(PromptRepository repository, ProjectAccessGuard guard, AuditRecorder audit) {
        this.repository = repository;
        this.guard = guard;
        this.audit = audit;
    }

    public record CreateCommand(String projectId, String name, String type, String channel, String description,
                                String body, List<String> variables) {
    }

    public record VersionCommand(String body, List<String> variables, String name, String description,
                                 String status) {
    }

    public record TemplateResponse(String id, String scope, String projectId, String name, String type,
                                   String channel, String description, int currentVersion, String status,
                                   Instant createdAt, Instant updatedAt, String body, List<String> variables) {
        static TemplateResponse of(PromptTemplate template) {
            return new TemplateResponse(template.id(), template.scope(), template.projectId(), template.name(),
                    template.type(), template.channel(), template.description(), template.currentVersion(),
                    template.status(), template.createdAt(), template.updatedAt(), template.body(),
                    template.variables());
        }
    }

    public record VersionResponse(int versionNo, String body, List<String> variables, String createdBy,
                                  Instant createdAt) {
    }

    public List<TemplateResponse> list(AuthenticatedOperator operator, String projectId, String type,
                                       String channel) {
        String normalizedType = type == null || type.isBlank() ? null : PromptValidation.type(type);
        String normalizedChannel = channel == null || channel.isBlank() ? null : PromptValidation.channel(channel);
        String visibleProject = null;
        if (projectId != null && !projectId.isBlank()) {
            ClientProject project = guard.requireViewable(operator, projectId);
            visibleProject = project.id();
        }
        return repository.listTemplates(visibleProject, normalizedType, normalizedChannel).stream()
                .map(TemplateResponse::of)
                .collect(Collectors.toList());
    }

    @Transactional
    public TemplateResponse create(AuthenticatedOperator operator, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String name = PromptValidation.name(command.name());
        String type = PromptValidation.type(command.type());
        String channel = PromptValidation.channel(command.channel());
        String body = PromptValidation.body(command.body());
        List<String> variables = PromptValidation.variables(command.variables());
        requireFreeName(project.id(), name);

        Instant now = Instant.now();
        PromptTemplate template = new PromptTemplate(UUID.randomUUID().toString(), "PROJECT", operator.tenantId(),
                project.id(), name, type, channel, trimToNull(command.description()), 1, "ACTIVE", now, now,
                body, variables);
        repository.insertTemplate(template);
        repository.insertVersion(UUID.randomUUID().toString(), template.id(), template.tenantId(),
                template.projectId(), 1, body, writeVariables(variables), operator.memberId(), now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "prompt.created",
                "prompt_template", template.id(), null, Map.of("projectId", project.id(), "name", name, "type", type)));
        return TemplateResponse.of(template);
    }

    @Transactional
    public TemplateResponse addVersion(AuthenticatedOperator operator, String templateId, VersionCommand command) {
        PromptTemplate template = requireVisible(operator, templateId);
        requireProjectWritable(template, operator);
        String body = PromptValidation.body(command.body());
        List<String> variables = command.variables() == null
                ? template.variables()
                : PromptValidation.variables(command.variables());
        String name = command.name() == null ? template.name() : PromptValidation.name(command.name());
        String description = command.description() == null ? template.description() : trimToNull(command.description());
        String status = command.status() == null ? template.status() : PromptValidation.status(command.status());
        int nextVersion = template.currentVersion() + 1;
        Instant now = Instant.now();
        repository.insertVersion(UUID.randomUUID().toString(), template.id(), template.tenantId(),
                template.projectId(), nextVersion, body, writeVariables(variables), operator.memberId(), now);
        repository.updateTemplate(template.id(), nextVersion, name, description, status, now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "prompt.version.created", "prompt_template", template.id(), null,
                Map.of("versionNo", nextVersion, "name", name)));
        return TemplateResponse.of(repository.findTemplate(template.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    /** 复制为项目模板：系统模板与同租户项目模板都可复制，复制后归属目标项目。 */
    @Transactional
    public TemplateResponse copy(AuthenticatedOperator operator, String templateId, String projectId,
                                 String newName) {
        PromptTemplate source = requireVisible(operator, templateId);
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        String name = newName == null || newName.isBlank()
                ? source.name() + "（副本）"
                : PromptValidation.name(newName);
        requireFreeName(project.id(), name);

        Instant now = Instant.now();
        PromptTemplate copy = new PromptTemplate(UUID.randomUUID().toString(), "PROJECT", operator.tenantId(),
                project.id(), name, source.type(), source.channel(), source.description(), 1, "ACTIVE", now, now,
                source.body(), source.variables());
        repository.insertTemplate(copy);
        repository.insertVersion(UUID.randomUUID().toString(), copy.id(), copy.tenantId(), copy.projectId(), 1,
                source.body(), writeVariables(source.variables()), operator.memberId(), now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "prompt.copied",
                "prompt_template", copy.id(), null,
                Map.of("sourceId", source.id(), "projectId", project.id(), "name", name)));
        return TemplateResponse.of(copy);
    }

    public List<VersionResponse> versions(AuthenticatedOperator operator, String templateId) {
        PromptTemplate template = requireVisible(operator, templateId);
        return repository.listVersions(template.id()).stream()
                .map(version -> new VersionResponse(version.versionNo(), version.body(),
                        readVariables(version.variablesJson()), version.createdBy(), version.createdAt()))
                .collect(Collectors.toList());
    }

    @Transactional
    public TemplateResponse archive(AuthenticatedOperator operator, String templateId, String status) {
        PromptTemplate template = requireVisible(operator, templateId);
        requireProjectWritable(template, operator);
        String normalized = PromptValidation.status(status);
        if (normalized == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "状态不能为空");
        }
        Instant now = Instant.now();
        repository.updateTemplate(template.id(), template.currentVersion(), template.name(),
                template.description(), normalized, now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "prompt.updated",
                "prompt_template", template.id(), null, Map.of("status", normalized)));
        return TemplateResponse.of(repository.findTemplate(template.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null)));
    }

    private void requireFreeName(String projectId, String name) {
        boolean exists = repository.listTemplates(projectId, null, null).stream()
                .anyMatch(template -> "PROJECT".equals(template.scope())
                        && projectId.equals(template.projectId()) && template.name().equals(name));
        if (exists) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目下已存在同名提示词模板");
        }
    }

    private void requireProjectWritable(PromptTemplate template, AuthenticatedOperator operator) {
        if ("SYSTEM".equals(template.scope())) {
            throw new BusinessException(ErrorCode.PERMISSION_DENIED, "系统模板只读，请先复制为项目模板",
                    "POST /prompt-templates/{id}/copy");
        }
        guard.requirePlanEditor(operator, template.projectId());
    }

    private PromptTemplate requireVisible(AuthenticatedOperator operator, String templateId) {
        PromptTemplate template = repository.findTemplate(templateId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if ("SYSTEM".equals(template.scope())) {
            return template;
        }
        if (!operator.tenantId().equals(template.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, template.projectId());
        return template;
    }

    static List<String> readVariables(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return JSON.readValue(json, new TypeReference<List<String>>() {
            });
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String writeVariables(List<String> variables) {
        try {
            return JSON.writeValueAsString(variables == null ? List.of() : variables);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
