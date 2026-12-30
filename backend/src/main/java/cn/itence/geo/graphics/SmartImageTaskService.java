package cn.itence.geo.graphics;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.creation.GrainProperties;
import cn.itence.geo.creation.GrainService;
import cn.itence.geo.creation.KnowledgeBase;
import cn.itence.geo.creation.KnowledgeRepository;
import cn.itence.geo.creation.TextResource;
import cn.itence.geo.creation.TextResourceRepository;
import cn.itence.geo.media.MediaGroup;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 智能制图（设计文档 §7、R08）：按标题分类取标题，用文本模型补 GEO 短文，再套版本化模板出图。
 * 提交时冻结标题列表与模板；短文按 DESCRIPTION 单价预占算粒，模板渲染是本机合成不计算粒。
 */
@Component
public class SmartImageTaskService {

    private static final int MAX_COUNT = 10;
    private static final int MIN_ARTICLE = 100;
    private static final int MAX_ARTICLE = 600;

    private final SmartImageTaskRepository tasks;
    private final ImageTemplateRepository templates;
    private final TextResourceRepository texts;
    private final KnowledgeRepository knowledge;
    private final MediaRepository media;
    private final GrainService grain;
    private final GrainProperties prices;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public SmartImageTaskService(SmartImageTaskRepository tasks, ImageTemplateRepository templates,
                                 TextResourceRepository texts, KnowledgeRepository knowledge, MediaRepository media,
                                 GrainService grain, GrainProperties prices, ProjectAccessGuard guard,
                                 AuditRecorder audit) {
        this.tasks = tasks;
        this.templates = templates;
        this.texts = texts;
        this.knowledge = knowledge;
        this.media = media;
        this.grain = grain;
        this.prices = prices;
        this.guard = guard;
        this.audit = audit;
    }

    public record CreateCommand(String projectId, String titleCategory, String templateId, String knowledgeBaseId,
                                Integer articleLength, Integer count, String groupId) {
    }

    public record OutputView(String assetId, String originalName, Integer width, Integer height, int outputNo) {
    }

    public record DescriptionView(String id, String content) {
    }

    public record TaskResponse(String id, String projectId, String titleCategory, List<String> titles,
                               String knowledgeBaseId, String templateId, int articleLength, int count,
                               String groupId, String status, int succeededCount, long estimatedGrain,
                               long reservedGrain, long settledGrain, Instant createdAt, Instant updatedAt,
                               List<DescriptionView> descriptions, List<OutputView> outputs) {
    }

    @Transactional
    public TaskResponse create(AuthenticatedOperator operator, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String category = requireCategory(command.titleCategory());
        ImageTemplate template = templates.find(command.templateId())
                .filter(row -> operator.tenantId().equals(row.tenantId()) && project.id().equals(row.projectId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "模板不存在或不可访问"));
        if (!"ACTIVE".equals(template.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "模板已归档，无法用于智能制图");
        }
        int count = requireCount(command.count());
        int articleLength = requireArticleLength(command.articleLength());
        String knowledgeBaseId = resolveKnowledgeBase(operator, project, command.knowledgeBaseId());
        String groupId = resolveGroup(operator, project, command.groupId());
        List<String> titles = texts.pickTitles(operator.tenantId(), project.id(), category, count).stream()
                .map(TextResource::content).toList();
        if (titles.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "分类「" + category + "」下没有可用标题",
                    "先在「标题」页录入并归类，或换一个分类");
        }
        long unit = prices.priceOf("DESCRIPTION");
        long estimated = unit * titles.size();
        String taskId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        grain.reserve(operator.tenantId(), "sit:" + taskId + ":reserve", estimated,
                "smart_image_task", taskId);
        tasks.insert(new SmartImageTask(taskId, operator.tenantId(), project.id(), category, titles, knowledgeBaseId,
                template.id(), articleLength, titles.size(), groupId, "PENDING", 0, estimated, estimated, 0, 0,
                now, null, null, operator.memberId(), now, now));
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "image.smart.created",
                "smart_image_task", taskId, null, Map.of("category", category, "count", titles.size(),
                        "templateId", template.id(), "articleLength", articleLength)));
        return response(tasks.find(taskId).orElseThrow());
    }

    public List<TaskResponse> list(AuthenticatedOperator operator, String projectId, Integer limit) {
        ClientProject project = guard.requireViewable(operator, projectId);
        int size = limit == null ? 20 : Math.min(Math.max(limit, 1), 100);
        return tasks.list(operator.tenantId(), project.id(), size).stream()
                .map(task -> response(task, false)).toList();
    }

    public TaskResponse get(AuthenticatedOperator operator, String taskId) {
        return response(requireVisible(operator, taskId));
    }

    /** 补跑：只为缺失的序号重新预占短文算粒，已入库的短文与成品不会重复生成。 */
    @Transactional
    public TaskResponse retry(AuthenticatedOperator operator, String taskId) {
        SmartImageTask task = requireWritable(operator, taskId);
        if ("RUNNING".equals(task.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "任务正在执行，请稍后再试");
        }
        if ("PENDING".equals(task.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "任务已在队列中，无需重复提交");
        }
        // 补跑看成品：短文全部入库但渲染失败时仍要能重试，否则任务永远停在 PARTIAL
        int images = media.listGeneratedByJob(task.id()).size();
        if (images >= task.titles().size()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "本批成品已全部出图");
        }
        int missingTexts = task.titles().size() - texts.listByCreationJob(task.id()).size();
        long amount = prices.priceOf("DESCRIPTION") * Math.max(0, missingTexts);
        // 只为缺失的短文重新预占；只补图片时 amount 为 0，reserve 直接返回
        grain.reserve(task.tenantId(), "sit:" + task.id() + ":retry:" + (task.attempts() + 1), amount,
                "smart_image_task", task.id());
        tasks.requeue(task.id());
        audit.record(new AuditRecorder.AuditEntry(task.tenantId(), operator.memberId(), "image.smart.retried",
                "smart_image_task", task.id(), null, Map.of("missingTexts", missingTexts,
                        "imageDone", images, "reserved", amount)));
        return response(tasks.find(task.id()).orElse(task));
    }

    private TaskResponse response(SmartImageTask task) {
        return response(task, true);
    }

    private TaskResponse response(SmartImageTask task, boolean withDetails) {
        List<DescriptionView> descriptions = withDetails
                ? texts.listByCreationJob(task.id()).stream()
                        .map(row -> new DescriptionView(row.id(), row.content())).toList()
                : List.of();
        List<OutputView> outputs = withDetails
                ? media.listGeneratedByJob(task.id()).stream()
                        .map(row -> new OutputView(row.id(), row.originalName(), row.width(), row.height(),
                                row.outputNo()))
                        .toList()
                : List.of();
        return new TaskResponse(task.id(), task.projectId(), task.titleCategory(), task.titles(),
                task.knowledgeBaseId(), task.templateId(), task.articleLength(), task.imageCount(), task.groupId(),
                task.status(), task.succeededCount(), task.estimatedGrain(), task.reservedGrain(),
                task.settledGrain(), task.createdAt(), task.updatedAt(), descriptions, outputs);
    }

    private SmartImageTask requireVisible(AuthenticatedOperator operator, String taskId) {
        SmartImageTask task = tasks.find(taskId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!task.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, task.projectId());
        return task;
    }

    private SmartImageTask requireWritable(AuthenticatedOperator operator, String taskId) {
        SmartImageTask task = requireVisible(operator, taskId);
        guard.requirePlanEditor(operator, task.projectId());
        return task;
    }

    private String resolveKnowledgeBase(AuthenticatedOperator operator, ClientProject project, String baseId) {
        List<KnowledgeBase> bases = knowledge.listBases(operator.tenantId(), project.id(), "ACTIVE");
        if (baseId != null && !baseId.isBlank()) {
            return bases.stream().filter(base -> base.id().equals(baseId.trim())).findFirst()
                    .map(KnowledgeBase::id)
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE,
                            "知识库不存在或不可访问"));
        }
        // 未指定时用项目默认库；没有默认库就按无品牌渲染
        return bases.stream().filter(KnowledgeBase::isDefault).findFirst().map(KnowledgeBase::id).orElse(null);
    }

    private String resolveGroup(AuthenticatedOperator operator, ClientProject project, String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return null;
        }
        MediaGroup group = media.findGroup(groupId.trim())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!group.tenantId().equals(operator.tenantId()) || !group.projectId().equals(project.id())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "分组不属于该项目");
        }
        return group.id();
    }

    static String requireCategory(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "标题分类需为 1～64 个字符");
        }
        return trimmed;
    }

    private int requireCount(Integer value) {
        int count = value == null ? 1 : value;
        if (count < 1 || count > MAX_COUNT) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "单批张数需在 1～" + MAX_COUNT + " 之间");
        }
        return count;
    }

    private int requireArticleLength(Integer value) {
        int length = value == null ? 200 : value;
        if (length < MIN_ARTICLE || length > MAX_ARTICLE) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "短文长度需在 " + MIN_ARTICLE + "～" + MAX_ARTICLE + " 字之间");
        }
        return length;
    }
}
