package cn.itence.geo.creation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/** 文本资源与分组：手工录入、列表、归档；AI 产物由创作 Worker 写入同一张表。 */
@Component
public class TextResourceService {

    static final Set<String> KINDS = Set.of("TITLE", "TOPIC", "KEYWORD", "DESCRIPTION");

    private final TextResourceRepository repository;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public TextResourceService(TextResourceRepository repository, ProjectAccessGuard guard, AuditRecorder audit) {
        this.repository = repository;
        this.guard = guard;
        this.audit = audit;
    }

    public record ResourceResponse(String id, String projectId, String groupId, String kind, String category,
                                   String content, String source, String creationJobId, Integer outputNo,
                                   String status, Instant createdAt) {
    }

    public record GroupResponse(String id, String projectId, String kind, String name, Instant createdAt) {
    }

    public List<ResourceResponse> list(AuthenticatedOperator operator, String projectId, String kind,
                                       String category, String groupId, String source, String status) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalizedKind = kind == null || kind.isBlank() ? null : requireKind(kind);
        String normalizedCategory = normalizeCategory(category);
        String normalizedSource = source == null || source.isBlank() ? null : source.trim().toUpperCase();
        if (normalizedSource != null && !List.of("AI", "MANUAL").contains(normalizedSource)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "来源取值不受支持: " + source);
        }
        String normalizedStatus = status == null || status.isBlank() ? "ACTIVE" : status.trim().toUpperCase();
        return repository.list(operator.tenantId(), project.id(), normalizedKind, normalizedCategory, groupId,
                        normalizedSource, normalizedStatus).stream()
                .map(TextResourceService::toResponse)
                .collect(Collectors.toList());
    }

    /** 已有分类：筛选与归类下拉的数据来源。 */
    public List<String> listCategories(AuthenticatedOperator operator, String projectId, String kind) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalizedKind = kind == null || kind.isBlank() ? null : requireKind(kind);
        return repository.listCategories(operator.tenantId(), project.id(), normalizedKind);
    }

    @Transactional
    public ResourceResponse updateCategory(AuthenticatedOperator operator, String resourceId, String category) {
        TextResource resource = repository.findById(resourceId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!resource.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, resource.projectId());
        String normalized = normalizeCategory(category);
        repository.updateCategory(resource.id(), normalized);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "text.categorized",
                "text_resource", resource.id(), null, Map.of("kind", resource.kind(),
                        "category", normalized == null ? "" : normalized)));
        TextResource saved = new TextResource(resource.id(), resource.tenantId(), resource.projectId(),
                resource.groupId(), resource.kind(), normalized, resource.content(), resource.source(),
                resource.creationJobId(), resource.outputNo(), resource.status(), resource.createdBy(),
                resource.createdAt(), Instant.now());
        return toResponse(saved);
    }

    @Transactional
    public ResourceResponse createManual(AuthenticatedOperator operator, String projectId, String kind,
                                         String content, String groupId, String category) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        String normalizedKind = requireKind(kind);
        String normalizedCategory = normalizeCategory(category);
        String trimmed = requireContent(normalizedKind, content);
        String resolvedGroupId = null;
        if (groupId != null && !groupId.isBlank()) {
            ResourceGroup group = repository.findGroup(groupId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED, "分组不存在"));
            if (!group.projectId().equals(project.id()) || !group.kind().equals(normalizedKind)) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组不属于该项目或类型不匹配");
            }
            resolvedGroupId = group.id();
        }
        TextResource resource = new TextResource(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                resolvedGroupId, normalizedKind, normalizedCategory, trimmed, "MANUAL", null, null, "ACTIVE",
                operator.memberId(), Instant.now(), null);
        repository.insert(resource);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "text.created",
                "text_resource", resource.id(), null, Map.of("kind", normalizedKind, "length", trimmed.length(),
                        "category", normalizedCategory == null ? "" : normalizedCategory)));
        return toResponse(resource);
    }

    @Transactional
    public ResourceResponse archive(AuthenticatedOperator operator, String resourceId) {
        TextResource resource = repository.findById(resourceId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!resource.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, resource.projectId());
        repository.archive(resourceId);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "text.archived",
                "text_resource", resourceId, null, Map.of("kind", resource.kind())));
        return new ResourceResponse(resource.id(), resource.projectId(), resource.groupId(), resource.kind(),
                resource.category(), resource.content(), resource.source(), resource.creationJobId(),
                resource.outputNo(), "ARCHIVED", resource.createdAt());
    }

    public List<GroupResponse> listGroups(AuthenticatedOperator operator, String projectId, String kind) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalized = kind == null || kind.isBlank() ? null : requireKind(kind);
        return repository.listGroups(operator.tenantId(), project.id(), normalized).stream()
                .map(group -> new GroupResponse(group.id(), group.projectId(), group.kind(), group.name(),
                        group.createdAt()))
                .collect(Collectors.toList());
    }

    @Transactional
    public GroupResponse createGroup(AuthenticatedOperator operator, String projectId, String kind, String name) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        String normalized = requireKind(kind);
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组名称需为 1～64 个字符");
        }
        ResourceGroup group = new ResourceGroup(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                normalized, trimmed, Instant.now());
        try {
            repository.insertGroup(group);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目同类型下已存在同名分组");
        }
        return new GroupResponse(group.id(), group.projectId(), group.kind(), group.name(), group.createdAt());
    }

    /** 供创作 Worker 复用：按名称取分组，不存在则创建。 */
    @Transactional
    public String ensureGroup(String tenantId, String projectId, String kind, String name) {
        return repository.findGroupByName(projectId, kind, name)
                .map(ResourceGroup::id)
                .orElseGet(() -> {
                    ResourceGroup group = new ResourceGroup(UUID.randomUUID().toString(), tenantId, projectId,
                            kind, name, Instant.now());
                    try {
                        repository.insertGroup(group);
                        return group.id();
                    } catch (DuplicateKeyException duplicate) {
                        return repository.findGroupByName(projectId, kind, name)
                                .map(ResourceGroup::id).orElseThrow(() -> duplicate);
                    }
                });
    }

    static String requireKind(String kind) {
        if (kind == null || kind.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "资源类型不能为空");
        }
        String normalized = kind.trim().toUpperCase();
        if (!KINDS.contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "资源类型不受支持: " + kind + "，可选 TITLE/TOPIC/KEYWORD/DESCRIPTION");
        }
        return normalized;
    }

    static String requireContent(String kind, String content) {
        if (content == null || content.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "内容不能为空");
        }
        String trimmed = content.trim();
        int max = switch (kind) {
            case "TITLE" -> 120;
            case "TOPIC", "KEYWORD" -> 40;
            default -> 4000;
        };
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "内容最长 " + max + " 个字符");
        }
        return trimmed;
    }

    /** 分类可留空；空串归一为 null，避免出现「有分类但内容为空」的筛选项。 */
    static String normalizeCategory(String category) {
        if (category == null) {
            return null;
        }
        String trimmed = category.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分类最长 64 个字符");
        }
        return trimmed;
    }

    private static ResourceResponse toResponse(TextResource resource) {
        return new ResourceResponse(resource.id(), resource.projectId(), resource.groupId(), resource.kind(),
                resource.category(), resource.content(), resource.source(), resource.creationJobId(),
                resource.outputNo(), resource.status(), resource.createdAt());
    }
}
