package cn.itence.geo.content;

import java.time.Instant;
import java.util.ArrayList;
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
import cn.itence.geo.common.idempotency.RequestFingerprint;
import cn.itence.geo.media.MediaAsset;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

/**
 * 稿件与审核：编辑产生新版本，审核绑定具体版本与内容摘要；
 * 审核通过后再修改会回到草稿状态，已确认排期仍引用旧版本。
 */
@Component
public class ContentService {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ContentRepository repository;
    private final MediaRepository mediaRepository;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public ContentService(ContentRepository repository, MediaRepository mediaRepository,
                          ProjectAccessGuard guard, AuditRecorder audit) {
        this.repository = repository;
        this.mediaRepository = mediaRepository;
        this.guard = guard;
        this.audit = audit;
    }

    public record DraftFields(String title, List<String> topics, String description, List<String> mediaIds,
                              String promotionArea) {
    }

    public record ReviewResponse(String id, String revisionId, int revisionNo, String decision, String reason,
                                 String reviewerId, Instant createdAt) {
    }

    public record RevisionResponse(String id, int versionNo, String title, List<String> topics, String description,
                                   List<String> mediaIds, String promotionArea, String contentHash, Instant createdAt,
                                   List<ReviewResponse> reviews) {
    }

    public record DraftResponse(String id, String projectId, String title, String status, int currentRevision,
                                Integer approvedRevision, Instant createdAt, Instant updatedAt,
                                List<RevisionResponse> revisions) {
    }

    public record ScheduledDraft(String id, String revisionId) {
    }

    @Transactional
    public ScheduledDraft approveForSchedule(AuthenticatedOperator operator, String projectId, DraftFields fields) {
        ClientProject project = guard.requireReviewer(operator, projectId);
        Normalized normalized = normalize(project.id(), fields);
        Instant now = Instant.now();
        ContentDraft draft = new ContentDraft(UUID.randomUUID().toString(), operator.tenantId(), project.id(),
                normalized.title(), 1, 1, "APPROVED", operator.memberId(), now, now);
        repository.insertDraft(draft);
        String revisionId = saveRevision(draft, operator, normalized, 1, now);
        repository.insertReview(UUID.randomUUID().toString(), draft.id(), revisionId, draft.tenantId(),
                draft.projectId(), "APPROVED", "确认排期预览", operator.memberId());
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "content.approved",
                "content_draft", draft.id(), null, Map.of("revision", 1, "reason", "确认排期预览")));
        return new ScheduledDraft(draft.id(), revisionId);
    }

    @Transactional
    public DraftResponse create(AuthenticatedOperator operator, String projectId, DraftFields fields) {
        ClientProject project = guard.requirePlanEditor(operator, projectId);
        Normalized normalized = normalize(project.id(), fields);
        Instant now = Instant.now();
        String draftId = UUID.randomUUID().toString();
        ContentDraft draft = new ContentDraft(draftId, operator.tenantId(), project.id(), normalized.title(), 1,
                null, "DRAFT", operator.memberId(), now, now);
        repository.insertDraft(draft);
        saveRevision(draft, operator, normalized, 1, now);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "content.created",
                "content_draft", draftId, null,
                Map.of("projectId", project.id(), "title", normalized.title(), "mediaCount", normalized.mediaIds().size())));
        return detail(operator, draftId);
    }

    @Transactional
    public DraftResponse addRevision(AuthenticatedOperator operator, String draftId, DraftFields fields) {
        ContentDraft draft = requireEditable(operator, draftId);
        if ("ARCHIVED".equals(draft.status())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "稿件已归档，不能继续编辑");
        }
        Normalized normalized = normalize(draft.projectId(), fields);
        int nextRevision = draft.currentRevision() + 1;
        Instant now = Instant.now();
        saveRevision(draft, operator, normalized, nextRevision, now);
        repository.updateDraft(draft.id(), normalized.title(), nextRevision, draft.approvedRevision(), "DRAFT");
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "content.revision.created",
                "content_draft", draft.id(), null, Map.of("versionNo", nextRevision,
                        "previousStatus", draft.status())));
        return detail(operator, draftId);
    }

    @Transactional
    public DraftResponse submit(AuthenticatedOperator operator, String draftId) {
        ContentDraft draft = requireEditable(operator, draftId);
        if (!List.of("DRAFT", "REJECTED").contains(draft.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "当前状态不可提交审核: " + draft.status());
        }
        repository.updateDraft(draft.id(), draft.title(), draft.currentRevision(), draft.approvedRevision(), "IN_REVIEW");
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "content.submitted",
                "content_draft", draft.id(), null, Map.of("revision", draft.currentRevision())));
        return detail(operator, draftId);
    }

    /** 审核：结论作用于当前版本；退回必须写理由。 */
    @Transactional
    public DraftResponse review(AuthenticatedOperator operator, String revisionId, String decision, String reason) {
        ContentRepository.ContentRevisionRow revision = repository.findRevision(revisionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        ContentDraft draft = repository.findDraft(revision.draftId())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!draft.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireReviewer(operator, draft.projectId());
        String normalizedDecision = requireDecision(decision);
        String normalizedReason = ContentValidation.reviewReason(normalizedDecision, reason);
        if (!"IN_REVIEW".equals(draft.status())) {
            throw new BusinessException(ErrorCode.CONFLICT, "稿件不在待审核状态: " + draft.status());
        }
        if (revision.versionNo() != draft.currentRevision()) {
            throw new BusinessException(ErrorCode.CONFLICT, "只能审核当前版本，请刷新后重试");
        }
        repository.insertReview(UUID.randomUUID().toString(), draft.id(), revisionId, draft.tenantId(),
                draft.projectId(), normalizedDecision, normalizedReason, operator.memberId());
        // 注意三元表达式的自动拆箱：true 分支是 int 时，false 分支的 Integer(null) 会被拆箱而抛 NPE
        Integer approved = "APPROVED".equals(normalizedDecision)
                ? Integer.valueOf(revision.versionNo())
                : draft.approvedRevision();
        repository.updateDraft(draft.id(), draft.title(), draft.currentRevision(), approved, normalizedDecision);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(),
                "APPROVED".equals(normalizedDecision) ? "content.approved" : "content.rejected",
                "content_draft", draft.id(), null,
                Map.of("revision", revision.versionNo(), "reason", normalizedReason == null ? "" : normalizedReason)));
        return detail(operator, draft.id());
    }

    @Transactional
    public DraftResponse archive(AuthenticatedOperator operator, String draftId) {
        ContentDraft draft = requireEditable(operator, draftId);
        repository.updateDraft(draft.id(), draft.title(), draft.currentRevision(), draft.approvedRevision(),
                "ARCHIVED");
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "content.archived",
                "content_draft", draft.id(), null, Map.of()));
        return detail(operator, draftId);
    }

    public List<DraftResponse> list(AuthenticatedOperator operator, String projectId, String status) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase();
        if (normalized != null && !List.of("DRAFT", "IN_REVIEW", "APPROVED", "REJECTED", "ARCHIVED").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "状态取值不受支持: " + status);
        }
        return repository.listDrafts(operator.tenantId(), project.id(), normalized).stream()
                .map(draft -> toResponse(draft, repository.listRevisions(draft.id()), repository.listReviews(draft.id())))
                .collect(Collectors.toList());
    }

    public DraftResponse detail(AuthenticatedOperator operator, String draftId) {
        ContentDraft draft = repository.findDraft(draftId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!draft.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requireViewable(operator, draft.projectId());
        return toResponse(draft, repository.listRevisions(draft.id()), repository.listReviews(draft.id()));
    }

    private record Normalized(String title, List<String> topics, String description, List<String> mediaIds,
                              String promotionArea, String hash) {
    }

    private Normalized normalize(String projectId, DraftFields fields) {
        if (fields == null) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "稿件内容不能为空");
        }
        String title = ContentValidation.title(fields.title());
        List<String> topics = ContentValidation.topics(fields.topics());
        String description = ContentValidation.description(fields.description());
        List<String> mediaIds = ContentValidation.mediaIds(fields.mediaIds());
        String area = ContentValidation.promotionArea(fields.promotionArea());
        for (String mediaId : mediaIds) {
            MediaAsset asset = mediaRepository.findAsset(mediaId)
                    .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED, "素材不存在: " + mediaId));
            if (!asset.projectId().equals(projectId)) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "素材不属于该项目: " + mediaId);
            }
            if (!"READY".equals(asset.status())) {
                throw new BusinessException(ErrorCode.VALIDATION_FAILED, "素材尚未可用: " + mediaId);
            }
        }
        String hash = RequestFingerprint.sha256Hex(
                RequestFingerprint.utf8(String.join("\u0001",
                        title, String.join("|", topics), description, String.join("|", mediaIds),
                        area == null ? "" : area)));
        return new Normalized(title, topics, description, mediaIds, area, hash);
    }

    private String saveRevision(ContentDraft draft, AuthenticatedOperator operator, Normalized normalized,
                                int versionNo, Instant now) {
        String revisionId = UUID.randomUUID().toString();
        repository.insertRevision(revisionId, draft.id(), draft.tenantId(), draft.projectId(),
                versionNo, normalized.title(), writeJson(normalized.topics()), normalized.description(),
                writeJson(normalized.mediaIds()), normalized.promotionArea(), normalized.hash(),
                operator.memberId(), now);
        return revisionId;
    }

    private DraftResponse toResponse(ContentDraft draft, List<ContentRepository.ContentRevisionRow> revisions,
                                     List<ContentReview> reviews) {
        Map<String, List<ContentReview>> byRevision = reviews.stream()
                .collect(Collectors.groupingBy(ContentReview::revisionId));
        List<RevisionResponse> revisionResponses = new ArrayList<>();
        for (ContentRepository.ContentRevisionRow revision : revisions) {
            List<ReviewResponse> reviewResponses = byRevision.getOrDefault(revision.id(), List.of()).stream()
                    .map(review -> new ReviewResponse(review.id(), review.revisionId(), revision.versionNo(),
                            review.decision(), review.reason(), review.reviewerId(), review.createdAt()))
                    .toList();
            revisionResponses.add(new RevisionResponse(revision.id(), revision.versionNo(), revision.title(),
                    readList(revision.topicsJson()), revision.description(), readList(revision.mediaIdsJson()),
                    revision.promotionArea(), revision.contentHash(), revision.createdAt(), reviewResponses));
        }
        return new DraftResponse(draft.id(), draft.projectId(), draft.title(), draft.status(),
                draft.currentRevision(), draft.approvedRevision(), draft.createdAt(), draft.updatedAt(),
                revisionResponses);
    }

    private String requireDecision(String decision) {
        if (decision == null || decision.isBlank()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "审核结论不能为空");
        }
        String normalized = decision.trim().toUpperCase();
        if (!List.of("APPROVED", "REJECTED").contains(normalized)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "审核结论取值不受支持: " + decision);
        }
        return normalized;
    }

    private ContentDraft requireEditable(AuthenticatedOperator operator, String draftId) {
        ContentDraft draft = repository.findDraft(draftId)
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!draft.tenantId().equals(operator.tenantId())) {
            throw new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
        }
        guard.requirePlanEditor(operator, draft.projectId());
        return draft;
    }

    private String writeJson(List<String> values) {
        try {
            return JSON.writeValueAsString(values);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private List<String> readList(String json) {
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
}
