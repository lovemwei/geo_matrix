package cn.itence.geo.creation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * AI 一键创作：估算 → 预占 → 建请求与四类子任务 → Worker 认领。
 * 请求冻结知识库版本与提示词版本，补跑只处理缺失序号。
 */
@Component
public class CreationService {

    private final CreationRepository repository;
    private final KnowledgeRepository knowledge;
    private final PromptRepository prompts;
    private final ProjectAccessGuard guard;
    private final GrainService grain;
    private final GrainProperties prices;
    private final AuditRecorder audit;

    public CreationService(CreationRepository repository, KnowledgeRepository knowledge, PromptRepository prompts,
                           ProjectAccessGuard guard, GrainService grain, GrainProperties prices,
                           AuditRecorder audit) {
        this.repository = repository;
        this.knowledge = knowledge;
        this.prompts = prompts;
        this.guard = guard;
        this.grain = grain;
        this.prices = prices;
        this.audit = audit;
    }

    public record Counts(int titles, int topics, int descriptions, int images) {
        Counts normalized() {
            int t = Math.max(0, titles);
            int p = Math.max(0, topics);
            int d = Math.max(0, descriptions);
            int i = Math.max(0, images);
            if (t > 50 || p > 50 || d > 50 || i > 20) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                        "单次生成上限：标题／话题／描述各 50 条，图片 20 张");
            }
            if (t + p + d + i == 0) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "至少要生成一类内容");
            }
            return new Counts(t, p, d, i);
        }
    }

    public record CreateCommand(String projectId, String knowledgeBaseId, String businessWords, String regionMode,
                                String city, String brandName, Counts counts, int descriptionLength,
                                String imageSpec, Map<String, CreationRequest.PromptRef> promptVersions) {
    }

    public record QuoteResponse(Map<String, Long> unitPrices, Map<String, Long> subtotals, long total,
                                long available, long frozen) {
    }

    public record JobResponse(String id, String type, int requestedCount, int succeededCount, String status,
                              long estimatedGrain, long settledGrain, int attempts, String lastError) {
        static JobResponse of(CreationJob job) {
            return new JobResponse(job.id(), job.type(), job.requestedCount(), job.succeededCount(), job.status(),
                    job.estimatedGrain(), job.settledGrain(), job.attempts(), job.lastError());
        }
    }

    public record RequestResponse(String id, String projectId, String knowledgeBaseId, int knowledgeVersion,
                                  String businessWords, String regionMode, String city, String brandName,
                                  Counts counts, int descriptionLength, String imageSpec, String status,
                                  long estimatedGrain, long reservedGrain, long settledGrain,
                                  Instant createdAt, Instant updatedAt, List<JobResponse> jobs,
                                  Map<String, CreationRequest.PromptRef> promptVersions) {
    }

    public QuoteResponse quote(AuthenticatedOperator operator, String projectId, Counts rawCounts) {
        guard.requireViewable(operator, projectId);
        Counts counts = rawCounts.normalized();
        GrainService.Quote quote = grain.quote(counts.titles(), counts.topics(), counts.descriptions(),
                counts.images());
        GrainService.WalletView wallet = grain.wallet(operator.tenantId());
        return new QuoteResponse(quote.unitPrices(), quote.subtotals(), quote.total(),
                wallet.available(), wallet.frozen());
    }

    @Transactional
    public RequestResponse create(AuthenticatedOperator operator, CreateCommand command) {
        ClientProject project = guard.requirePlanEditor(operator, command.projectId());
        Counts counts = command.counts() == null ? new Counts(0, 0, 0, 0) : command.counts().normalized();
        String businessWords = requireText(command.businessWords(), "业务词", 255);
        String brandName = requireText(command.brandName(), "品牌用名", 128);
        String regionMode = requireRegionMode(command.regionMode());
        String city = command.city() == null ? null : command.city().trim();
        if ("LOCAL".equals(regionMode) && (city == null || city.isBlank())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "同城模式需要填写城市");
        }
        if (city != null && city.length() > 64) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "城市名最长 64 个字符");
        }
        int descriptionLength = command.descriptionLength() <= 0 ? 400 : command.descriptionLength();
        if (descriptionLength < 200 || descriptionLength > 2000) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "描述长度需在 200～2000 字之间");
        }
        String imageSpec = command.imageSpec() == null || command.imageSpec().isBlank()
                ? "1080x1080" : command.imageSpec().trim();
        if (!imageSpec.matches("^\\d{2,4}x\\d{2,4}$")) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "图片规格格式应为 宽x高，例如 1080x1350");
        }
        KnowledgeBase base = knowledge.findBase(command.knowledgeBaseId())
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED, "知识库不存在"));
        if (!base.projectId().equals(project.id())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "知识库不属于该项目");
        }
        if (!"ACTIVE".equals(base.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "知识库已归档，不能用于创作");
        }
        Map<String, CreationRequest.PromptRef> promptVersions = freezePrompts(project, command.promptVersions());

        GrainService.Quote quote = grain.quote(counts.titles(), counts.topics(), counts.descriptions(),
                counts.images());
        java.util.UUID requestId = UUID.randomUUID();
        String requestIdText = requestId.toString();
        grain.reserve(operator.tenantId(), "creation:" + requestIdText, quote.total(), requestIdText);

        Instant now = Instant.now();
        CreationRequest request = new CreationRequest(requestIdText, operator.tenantId(), project.id(), base.id(),
                base.currentVersion(), businessWords, regionMode, city, brandName, counts.titles(), counts.topics(),
                counts.descriptions(), counts.images(), descriptionLength, imageSpec, "PENDING", quote.total(),
                quote.total(), 0, operator.memberId(), now, now, promptVersions);
        repository.insertRequest(request);

        List<CreationJob> jobs = new ArrayList<>();
        addJob(jobs, request, "TITLE", counts.titles());
        addJob(jobs, request, "TOPIC", counts.topics());
        addJob(jobs, request, "DESCRIPTION", counts.descriptions());
        addJob(jobs, request, "IMAGE", counts.images());
        jobs.forEach(repository::insertJob);

        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "creation.requested",
                "creation_request", requestIdText, null,
                Map.of("projectId", project.id(), "estimated", quote.total(), "titles", counts.titles(),
                        "topics", counts.topics(), "descriptions", counts.descriptions(), "images", counts.images())));
        return toResponse(request, jobs);
    }

    public List<RequestResponse> list(AuthenticatedOperator operator, String projectId, String status) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        return repository.listRequests(operator.tenantId(), project.id(), normalized).stream()
                .map(request -> toResponse(request, repository.listJobs(request.id())))
                .collect(Collectors.toList());
    }

    public RequestResponse get(AuthenticatedOperator operator, String requestId) {
        CreationRequest request = repository.findRequest(requestId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!request.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, request.projectId());
        return toResponse(request, repository.listJobs(request.id()));
    }

    /** 补跑：只对失败子任务重新预占并排队，已入库的序号不重复生成。 */
    @Transactional
    public JobResponse retry(AuthenticatedOperator operator, String jobId) {
        CreationJob job = repository.findJob(jobId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!job.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, job.projectId());
        job = repository.lockJob(jobId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!"FAILED".equals(job.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "只有失败的子任务可以补跑");
        }
        long unit = prices.priceOf(job.type());
        long amount = (long) job.requestedCount() * unit;
        grain.reserve(job.tenantId(), "retry:" + job.id() + ":" + (job.attempts() + 1), amount, job.id());
        repository.requeueJob(job.id());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "creation.retried",
                "creation_job", job.id(), null, Map.of("type", job.type(), "amount", amount)));
        return JobResponse.of(repository.findJob(job.id()).orElse(job));
    }

    private void addJob(List<CreationJob> jobs, CreationRequest request, String type, int count) {
        if (count <= 0) {
            return;
        }
        Instant now = Instant.now();
        jobs.add(new CreationJob(UUID.randomUUID().toString(), request.id(), request.tenantId(),
                request.projectId(), type, count, 0, "PENDING", (long) count * prices.priceOf(type), 0, 0,
                null, now, now));
    }

    private Map<String, CreationRequest.PromptRef> freezePrompts(ClientProject project,
                                                                 Map<String, CreationRequest.PromptRef> requested) {
        Map<String, CreationRequest.PromptRef> selection = requested == null ? Map.of() : requested;
        if (!CreationRequest.PROMPT_TYPES.containsAll(selection.keySet())
                || selection.values().stream().anyMatch(Objects::isNull)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "提示词类型或版本无效");
        }
        Map<String, CreationRequest.PromptRef> versions = new LinkedHashMap<>();
        for (String type : CreationRequest.PROMPT_TYPES) {
            CreationRequest.PromptRef selected = selection.get(type);
            if (selected == null) {
                PromptTemplate template = prompts.findSystemByType(type)
                        .orElseThrow(() -> new BusinessException(ErrorCode.INTERNAL_ERROR, "系统提示词不可用"));
                versions.put(type, new CreationRequest.PromptRef(template.id(), template.currentVersion()));
                continue;
            }
            if (selected.templateId() == null || selected.templateId().isBlank() || selected.version() < 1) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "提示词类型或版本无效");
            }
            PromptTemplate template = prompts.findTemplate(selected.templateId())
                    .filter(row -> "SYSTEM".equals(row.scope())
                            || (project.tenantId().equals(row.tenantId()) && project.id().equals(row.projectId())))
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "提示词不可访问"));
            if (!type.equals(template.type()) || !"ACTIVE".equals(template.status())
                    || prompts.findVersion(template.id(), selected.version()).isEmpty()) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "所选提示词类型或版本不可用");
            }
            versions.put(type, selected);
        }
        return versions;
    }

    private RequestResponse toResponse(CreationRequest request, List<CreationJob> jobs) {
        return new RequestResponse(request.id(), request.projectId(), request.knowledgeBaseId(),
                request.knowledgeVersion(), request.businessWords(), request.regionMode(), request.city(),
                request.brandName(),
                new Counts(request.titleCount(), request.topicCount(), request.descriptionCount(),
                        request.imageCount()),
                request.descriptionLength(), request.imageSpec(), request.status(), request.estimatedGrain(),
                request.reservedGrain(), request.settledGrain(), request.createdAt(), request.updatedAt(),
                jobs.stream().map(JobResponse::of).collect(Collectors.toList()), request.promptVersions());
    }

    private String requireText(String value, String field, int max) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, field + "不能为空");
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, field + "最长 " + max + " 个字符");
        }
        return trimmed;
    }

    private String requireRegionMode(String value) {
        String normalized = value == null || value.isBlank() ? "NATIONAL" : value.trim().toUpperCase();
        if (!List.of("NATIONAL", "LOCAL").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "区域模式取值不受支持: " + value);
        }
        return normalized;
    }
}
