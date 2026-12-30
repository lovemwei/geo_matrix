package cn.itence.geo.agent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.creation.KnowledgeBase;
import cn.itence.geo.creation.KnowledgeRepository;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 智能体中心（复刻方案「提示词与智能体」）：按分类与名称维护目录，绑定常用知识库。
 * 本轮只做目录与系统提示词；聊天能力等模型权限与可用模型确认后再开，避免先给一个空壳对话框。
 */
@Component
public class AgentService {

    private static final int MAX_KNOWLEDGE_BASES = 5;

    private final AgentRepository agents;
    private final KnowledgeRepository knowledge;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public AgentService(AgentRepository agents, KnowledgeRepository knowledge, ProjectAccessGuard guard,
                        AuditRecorder audit) {
        this.agents = agents;
        this.knowledge = knowledge;
        this.guard = guard;
        this.audit = audit;
    }

    public record AgentResponse(String id, String projectId, String name, String category, String description,
                                String systemPrompt, List<String> knowledgeBaseIds, String status,
                                Instant createdAt, Instant updatedAt) {
    }

    public record CreateCommand(String projectId, String name, String category, String description,
                                String systemPrompt, List<String> knowledgeBaseIds) {
    }

    public record UpdateCommand(String name, String category, String description, String systemPrompt,
                                List<String> knowledgeBaseIds, Boolean archive) {
    }

    @Transactional
    public AgentResponse create(AuthenticatedOperator operator, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String name = requireName(command.name());
        String category = requireCategory(command.category());
        String description = optional(command.description(), 500, "描述");
        String prompt = requirePrompt(command.systemPrompt());
        List<String> bases = resolveKnowledgeBases(operator, project, command.knowledgeBaseIds());
        Instant now = Instant.now();
        AgentDefinition agent = new AgentDefinition(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                name, category, description, prompt, join(bases), "ACTIVE", operator.memberId(), now, now);
        try {
            agents.insert(agent);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目下已存在同名智能体");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "agent.created",
                "agent_definition", agent.id(), null, Map.of("category", category, "bases", bases.size())));
        return toResponse(agent);
    }

    public List<AgentResponse> list(AuthenticatedOperator operator, String projectId, String category, String keyword,
                                    String status) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalizedCategory = blankToNull(category);
        String normalizedKeyword = blankToNull(keyword);
        String normalizedStatus = status == null || status.isBlank() ? "ACTIVE" : requireStatus(status);
        return agents.list(operator.tenantId(), project.id(), normalizedCategory, normalizedKeyword, normalizedStatus)
                .stream().map(AgentService::toResponse).toList();
    }

    public List<String> listCategories(AuthenticatedOperator operator, String projectId) {
        ClientProject project = guard.requireViewable(operator, projectId);
        return agents.listCategories(operator.tenantId(), project.id());
    }

    public AgentResponse get(AuthenticatedOperator operator, String agentId) {
        return toResponse(requireVisible(operator, agentId));
    }

    @Transactional
    public AgentResponse update(AuthenticatedOperator operator, String agentId, UpdateCommand command) {
        AgentDefinition existing = requireVisible(operator, agentId);
        ClientProject project = guard.requirePlanEditor(operator, existing.projectId());
        String name = command.name() == null ? existing.name() : requireName(command.name());
        String category = command.category() == null ? existing.category() : requireCategory(command.category());
        String description = command.description() == null ? existing.description()
                : optional(command.description(), 500, "描述");
        String prompt = command.systemPrompt() == null ? existing.systemPrompt()
                : requirePrompt(command.systemPrompt());
        List<String> bases = command.knowledgeBaseIds() == null ? existing.knowledgeBaseIdList()
                : resolveKnowledgeBases(operator, project, command.knowledgeBaseIds());
        String status = command.archive() == null ? existing.status()
                : (command.archive() ? "ARCHIVED" : "ACTIVE");
        AgentDefinition updated = new AgentDefinition(existing.id(), existing.tenantId(), existing.projectId(),
                name, category, description, prompt, join(bases), status, existing.createdBy(),
                existing.createdAt(), Instant.now());
        try {
            agents.update(updated);
        } catch (DuplicateKeyException duplicate) {
            throw new BusinessException(ErrorCode.CONFLICT, "同项目下已存在同名智能体");
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "agent.updated",
                "agent_definition", agentId, null, Map.of("status", status, "category", category)));
        return toResponse(updated);
    }

    private AgentDefinition requireVisible(AuthenticatedOperator operator, String agentId) {
        AgentDefinition agent = agents.find(agentId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!agent.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, agent.projectId());
        return agent;
    }

    /** 关联知识库必须是同项目的 ACTIVE 库，最多 5 个。 */
    private List<String> resolveKnowledgeBases(AuthenticatedOperator operator, ClientProject project,
                                               List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<String> cleaned = ids.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if (cleaned.size() > MAX_KNOWLEDGE_BASES) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "最多关联 " + MAX_KNOWLEDGE_BASES + " 个知识库");
        }
        List<KnowledgeBase> available = knowledge.listBases(operator.tenantId(), project.id(), "ACTIVE");
        List<String> resolved = new ArrayList<>();
        for (String id : cleaned) {
            boolean matched = available.stream().anyMatch(base -> base.id().equals(id));
            if (!matched) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "知识库不存在或不可访问");
            }
            resolved.add(id);
        }
        return resolved;
    }

    private static AgentResponse toResponse(AgentDefinition agent) {
        return new AgentResponse(agent.id(), agent.projectId(), agent.name(), agent.category(), agent.description(),
                agent.systemPrompt(), agent.knowledgeBaseIdList(), agent.status(), agent.createdAt(),
                agent.updatedAt());
    }

    private static String requireName(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "智能体名称需为 1～64 个字符");
        }
        return trimmed;
    }

    private static String requireCategory(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分类需为 1～64 个字符");
        }
        return trimmed;
    }

    private static String requirePrompt(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 2000) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "系统提示词需为 1～2000 个字符");
        }
        return trimmed;
    }

    private static String optional(String value, int max, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "最长 " + max + " 个字符");
        }
        return trimmed;
    }

    private static String requireStatus(String value) {
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        if (!List.of("ACTIVE", "ARCHIVED").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "状态取值不受支持: " + value);
        }
        return normalized;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String join(List<String> ids) {
        return ids == null || ids.isEmpty() ? null : String.join(",", ids);
    }
}
