package cn.itence.geo.publishing;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;
import cn.itence.geo.project.TenantRole;

/**
 * 计划草稿：创建、按版本修改、查询与历史版本。
 * 每次修改递增 revision 并写入不可变快照，供后续预览、确认与历史重现引用。
 */
@Component
public class PublishPlanService {

    private final PublishPlanRepository plans;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;
    private final ObjectMapper objectMapper;

    public PublishPlanService(PublishPlanRepository plans, ProjectAccessGuard guard,
                              AuditRecorder audit, ObjectMapper objectMapper) {
        this.plans = plans;
        this.guard = guard;
        this.audit = audit;
        this.objectMapper = objectMapper;
    }

    public record CreateCommand(String name, String purpose, String contentType, String mode,
                                String timezone, PlanSchedule schedule, PlanSelection selection) {
    }

    public record UpdateCommand(int planRevision, String name, String purpose, String contentType,
                                String mode, String timezone, PlanSchedule schedule,
                                PlanSelection selection) {
    }

    public record PlanResponse(String id, String projectId, String name, String purpose, String contentType,
                               String mode, String timezone, String status, int revision,
                               PlanSchedule schedule, PlanSelection selection,
                               String createdBy, Instant createdAt, Instant updatedAt) {
    }

    public record VersionResponse(int revision, JsonNode snapshot, String createdBy, Instant createdAt) {
    }

    @Transactional
    public PlanResponse create(AuthenticatedOperator operator, String projectId, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        String tenantTimezone = plans.findTenantTimezone(operator.tenantId())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, null));
        String name = PlanValidation.requireName(command.name());
        String purpose = PlanValidation.requireChoice(command.purpose(), PlanValidation.PURPOSES,
                "计划用途", "PRODUCTION");
        String contentType = PlanValidation.requireChoice(command.contentType(), PlanValidation.CONTENT_TYPES,
                "内容类型", "IMAGE_POST");
        String mode = PlanValidation.requireChoice(command.mode(), PlanValidation.MODES, "执行方式", "MANUAL");
        String timezone = command.timezone() == null || command.timezone().isBlank()
                ? tenantTimezone
                : PlanValidation.requireTimezone(command.timezone());
        PlanSchedule schedule = PlanValidation.normalizeSchedule(command.schedule());
        PlanSelection selection = PlanValidation.normalizeSelection(contentType, purpose, command.selection());

        Instant now = Instant.now();
        PublishPlan plan = new PublishPlan(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                name, purpose, contentType, mode, timezone, "DRAFT", 1,
                toJson(schedule), toJson(selection), operator.memberId(), now, now);
        plans.insert(plan);
        plans.insertVersion(UUID.randomUUID().toString(), plan.id(), plan.tenantId(), plan.projectId(),
                1, snapshot(plan, schedule, selection, now), operator.memberId(), now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "plan.created",
                "publish_plan", plan.id(), null,
                Map.of("projectId", project.id(), "name", name, "purpose", purpose, "revision", 1)));
        return toResponse(plan, schedule, selection);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PlanResponse update(AuthenticatedOperator operator, String planId, UpdateCommand command) {
        PublishPlan current = requirePlan(operator, planId);
        guard.requirePlanEditor(operator, current.projectId());
        if (!"DRAFT".equals(current.status())) {
            throw new BusinessException(ErrorCode.PLAN_NOT_EDITABLE, "计划状态为 " + current.status());
        }
        if (current.revision() != command.planRevision()) {
            throw stale(current.revision());
        }

        String name = command.name() == null ? current.name() : PlanValidation.requireName(command.name());
        String purpose = command.purpose() == null
                ? current.purpose()
                : PlanValidation.requireChoice(command.purpose(), PlanValidation.PURPOSES, "计划用途", null);
        String contentType = command.contentType() == null
                ? current.contentType()
                : PlanValidation.requireChoice(command.contentType(), PlanValidation.CONTENT_TYPES, "内容类型", null);
        String mode = command.mode() == null
                ? current.mode()
                : PlanValidation.requireChoice(command.mode(), PlanValidation.MODES, "执行方式", null);
        String timezone = command.timezone() == null || command.timezone().isBlank()
                ? current.timezone()
                : PlanValidation.requireTimezone(command.timezone());
        PlanSchedule schedule = command.schedule() == null
                ? readSchedule(current.scheduleJson())
                : PlanValidation.normalizeSchedule(command.schedule());
        PlanSelection selection = command.selection() == null
                ? readSelection(current.selectionJson())
                : PlanValidation.normalizeSelection(contentType, purpose, command.selection());
        selection = PlanValidation.normalizeSelection(contentType, purpose, selection);

        Instant now = Instant.now();
        int nextRevision = current.revision() + 1;
        PublishPlan updated = new PublishPlan(current.id(), current.tenantId(), current.projectId(), name,
                purpose, contentType, mode, timezone, current.status(), nextRevision,
                toJson(schedule), toJson(selection), current.createdBy(), current.createdAt(), now);
        int rows = plans.updateDraft(updated, command.planRevision());
        if (rows == 0) {
            PublishPlan latest = requirePlan(operator, planId);
            if (!"DRAFT".equals(latest.status())) {
                throw new BusinessException(ErrorCode.PLAN_NOT_EDITABLE, "计划状态为 " + latest.status());
            }
            throw stale(latest.revision());
        }
        plans.insertVersion(UUID.randomUUID().toString(), updated.id(), updated.tenantId(),
                updated.projectId(), nextRevision, snapshot(updated, schedule, selection, now),
                operator.memberId(), now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "plan.updated",
                "publish_plan", planId, null,
                Map.of("fromRevision", command.planRevision(), "toRevision", nextRevision, "name", name)));
        return toResponse(updated, schedule, selection);
    }

    public List<PlanResponse> list(AuthenticatedOperator operator, String projectId, String status) {
        String normalizedStatus = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        List<PublishPlan> rows;
        if (projectId != null && !projectId.isBlank()) {
            ClientProject project = guard.requireViewable(operator, projectId);
            rows = plans.listByProject(operator.tenantId(), project.id(), normalizedStatus);
        } else {
            rows = plans.listVisible(operator.tenantId(), operator.memberId(),
                    TenantRole.ADMIN.name().equals(operator.tenantRole()), normalizedStatus);
        }
        return rows.stream().map(this::toResponse).collect(Collectors.toList());
    }

    public PlanResponse get(AuthenticatedOperator operator, String planId) {
        return toResponse(requirePlan(operator, planId));
    }

    public List<VersionResponse> versions(AuthenticatedOperator operator, String planId) {
        requirePlan(operator, planId);
        return plans.listVersions(planId).stream()
                .map(version -> new VersionResponse(version.revision(), readTree(version.snapshot()),
                        version.createdBy(), version.createdAt()))
                .collect(Collectors.toList());
    }

    private PublishPlan requirePlan(AuthenticatedOperator operator, String planId) {
        PublishPlan plan = plans.findById(planId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!plan.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        // 计划可见性跟随所属项目：非项目成员与跨租户一律 404，不泄露计划存在性
        guard.requireViewable(operator, plan.projectId());
        return plan;
    }

    private BusinessException stale(int latestRevision) {
        return new BusinessException(ErrorCode.PLAN_REVISION_STALE,
                "计划草稿当前版本为 " + latestRevision, "重新读取计划后再提交修改");
    }

    private String snapshot(PublishPlan plan, PlanSchedule schedule, PlanSelection selection, Instant at) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("planId", plan.id());
        snapshot.put("projectId", plan.projectId());
        snapshot.put("name", plan.name());
        snapshot.put("purpose", plan.purpose());
        snapshot.put("contentType", plan.contentType());
        snapshot.put("mode", plan.mode());
        snapshot.put("timezone", plan.timezone());
        snapshot.put("status", plan.status());
        snapshot.put("revision", plan.revision());
        snapshot.put("schedule", objectMapper.convertValue(schedule, Map.class));
        snapshot.put("selection", objectMapper.convertValue(selection, Map.class));
        snapshot.put("createdBy", plan.createdBy());
        snapshot.put("savedAt", at.toString());
        return toJson(snapshot);
    }

    private PlanResponse toResponse(PublishPlan plan) {
        return toResponse(plan, readSchedule(plan.scheduleJson()), readSelection(plan.selectionJson()));
    }

    private PlanResponse toResponse(PublishPlan plan, PlanSchedule schedule, PlanSelection selection) {
        return new PlanResponse(plan.id(), plan.projectId(), plan.name(), plan.purpose(), plan.contentType(),
                plan.mode(), plan.timezone(), plan.status(), plan.revision(), schedule, selection,
                plan.createdBy(), plan.createdAt(), plan.updatedAt());
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private JsonNode readTree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private PlanSchedule readSchedule(String json) {
        try {
            return objectMapper.readValue(json, PlanSchedule.class);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private PlanSelection readSelection(String json) {
        try {
            return objectMapper.readValue(json, PlanSelection.class);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }
}
