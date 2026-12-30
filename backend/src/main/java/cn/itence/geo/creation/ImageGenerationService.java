package cn.itence.geo.creation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.media.MediaAsset;
import cn.itence.geo.media.MediaGroup;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * AI 图片创作（设计文档 §7、R08）：文生图与图生图共用一条请求模型。
 * 与「AI 一键创作」的图片子任务区别是：不绑定知识库与提示词版本，提示词直接来自表单，
 * 因此可以单独成页；算粒仍按 IMAGE 单价、按张预占，产物仍入素材库。
 */
@Component
public class ImageGenerationService {

    private static final int MAX_COUNT = 10;
    private static final int MAX_REFERENCES = 3;
    private static final int MAX_PROMPT = 1000;
    private static final int MAX_NEGATIVE = 500;
    private static final Pattern SPEC = Pattern.compile("^(\\d{3,4})x(\\d{3,4})$");

    private final ImageGenerationRepository generations;
    private final MediaRepository media;
    private final GrainService grain;
    private final GrainProperties prices;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public ImageGenerationService(ImageGenerationRepository generations, MediaRepository media, GrainService grain,
                                  GrainProperties prices, ProjectAccessGuard guard, AuditRecorder audit) {
        this.generations = generations;
        this.media = media;
        this.grain = grain;
        this.prices = prices;
        this.guard = guard;
        this.audit = audit;
    }

    public record CreateCommand(String projectId, String prompt, String negativePrompt, String spec, String mode,
                                Integer count, List<String> referenceAssetIds, String groupId) {
    }

    /** 已入库的产物引用：前端按此渲染结果网格，不需要再查素材接口。 */
    public record OutputView(String assetId, String originalName, Integer width, Integer height, int outputNo,
                             Instant createdAt) {
    }

    public record GenerationResponse(String id, String projectId, String prompt, String negativePrompt, String spec,
                                     String mode, int count, String groupId, List<String> referenceAssetIds,
                                     String status, int succeededCount, long estimatedGrain, long reservedGrain,
                                     long settledGrain, Instant createdAt, Instant updatedAt,
                                     List<OutputView> outputs) {
    }

    @Transactional
    public GenerationResponse create(AuthenticatedOperator operator, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        String prompt = requireText(command.prompt(), MAX_PROMPT, "提示词");
        String negative = optional(command.negativePrompt(), MAX_NEGATIVE, "反向提示词");
        String spec = requireSpec(command.spec());
        String mode = requireMode(command.mode());
        int count = requireCount(command.count());
        List<String> references = resolveReferences(operator, project, mode, command.referenceAssetIds());
        String groupId = resolveGroup(operator, project, command.groupId());
        long unit = prices.priceOf("IMAGE");
        long estimated = unit * count;
        Instant now = Instant.now();
        String generationId = UUID.randomUUID().toString();
        String jobId = UUID.randomUUID().toString();
        // 先预占再落库：同一事务内，余额不足时不会留下半条请求
        grain.reserve(operator.tenantId(), "igen:" + generationId + ":reserve", estimated,
                "image_generation", generationId);
        ImageGeneration generation = new ImageGeneration(generationId, operator.tenantId(), project.id(), prompt,
                negative, spec, mode, count, groupId, references, "PENDING", 0, estimated, estimated, 0,
                operator.memberId(), now, now);
        generations.insertGeneration(generation);
        generations.insertJob(new ImageGenerationJob(jobId, generationId, operator.tenantId(), project.id(), count,
                0, "PENDING", 0, now, null, null, now, now));
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "image.generation.created",
                "image_generation", generationId, null, Map.of("mode", mode, "count", count, "spec", spec,
                        "references", references.size(), "estimatedGrain", estimated)));
        return response(generation);
    }

    public List<GenerationResponse> list(AuthenticatedOperator operator, String projectId, Integer limit) {
        ClientProject project = guard.requireViewable(operator, projectId);
        int size = limit == null ? 20 : Math.min(Math.max(limit, 1), 100);
        // 列表只给汇总：产物明细按条查询会变成 N+1，需要成品时读详情接口
        return generations.listGenerations(operator.tenantId(), project.id(), size).stream()
                .map(generation -> response(generation, false)).toList();
    }

    public GenerationResponse get(AuthenticatedOperator operator, String generationId) {
        return response(requireVisible(operator, generationId));
    }

    /**
     * 补跑失败或部分成功的请求：只为缺失的张数重新预占算粒，已入库的张数不会重复生成或重复扣费。
     */
    @Transactional
    public GenerationResponse retry(AuthenticatedOperator operator, String generationId) {
        ImageGeneration generation = requireWritable(operator, generationId);
        ImageGenerationJob job = generations.lockJobByGeneration(generation.id())
                .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, "生成任务缺失"));
        if ("RUNNING".equals(job.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "生成任务正在执行，请稍后再试");
        }
        int missing = generation.imageCount() - job.succeededCount();
        if (missing <= 0) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "本次生成的图片已全部入库");
        }
        if (!"FAILED".equals(job.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "任务已在队列中，无需重复提交");
        }
        long unit = prices.priceOf("IMAGE");
        long amount = unit * missing;
        // 上一次尝试已把未生成部分的算粒退回，补跑前按缺失张数重新预占
        grain.reserve(generation.tenantId(), "igen:" + generation.id() + ":retry:" + (job.attempts() + 1),
                amount, "image_generation", generation.id());
        generations.requeueJob(job.id());
        audit.record(new AuditRecorder.AuditEntry(generation.tenantId(), operator.memberId(),
                "image.generation.retried", "image_generation", generation.id(), null,
                Map.of("missing", missing, "reserved", amount)));
        ImageGeneration refreshed = generations.findGeneration(generation.id()).orElse(generation);
        return response(refreshed);
    }

    private GenerationResponse response(ImageGeneration generation) {
        return response(generation, true);
    }

    private GenerationResponse response(ImageGeneration generation, boolean withOutputs) {
        List<OutputView> outputs = !withOutputs ? List.of()
                : generations.findJobByGeneration(generation.id())
                        .map(job -> generations.outputs(job.id()).stream()
                                .map(row -> new OutputView(row.assetId(), row.originalName(), row.width(),
                                        row.height(), row.outputNo(), row.createdAt()))
                                .toList())
                        .orElseGet(List::of);
        return new GenerationResponse(generation.id(), generation.projectId(), generation.prompt(),
                generation.negativePrompt(), generation.spec(), generation.mode(), generation.imageCount(),
                generation.groupId(), generation.referenceAssetIds(), generation.status(),
                generation.succeededCount(), generation.estimatedGrain(), generation.reservedGrain(),
                generation.settledGrain(), generation.createdAt(), generation.updatedAt(), outputs);
    }

    private ImageGeneration requireVisible(AuthenticatedOperator operator, String generationId) {
        ImageGeneration generation = generations.findGeneration(generationId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!generation.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, generation.projectId());
        return generation;
    }

    private ImageGeneration requireWritable(AuthenticatedOperator operator, String generationId) {
        ImageGeneration generation = requireVisible(operator, generationId);
        guard.requirePlanEditor(operator, generation.projectId());
        return generation;
    }

    private List<String> resolveReferences(AuthenticatedOperator operator, ClientProject project, String mode,
                                           List<String> ids) {
        List<String> cleaned = ids == null ? List.of() : ids.stream()
                .filter(id -> id != null && !id.isBlank())
                .map(String::trim)
                .distinct()
                .toList();
        if ("TEXT2IMG".equals(mode)) {
            if (!cleaned.isEmpty()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "文生图不需要参考图");
            }
            return List.of();
        }
        if (cleaned.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "图生图至少需要 1 张参考图");
        }
        if (cleaned.size() > MAX_REFERENCES) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "参考图最多 " + MAX_REFERENCES + " 张");
        }
        for (String assetId : cleaned) {
            MediaAsset asset = media.findAsset(assetId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "参考图不存在或不可访问"));
            if (!asset.tenantId().equals(operator.tenantId()) || !asset.projectId().equals(project.id())) {
                throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "参考图不存在或不可访问");
            }
            if (!"READY".equals(asset.status())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "参考图还未上传完成或已归档");
            }
            if (asset.contentType() == null || !asset.contentType().toLowerCase(Locale.ROOT).startsWith("image/")) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "参考图需为图片素材");
            }
        }
        return cleaned;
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

    private String requireMode(String value) {
        String mode = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!ImageGeneration.MODES.contains(mode)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "生成方式需为 TEXT2IMG 或 IMG2IMG");
        }
        return mode;
    }

    private int requireCount(Integer value) {
        int count = value == null ? 1 : value;
        if (count < 1 || count > MAX_COUNT) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "单次生成张数需在 1～" + MAX_COUNT + " 之间");
        }
        return count;
    }

    /** 规格与模型侧保持一致：宽x高，边长 200～2048。 */
    private String requireSpec(String value) {
        String spec = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        Matcher matcher = SPEC.matcher(spec);
        if (!matcher.matches()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "图片规格格式应为 宽x高，例如 1080x1350");
        }
        int width = Integer.parseInt(matcher.group(1));
        int height = Integer.parseInt(matcher.group(2));
        if (width < 200 || height < 200 || width > 2048 || height > 2048) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "图片规格需在 200～2048 像素之间");
        }
        return width + "x" + height;
    }

    private String requireText(String value, int max, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "不能为空");
        }
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "最长 " + max + " 个字符");
        }
        return trimmed;
    }

    private String optional(String value, int max, String label) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, label + "最长 " + max + " 个字符");
        }
        return trimmed;
    }
}
