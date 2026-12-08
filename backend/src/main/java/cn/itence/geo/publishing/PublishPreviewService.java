package cn.itence.geo.publishing;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.channel.ChannelAccount;
import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorBody;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.common.idempotency.IdempotencyStore;
import cn.itence.geo.common.idempotency.RequestFingerprint;
import cn.itence.geo.content.ContentDraft;
import cn.itence.geo.content.ContentRepository;
import cn.itence.geo.content.ContentService;
import cn.itence.geo.content.ContentService.DraftFields;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.project.ClientProject;
import cn.itence.geo.project.ProjectAccessGuard;

@Component
public class PublishPreviewService {

    static final int MAX_CANDIDATES = 500;
    static final Duration PREVIEW_TTL = Duration.ofMinutes(30);

    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final PublishPlanRepository plans;
    private final PreviewRepository previews;
    private final ChannelRepository channels;
    private final ContentRepository contents;
    private final ContentService contentService;
    private final MediaRepository media;
    private final PublishMaterialGroups groups;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;
    private final IdempotencyStore idempotency;
    private final ObjectMapper objectMapper;

    public PublishPreviewService(PublishPlanRepository plans, PreviewRepository previews, ChannelRepository channels,
                                 ContentRepository contents, ContentService contentService, MediaRepository media,
                                 PublishMaterialGroups groups, ProjectAccessGuard guard, AuditRecorder audit,
                                 IdempotencyStore idempotency, ObjectMapper objectMapper) {
        this.plans = plans;
        this.previews = previews;
        this.channels = channels;
        this.contents = contents;
        this.contentService = contentService;
        this.media = media;
        this.groups = groups;
        this.guard = guard;
        this.audit = audit;
        this.idempotency = idempotency;
        this.objectMapper = objectMapper;
    }

    public record Candidate(String index, String scheduledLocal, Instant scheduledAt, String accountId,
                            String accountName, String draftId, Integer draftVersion, String revisionId,
                            String draftTitle, List<String> conflicts, List<String> messages, DraftFields draftSnapshot) {
    }

    public record ImageCapacity(int required, int available, int remaining) {
    }

    public record PreviewResponse(String id, String planId, int planRevision, String status, String timezone,
                                  int candidateCount, int conflictCount, Instant createdAt, Instant expiresAt,
                                  Map<String, Long> conflictSummary, List<Candidate> candidates,
                                  ImageCapacity imageCapacity, boolean grouped) {
    }

    public record CandidatePage(int total, List<Candidate> candidates) {
    }

    public record ConfirmedItem(String id, String accountId, String accountName, String draftId, int draftVersion,
                                Instant scheduledAt, String scheduledLocal, String status) {
    }

    public record ConfirmResponse(String previewId, String planId, String status, int createdItems, int skippedItems,
                                  List<ConfirmedItem> items) {
    }

    record ConfirmCommand(Integer planRevision, List<String> acceptedSkippedCandidateIds) {
    }

    record ConfirmationKey(String key, String scope, String requestHash) {
        String scopeHash() {
            return RequestFingerprint.sha256Hex(RequestFingerprint.utf8(scope));
        }
    }

    private record PreviewSnapshot(List<Candidate> candidates, ImageCapacity imageCapacity, boolean grouped) {
    }

    private record DraftView(String id, int version, String revisionId, String title, DraftFields fields,
                             boolean mediaReady) {
    }

    private record Conflict(String code, String message) {
    }

    @Transactional
    public PreviewResponse preview(AuthenticatedOperator operator, String planId, Integer planRevision) {
        PublishPlan plan = requirePlan(operator, planId);
        if (!"DRAFT".equals(plan.status())) {
            throw new BusinessException(ErrorCode.PLAN_NOT_EDITABLE, null);
        }
        if (planRevision != null && planRevision != plan.revision()) {
            throw stale("计划版本已变更");
        }
        requireExecutionMode(plan);
        PlanSchedule schedule = read(plan.scheduleJson(), PlanSchedule.class);
        PlanSelection selection = read(plan.selectionJson(), PlanSelection.class);
        int minInterval = minIntervalOf(schedule);
        ZoneId zone = ZoneId.of(plan.timezone());
        Instant now = Instant.now();
        boolean immediate = "IMMEDIATE".equals(schedule.kind());
        List<LocalDateTime> slots = PlanExpansion.distinctSorted(PlanExpansion.slots(schedule, zone, now));
        List<ChannelAccount> accounts = resolveAccounts(plan, selection);
        if (slots.isEmpty() || accounts.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "计划至少需要一个时点和一个账号");
        }
        long total = (long) slots.size() * accounts.size();
        if (slots.size() > PlanExpansion.MAX_SLOTS || total > MAX_CANDIDATES) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "候选数量超过上限，请缩小日期范围或账号范围");
        }
        if ("TRIAL".equals(plan.purpose()) && total != 1) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "试发计划仅允许一个账号和一个时点");
        }

        boolean grouped = selection.usesResourceGroups();
        var allocation = grouped ? groups.load(plan, selection) : null;
        List<DraftView> drafts = grouped ? List.of() : resolveDrafts(plan, selection);
        List<Instant> times = slots.stream().map(slot -> scheduledAt(slot, zone, now, immediate)).toList();
        Reservations reservations = loadReservations(plan, times, minInterval);
        List<Candidate> candidates = new ArrayList<>();
        int nextDraft = 0;
        Map<String, Set<String>> usedByAccount = new HashMap<>();
        Set<String> usedInPlan = new HashSet<>();
        for (int i = 0; i < slots.size(); i++) {
            LocalDateTime local = slots.get(i);
            Instant time = times.get(i);
            for (ChannelAccount account : accounts) {
                Conflict conflict = timeConflict(local, time, zone, now, immediate);
                if (conflict == null) {
                    conflict = accountConflict(account, time, reservations, minInterval);
                }
                DraftView draft = null;
                DraftFields fields = null;
                if (conflict == null && grouped) {
                    if (!allocation.hasText()) {
                        conflict = new Conflict("TEXT_INSUFFICIENT", "标题、话题或描述分组没有可用内容");
                    } else if (allocation.availableFor(account.id()) < selection.imagesPerPost()) {
                        conflict = new Conflict("ASSET_INSUFFICIENT", "每条需要 " + selection.imagesPerPost()
                                + " 张图片，剩余 " + allocation.availableFor(account.id()) + " 张");
                    } else {
                        fields = allocation.allocate(account.id());
                    }
                } else if (conflict == null) {
                    int draftIndex = selectDraft(drafts, account.id(), selection.mediaReuse(), nextDraft,
                            usedByAccount, usedInPlan);
                    if (draftIndex < 0) {
                        conflict = new Conflict("NO_DRAFT", "没有更多可用的已审稿件");
                    } else {
                        draft = drafts.get(draftIndex);
                        nextDraft = draftIndex + 1;
                        fields = draft.fields();
                        usedInPlan.add(draft.id());
                        usedByAccount.computeIfAbsent(account.id(), id -> new HashSet<>()).add(draft.id());
                        if (!draft.mediaReady()) {
                            conflict = new Conflict("MEDIA_UNAVAILABLE", "稿件引用的素材尚不可用");
                        }
                    }
                }
                if (conflict == null) {
                    reservations.add(account.id(), time);
                }
                candidates.add(new Candidate(String.valueOf(candidates.size()), local.format(LOCAL), time,
                        account.id(), account.displayName(), draft == null ? null : draft.id(),
                        draft == null ? null : draft.version(), draft == null ? null : draft.revisionId(),
                        fields == null ? null : fields.title(), conflict == null ? List.of() : List.of(conflict.code()),
                        conflict == null ? List.of() : List.of(conflict.message()), fields));
            }
        }

        int conflictCount = (int) candidates.stream().filter(candidate -> !candidate.conflicts().isEmpty()).count();
        ImageCapacity capacity = grouped ? new ImageCapacity(candidates.size() * selection.imagesPerPost(),
                allocation.availableImages(), allocation.remainingImages()) : null;
        PreviewSnapshot snapshot = new PreviewSnapshot(candidates, capacity, grouped);
        Instant createdAt = Instant.now();
        var row = new PreviewRepository.PreviewRow(UUID.randomUUID().toString(), operator.tenantId(), plan.projectId(),
                plan.id(), plan.revision(), plan.timezone(), "READY", candidates.size(), conflictCount, write(snapshot),
                operator.memberId(), createdAt, createdAt.plus(PREVIEW_TTL));
        previews.insertPreview(row);
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "plan.previewed",
                "publish_plan", plan.id(), null,
                Map.of("previewId", row.id(), "candidates", candidates.size(), "conflicts", conflictCount)));
        return response(row, snapshot);
    }

    public PreviewResponse get(AuthenticatedOperator operator, String previewId) {
        PreviewRepository.PreviewRow row = requirePreview(operator, previewId);
        return response(row, readSnapshot(row.candidatesJson()));
    }

    public CandidatePage candidates(AuthenticatedOperator operator, String planId, String previewId,
                                    int offset, int limit) {
        PreviewRepository.PreviewRow row = requirePreview(operator, previewId);
        if (!row.planId().equals(planId)) {
            throw inaccessible();
        }
        if (offset < 0 || limit < 1 || limit > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "候选页偏移量须非负，单页最多 100 条");
        }
        List<Candidate> all = readSnapshot(row.candidatesJson()).candidates();
        int start = Math.min(offset, all.size());
        return new CandidatePage(all.size(), all.subList(start, Math.min(start + limit, all.size())));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ConfirmResponse confirm(AuthenticatedOperator operator, String previewId, ConfirmCommand command,
                                   ConfirmationKey key) {
        PreviewRepository.PreviewRow previous = requirePreview(operator, previewId);
        plans.lockById(previous.planId());
        PreviewRepository.PreviewRow preview = requirePreview(operator, previewId);
        PublishPlan plan = requirePlan(operator, preview.planId());
        PreviewSnapshot snapshot = readSnapshot(preview.candidatesJson());
        if (snapshot.grouped()) {
            guard.requireReviewer(operator, preview.projectId());
        }

        IdempotencyStore.ExistingRecord existing = findConfirmation(operator, key).orElse(null);
        if (existing != null && existing.completed()) {
            return replayConfirmation(existing);
        }
        Instant now = Instant.now();
        if (existing != null && !existing.expiresAt().isBefore(now)) {
            throw new BusinessException(ErrorCode.IDEMPOTENCY_IN_PROGRESS, null);
        }
        if (!"READY".equals(preview.status()) || !preview.expiresAt().isAfter(now)) {
            throw new BusinessException(ErrorCode.PREVIEW_EXPIRED, "请重新预览");
        }
        if (plan.revision() != preview.planRevision()
                || (command.planRevision() != null && command.planRevision() != preview.planRevision())) {
            throw stale("计划版本已变更");
        }
        if (!"DRAFT".equals(plan.status())) {
            throw new BusinessException(ErrorCode.PLAN_NOT_EDITABLE, null);
        }

        requireExecutionMode(plan);
        List<Candidate> ready = snapshot.candidates().stream().filter(c -> c.conflicts().isEmpty()).toList();
        if (ready.isEmpty()) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "没有可确认的候选，请处理冲突后重新预览");
        }
        verifySkipped(snapshot.candidates(), command.acceptedSkippedCandidateIds());
        Map<String, ChannelAccount> accounts = lockAccounts(plan, ready);
        Map<String, DraftView> lockedDrafts = lockDrafts(plan, ready);
        lockMedia(plan, ready, lockedDrafts);

        PlanSchedule schedule = read(plan.scheduleJson(), PlanSchedule.class);
        boolean immediate = "IMMEDIATE".equals(schedule.kind());
        int minInterval = minIntervalOf(schedule);
        ZoneId zone = ZoneId.of(plan.timezone());
        Instant confirmedAt = Instant.now();
        Instant immediateAt = confirmedAt.truncatedTo(ChronoUnit.MINUTES);
        List<Instant> times = ready.stream().map(c -> immediate ? immediateAt : c.scheduledAt()).toList();
        Reservations reservations = loadReservations(plan, times, minInterval);
        for (int i = 0; i < ready.size(); i++) {
            Candidate candidate = ready.get(i);
            Instant time = times.get(i);
            if (!immediate && time.isBefore(confirmedAt)) {
                throw stale("候选时点已过");
            }
            Conflict conflict = accountConflict(accounts.get(candidate.accountId()), time, reservations, minInterval);
            if (conflict != null) {
                if ("QUOTA_INSUFFICIENT".equals(conflict.code())) {
                    throw new BusinessException(ErrorCode.PUBLISH_QUOTA_INSUFFICIENT, conflict.message(), "请重新预览");
                }
                throw stale(conflict.message());
            }
            reservations.add(candidate.accountId(), time);
        }

        List<ConfirmedItem> created = new ArrayList<>();
        for (int i = 0; i < ready.size(); i++) {
            Candidate candidate = ready.get(i);
            LocalDateTime local = LocalDateTime.ofInstant(times.get(i), zone);
            DraftView draft = lockedDrafts.get(candidate.draftId());
            if (draft == null) {
                var scheduled = contentService.approveForSchedule(operator, plan.projectId(), candidate.draftSnapshot());
                draft = new DraftView(scheduled.id(), 1, scheduled.revisionId(), candidate.draftTitle(),
                        candidate.draftSnapshot(), true);
            }
            var item = new PreviewRepository.ItemRow(UUID.randomUUID().toString(), plan.tenantId(), plan.projectId(),
                    plan.id(), preview.id(), draft.id(), draft.revisionId(), draft.version(), candidate.accountId(),
                    plan.contentType(), times.get(i), local, plan.timezone(), "PENDING", 0, null, null, null, null,
                    null, null, null);
            previews.insertItem(item);
            created.add(new ConfirmedItem(item.id(), item.channelAccountId(), accounts.get(candidate.accountId()).displayName(),
                    item.draftId(), item.draftVersion(), item.scheduledAt(), local.format(LOCAL), item.status()));
        }

        previews.updatePreviewStatus(preview.id(), "CONFIRMED");
        // 终端计划确认后停在待启动：真正发放发送许可由在线终端启动触发
        plans.updateStatus(plan.id(), "TERMINAL".equals(plan.mode()) ? "READY" : "SCHEDULED");
        int skipped = snapshot.candidates().size() - created.size();
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "plan.confirmed",
                "publish_plan", plan.id(), null,
                Map.of("previewId", preview.id(), "items", created.size(), "skipped", skipped)));
        ConfirmResponse result = new ConfirmResponse(preview.id(), plan.id(), "CONFIRMED", created.size(), skipped, created);
        if (key != null) {
            long recordId = existing != null ? existing.id() : idempotency.begin(operator.tenantId(), operator.memberId(),
                    key.key(), key.scope(), key.scopeHash(), key.requestHash(), now.plus(PREVIEW_TTL));
            idempotency.complete(recordId, 200, write(result), MediaType.APPLICATION_JSON_VALUE);
        }
        return result;
    }

    public List<PreviewRepository.ItemRow> items(AuthenticatedOperator operator, String projectId, String status) {
        ClientProject project = guard.requireViewable(operator, projectId);
        String normalized = status == null || status.isBlank() ? null : status.trim().toUpperCase(java.util.Locale.ROOT);
        return previews.listItemsByProject(operator.tenantId(), project.id(), normalized);
    }

    private PreviewResponse response(PreviewRepository.PreviewRow row, PreviewSnapshot snapshot) {
        Map<String, Long> summary = snapshot.candidates().stream().flatMap(candidate -> candidate.conflicts().stream())
                .collect(Collectors.groupingBy(code -> code, LinkedHashMap::new, Collectors.counting()));
        return new PreviewResponse(row.id(), row.planId(), row.planRevision(), row.status(), row.timezone(),
                row.candidateCount(), row.conflictCount(), row.createdAt(), row.expiresAt(), summary,
                snapshot.candidates(), snapshot.imageCapacity(), snapshot.grouped());
    }

    private List<ChannelAccount> resolveAccounts(PublishPlan plan, PlanSelection selection) {
        List<ChannelAccount> all = channels.listAccounts(plan.tenantId(), plan.projectId(), null, null, null, null);
        Set<String> wanted = new HashSet<>(selection.accountIds() == null ? List.of() : selection.accountIds());
        if (selection.accountGroupId() != null) {
            var group = channels.findGroup(selection.accountGroupId())
                    .filter(row -> plan.tenantId().equals(row.tenantId()) && plan.projectId().equals(row.projectId()))
                    .orElseThrow(PublishPreviewService::inaccessible);
            wanted.addAll(group.accountIds());
        }
        boolean usingDefault = selection.accountGroupId() == null && wanted.isEmpty();
        List<ChannelAccount> selected = all.stream()
                .filter(a -> usingDefault ? "ACTIVE".equals(a.status()) : wanted.contains(a.id()))
                .sorted(Comparator.comparing(ChannelAccount::displayName).thenComparing(ChannelAccount::id))
                .toList();
        if (!usingDefault && selected.size() != wanted.size()) {
            throw inaccessible();
        }
        return selected;
    }

    private List<DraftView> resolveDrafts(PublishPlan plan, PlanSelection selection) {
        List<String> wanted = selection.contentIds();
        List<ContentDraft> drafts = new ArrayList<>();
        if (wanted == null || wanted.isEmpty()) {
            drafts.addAll(contents.listDrafts(plan.tenantId(), plan.projectId(), "APPROVED"));
        } else {
            for (String id : wanted) {
                drafts.add(contents.findDraft(id).filter(draft -> plan.tenantId().equals(draft.tenantId())
                                && plan.projectId().equals(draft.projectId())).orElseThrow(PublishPreviewService::inaccessible));
            }
        }
        return drafts.stream().filter(d -> "APPROVED".equals(d.status()) && d.approvedRevision() != null)
                .map(d -> draftView(plan, d)).toList();
    }

    private DraftView draftView(PublishPlan plan, ContentDraft draft) {
        var revision = contents.findRevision(draft.id(), draft.approvedRevision()).orElse(null);
        if (revision == null) {
            return new DraftView(draft.id(), draft.approvedRevision(), null, draft.title(), null, false);
        }
        DraftFields fields = new DraftFields(revision.title(), readList(revision.topicsJson()), revision.description(),
                readList(revision.mediaIdsJson()), revision.promotionArea());
        boolean ready = fields.mediaIds().stream().allMatch(id -> media.findAsset(id)
                .filter(a -> plan.tenantId().equals(a.tenantId()) && plan.projectId().equals(a.projectId()))
                .map(a -> "READY".equals(a.status())).orElse(false));
        return new DraftView(draft.id(), draft.approvedRevision(), revision.id(), revision.title(), fields, ready);
    }

    private Map<String, ChannelAccount> lockAccounts(PublishPlan plan, List<Candidate> ready) {
        Map<String, ChannelAccount> accounts = new HashMap<>();
        for (String id : ready.stream().map(Candidate::accountId).distinct().sorted().toList()) {
            accounts.put(id, channels.lockAccount(plan.tenantId(), plan.projectId(), id)
                    .orElseThrow(() -> stale("账号已不可用")));
        }
        return accounts;
    }

    private Map<String, DraftView> lockDrafts(PublishPlan plan, List<Candidate> ready) {
        Map<String, DraftView> drafts = new HashMap<>();
        for (String id : ready.stream().map(Candidate::draftId).filter(java.util.Objects::nonNull)
                .distinct().sorted().toList()) {
            ContentDraft draft = contents.lockDraft(plan.tenantId(), plan.projectId(), id)
                    .filter(d -> "APPROVED".equals(d.status()) && d.approvedRevision() != null)
                    .orElseThrow(() -> stale("已审稿件状态已变更"));
            drafts.put(id, draftView(plan, draft));
        }
        for (Candidate candidate : ready) {
            if (candidate.draftId() == null) {
                continue;
            }
            DraftView draft = drafts.get(candidate.draftId());
            if (!draft.mediaReady() || !draft.revisionId().equals(candidate.revisionId())
                    || candidate.draftVersion() == null || draft.version() != candidate.draftVersion()) {
                throw stale("已审稿件版本或素材状态已变更");
            }
        }
        return drafts;
    }

    private void lockMedia(PublishPlan plan, List<Candidate> ready, Map<String, DraftView> drafts) {
        Set<String> assetIds = new java.util.TreeSet<>();
        for (Candidate candidate : ready) {
            DraftFields fields = candidate.draftId() == null ? candidate.draftSnapshot()
                    : drafts.get(candidate.draftId()).fields();
            if (fields == null) {
                throw stale("候选稿件已不可用");
            }
            assetIds.addAll(fields.mediaIds());
        }
        for (String id : assetIds) {
            if (!media.lockReadyAsset(plan.tenantId(), plan.projectId(), id)) {
                throw stale("候选使用的素材已经归档或不可用");
            }
        }
    }

    /**
     * 现存有效发布项。查询窗口两端各外扩一个最小间隔：间隔判定要看计划首日零点前、末日之后的相邻项，
     * 而额度按"同一天"计数，不受外扩影响。
     */
    private Reservations loadReservations(PublishPlan plan, List<Instant> times, int minIntervalMinutes) {
        ZoneId tenantZone = ZoneId.of(channels.tenantTimezone(plan.tenantId()));
        Instant first = times.stream().min(Comparator.naturalOrder()).orElseThrow();
        Instant last = times.stream().max(Comparator.naturalOrder()).orElseThrow();
        Duration pad = Duration.ofMinutes(Math.max(minIntervalMinutes, 0));
        var result = new Reservations(tenantZone, ZoneId.of(plan.timezone()));
        channels.reservedSlots(plan.tenantId(), plan.projectId(),
                first.atZone(tenantZone).toLocalDate().atStartOfDay(tenantZone).toInstant().minus(pad),
                last.atZone(tenantZone).toLocalDate().plusDays(1).atStartOfDay(tenantZone).toInstant().plus(pad))
                .forEach(slot -> result.add(slot.accountId(), slot.scheduledAt()));
        return result;
    }

    /** 计划未设置最小间隔时返回 0，表示不限制。 */
    static int minIntervalOf(PlanSchedule schedule) {
        return schedule.minIntervalMinutes() == null ? 0 : schedule.minIntervalMinutes();
    }

    /** 按去重策略挑选下一个可用稿件：计划内不复用、账号内不复用或允许复用。 */
    private int selectDraft(List<DraftView> drafts, String accountId, String reuse, int nextDraft,
                            Map<String, Set<String>> usedByAccount, Set<String> usedInPlan) {
        if (drafts.isEmpty()) {
            return -1;
        }
        if ("REUSE_ALLOWED".equals(reuse)) {
            return nextDraft % drafts.size();
        }
        Set<String> used = "REUSE_WITHIN_ACCOUNT".equals(reuse)
                ? usedByAccount.getOrDefault(accountId, Set.of()) : usedInPlan;
        for (int i = 0; i < drafts.size(); i++) {
            if (!used.contains(drafts.get(i).id())) {
                return i;
            }
        }
        return -1;
    }

    private static Instant scheduledAt(LocalDateTime local, ZoneId zone, Instant now, boolean immediate) {
        return immediate ? now.truncatedTo(ChronoUnit.MINUTES)
                : PlanExpansion.toInstant(local, zone).truncatedTo(ChronoUnit.MICROS);
    }

    private Conflict timeConflict(LocalDateTime local, Instant time, ZoneId zone, Instant now, boolean immediate) {
        if (!immediate && zone.getRules().getValidOffsets(local).isEmpty()) {
            return new Conflict("INVALID_LOCAL_TIME", "该本地时点落在夏令时跳过区间");
        }
        if (!immediate && time.isBefore(now)) {
            return new Conflict("PAST_TIME", "该时点已过");
        }
        return null;
    }

    private Conflict accountConflict(ChannelAccount account, Instant time, Reservations reservations,
                                     int minIntervalMinutes) {
        if (!"ACTIVE".equals(account.status()) || !"ACTIVE".equals(account.authStatus())) {
            return new Conflict("ACCOUNT_UNAVAILABLE", "账号已归档或授权不可用");
        }
        if (!account.publishEnabled()) {
            return new Conflict("PUBLISH_DISABLED", "发布开关已关闭");
        }
        if (reservations.occupied(account.id(), time)) {
            return new Conflict("SLOT_TAKEN", "该账号在此时点已有发布项");
        }
        Instant neighbor = reservations.tooClose(account.id(), time, minIntervalMinutes);
        if (neighbor != null) {
            return new Conflict("INTERVAL_TOO_SHORT", "与同账号相邻发布项（"
                    + LocalDateTime.ofInstant(neighbor, reservations.displayZone).format(LOCAL) + "）间距 "
                    + Duration.between(neighbor, time).abs().toMinutes() + " 分钟，小于每账号最小间隔 "
                    + minIntervalMinutes + " 分钟");
        }
        if (reservations.used(account.id(), time) >= account.dailyLimit()) {
            return new Conflict("QUOTA_INSUFFICIENT", "账号 " + account.displayName()
                    + " 的当日额度已用尽（上限 " + account.dailyLimit() + "）");
        }
        return null;
    }

    private record QuotaDay(String accountId, LocalDate date) {
    }

    private static final class Reservations {
        private final ZoneId zone;
        private final ZoneId displayZone;
        private final Map<String, TreeSet<Instant>> slotsByAccount = new HashMap<>();
        private final Map<QuotaDay, Integer> days = new HashMap<>();

        Reservations(ZoneId zone, ZoneId displayZone) {
            this.zone = zone;
            this.displayZone = displayZone;
        }

        boolean occupied(String accountId, Instant time) {
            TreeSet<Instant> slots = slotsByAccount.get(accountId);
            return slots != null && slots.contains(time);
        }

        /** 返回与 time 间距小于最小间隔的同账号发布项时点（前或后），没有则返回 null。 */
        Instant tooClose(String accountId, Instant time, int minIntervalMinutes) {
            TreeSet<Instant> slots = slotsByAccount.get(accountId);
            if (slots == null) {
                return null;
            }
            Instant previous = slots.floor(time);
            if (previous != null && PlanExpansion.tooClose(previous, time, minIntervalMinutes)) {
                return previous;
            }
            Instant next = slots.ceiling(time);
            return next != null && PlanExpansion.tooClose(next, time, minIntervalMinutes) ? next : null;
        }

        int used(String accountId, Instant time) {
            return days.getOrDefault(day(accountId, time), 0);
        }

        void add(String accountId, Instant time) {
            slotsByAccount.computeIfAbsent(accountId, id -> new TreeSet<>()).add(time);
            days.merge(day(accountId, time), 1, Integer::sum);
        }

        private QuotaDay day(String accountId, Instant time) {
            return new QuotaDay(accountId, time.atZone(zone).toLocalDate());
        }
    }

    private void verifySkipped(List<Candidate> candidates, List<String> acceptedIds) {
        Set<String> blocked = candidates.stream().filter(c -> !c.conflicts().isEmpty()).map(Candidate::index)
                .collect(Collectors.toSet());
        List<String> accepted = acceptedIds == null ? List.of() : acceptedIds;
        if (accepted.size() != blocked.size() || !blocked.equals(new HashSet<>(accepted))) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "请确认接受预览中的全部冲突候选");
        }
    }

    private Optional<IdempotencyStore.ExistingRecord> findConfirmation(AuthenticatedOperator operator,
                                                                       ConfirmationKey key) {
        if (key == null) {
            return Optional.empty();
        }
        Optional<IdempotencyStore.ExistingRecord> existing = idempotency.find(
                operator.tenantId(), operator.memberId(), key.scopeHash(), key.key());
        if (existing.isPresent() && !existing.get().requestHash().equals(key.requestHash())) {
            throw new BusinessException(ErrorCode.IDEMPOTENCY_KEY_CONFLICT, null);
        }
        return existing;
    }

    private ConfirmResponse replayConfirmation(IdempotencyStore.ExistingRecord existing) {
        if (Integer.valueOf(200).equals(existing.responseStatus())) {
            return read(existing.responseBody(), ConfirmResponse.class);
        }
        ErrorBody error = read(existing.responseBody(), ErrorBody.class);
        throw new BusinessException(ErrorCode.valueOf(error.code()), error.message(), error.hint());
    }

    private PreviewRepository.PreviewRow requirePreview(AuthenticatedOperator operator, String previewId) {
        var row = previews.findPreview(previewId).filter(p -> p.tenantId().equals(operator.tenantId()))
                .orElseThrow(PublishPreviewService::inaccessible);
        guard.requireViewable(operator, row.projectId());
        return row;
    }

    private PublishPlan requirePlan(AuthenticatedOperator operator, String planId) {
        var plan = plans.findById(planId).filter(p -> p.tenantId().equals(operator.tenantId()))
                .orElseThrow(PublishPreviewService::inaccessible);
        guard.requireViewable(operator, plan.projectId());
        return plan;
    }

    private static BusinessException stale(String reason) {
        return new BusinessException(ErrorCode.PREVIEW_STALE, reason, "请重新预览");
    }

    private static BusinessException inaccessible() {
        return new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null);
    }

    private static void requireExecutionMode(PublishPlan plan) {
        if (!List.of("MANUAL", "SERVER_ON_DUE", "PLATFORM_NATIVE", "TERMINAL").contains(plan.mode())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED,
                    "当前可确认人工交付、本地模拟、平台原生定时或终端执行计划");
        }
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private PreviewSnapshot readSnapshot(String json) {
        try {
            JsonNode node = objectMapper.readTree(json);
            if (node.isArray()) {
                List<Candidate> candidates = objectMapper.readValue(json,
                        objectMapper.getTypeFactory().constructCollectionType(List.class, Candidate.class));
                return new PreviewSnapshot(candidates, null, false);
            }
            return objectMapper.treeToValue(node, PreviewSnapshot.class);
        } catch (JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }

    private List<String> readList(String json) {
        try {
            return objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, null);
        }
    }
}

