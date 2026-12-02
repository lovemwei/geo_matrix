package cn.itence.geo.creation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 企业知识库：保存即产生新版本，历史任务读取当时版本；项目内至多一个默认库。
 */
@Component
public class KnowledgeService {

    private final KnowledgeRepository repository;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;
    private final ObjectMapper objectMapper;

    public KnowledgeService(KnowledgeRepository repository, ProjectAccessGuard guard,
                            AuditRecorder audit, ObjectMapper objectMapper) {
        this.repository = repository;
        this.guard = guard;
        this.audit = audit;
        this.objectMapper = objectMapper;
    }

    public record CreateCommand(String name, Boolean isDefault, KnowledgeSnapshot fields) {
    }

    public record VersionCommand(KnowledgeSnapshot fields, Boolean isDefault, String status) {
    }

    public record BaseResponse(String id, String projectId, String name, boolean isDefault, int currentVersion,
                               String status, Instant createdAt, Instant updatedAt, KnowledgeSnapshot latest) {
    }

    public record VersionResponse(int versionNo, KnowledgeSnapshot snapshot, String createdBy, Instant createdAt) {
    }

    @Transactional
    public BaseResponse create(AuthenticatedOperator operator, String projectId, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        String name = KnowledgeValidation.name(command.name());
        KnowledgeSnapshot snapshot = KnowledgeValidation.snapshot(command.fields());
        boolean isDefault = Boolean.TRUE.equals(command.isDefault());
        if (isDefault) {
            repository.clearDefault(project.id());
        }
        Instant now = Instant.now();
        KnowledgeBase base = new KnowledgeBase(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                name, isDefault, 1, "ACTIVE", operator.memberId(), now, now);
        try {
            repository.insertBase(base);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目下已存在同名知识库，或已有默认库");
        }
        repository.insertVersion(UUID.randomUUID().toString(), base.id(), base.tenantId(), base.projectId(), 1,
                toJson(snapshot), operator.memberId(), now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "knowledge.created",
                "knowledge_base", base.id(), null, Map.of("projectId", project.id(), "name", name, "isDefault", isDefault)));
        return new BaseResponse(base.id(), base.projectId(), base.name(), base.isDefault(), 1, base.status(),
                base.createdAt(), base.updatedAt(), snapshot);
    }

    @Transactional
    public BaseResponse addVersion(AuthenticatedOperator operator, String baseId, VersionCommand command) {
        KnowledgeBase base = requireEditable(operator, baseId);
        KnowledgeSnapshot latest = latestSnapshot(base);
        KnowledgeSnapshot merged = KnowledgeValidation.merge(latest, KnowledgeValidation.snapshot(command.fields()));
        String status = command.status() == null ? base.status() : KnowledgeValidation.status(command.status());
        boolean isDefault = command.isDefault() == null ? base.isDefault() : command.isDefault();
        if (isDefault && !base.isDefault()) {
            repository.clearDefault(base.projectId());
        }
        int nextVersion = base.currentVersion() + 1;
        Instant now = Instant.now();
        try {
            repository.insertVersion(UUID.randomUUID().toString(), base.id(), base.tenantId(), base.projectId(),
                    nextVersion, toJson(merged), operator.memberId(), now);
            repository.updateBase(base.id(), nextVersion, isDefault, status, now);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "版本写入冲突，请重试");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "knowledge.version.created",
                "knowledge_base", base.id(), null, Map.of("versionNo", nextVersion, "isDefault", isDefault)));
        return new BaseResponse(base.id(), base.projectId(), base.name(), isDefault, nextVersion, status, base.createdAt(), now, merged);
    }

    public List<BaseResponse> list(AuthenticatedOperator operator, String projectId, String status) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalized = status == null || status.isBlank() ? null : KnowledgeValidation.status(status);
        return repository.listBases(operator.tenantId(), project.id(), normalized).stream()
                .map(base -> new BaseResponse(base.id(), base.projectId(), base.name(), base.isDefault(),
                        base.currentVersion(), base.status(), base.createdAt(), base.updatedAt(), latestSnapshot(base)))
                .collect(Collectors.toList());
    }

    public BaseResponse get(AuthenticatedOperator operator, String baseId) {
        KnowledgeBase base = requireVisible(operator, baseId);
        return new BaseResponse(base.id(), base.projectId(), base.name(), base.isDefault(), base.currentVersion(),
                base.status(), base.createdAt(), base.updatedAt(), latestSnapshot(base));
    }

    public List<VersionResponse> versions(AuthenticatedOperator operator, String baseId) {
        KnowledgeBase base = requireVisible(operator, baseId);
        return repository.listVersions(base.id()).stream()
                .map(version -> new VersionResponse(version.versionNo(), readSnapshot(version.snapshotJson()),
                        version.createdBy(), version.createdAt()))
                .collect(Collectors.toList());
    }

    @Transactional
    public BaseResponse setDefault(AuthenticatedOperator operator, String baseId, boolean isDefault, String status) {
        KnowledgeBase base = requireEditable(operator, baseId);
        String normalizedStatus = status == null ? base.status() : KnowledgeValidation.status(status);
        if (isDefault && !base.isDefault()) {
            repository.clearDefault(base.projectId());
        }
        Instant now = Instant.now();
        try {
            repository.updateBase(base.id(), base.currentVersion(), isDefault, normalizedStatus, now);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "项目内已有其他默认知识库");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "knowledge.updated",
                "knowledge_base", base.id(), null, Map.of("isDefault", isDefault, "status", normalizedStatus)));
        return new BaseResponse(base.id(), base.projectId(), base.name(), isDefault, base.currentVersion(),
                normalizedStatus, base.createdAt(), now, latestSnapshot(base));
    }

    private KnowledgeBase requireVisible(AuthenticatedOperator operator, String baseId) {
        KnowledgeBase base = repository.findBase(baseId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!base.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, base.projectId());
        return base;
    }

    private KnowledgeBase requireEditable(AuthenticatedOperator operator, String baseId) {
        KnowledgeBase base = requireVisible(operator, baseId);
        guard.requirePlanEditor(operator, base.projectId());
        return base;
    }

    private KnowledgeSnapshot latestSnapshot(KnowledgeBase base) {
        return repository.findVersion(base.id(), base.currentVersion())
                .map(version -> readSnapshot(version.snapshotJson()))
                .orElse(new KnowledgeSnapshot(null, null, null, null, null, null, null, null));
    }

    private String toJson(KnowledgeSnapshot snapshot) {
        try {
            return objectMapper.writeValueAsString(snapshot);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private KnowledgeSnapshot readSnapshot(String json) {
        try {
            return objectMapper.readValue(json, KnowledgeSnapshot.class);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }
}
