package cn.itence.geo.publishing;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import cn.itence.geo.channel.ChannelRepository;
import cn.itence.geo.common.audit.AuditRecorder;
import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.project.ProjectAccessGuard;
import cn.itence.geo.publishing.PreviewRepository.ItemDetail;
import cn.itence.geo.publishing.PreviewRepository.ItemRow;
import cn.itence.geo.publishing.PreviewRepository.RecordBucket;
import cn.itence.geo.publishing.PreviewRepository.RecordFilter;

@Component
public class PublishRecordQuery {

    private static final int EXPORT_LIMIT = 1000;
    private static final String DATE_BASIS = "CONFIRMED_OR_SCHEDULED";
    private final PreviewRepository items;
    private final ChannelRepository channels;
    private final ProjectAccessGuard guard;
    private final AuditRecorder audit;

    public PublishRecordQuery(PreviewRepository items, ChannelRepository channels, ProjectAccessGuard guard,
                              AuditRecorder audit) {
        this.items = items;
        this.channels = channels;
        this.guard = guard;
        this.audit = audit;
    }

    public record Workbench(LocalDate date, String timezone, Map<RecordBucket, Long> counts,
                            List<ItemDetail> recent, long availableAccounts, long unavailableAccounts) {
    }

    @Transactional(readOnly = true)
    public Workbench workbench(AuthenticatedOperator operator, String projectId, LocalDate date) {
        var project = guard.requireViewable(operator, projectId);
        ZoneId zone = ZoneId.of(channels.tenantTimezone(operator.tenantId()));
        LocalDate selected = date == null ? LocalDate.now(zone) : date;
        RecordFilter filter = filter(operator, project.id(), zone, selected, selected, null, null, null);
        var accounts = channels.listAccounts(operator.tenantId(), project.id(), null, null, null, null);
        long available = accounts.stream().filter(account -> "ACTIVE".equals(account.status())
                && "ACTIVE".equals(account.authStatus()) && account.publishEnabled()).count();
        return new Workbench(selected, zone.getId(), items.countDetails(filter), items.listDetails(filter, null, 5),
                available, accounts.size() - available);
    }

    @Transactional(readOnly = true)
    public List<PublishExecutionService.RecordView> records(AuthenticatedOperator operator, String projectId,
            String status, String contentType, LocalDate date, RecordBucket bucket, String beforeId, int limit) {
        var project = guard.requireViewable(operator, projectId);
        if (limit < 1 || limit > 200) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "每页记录数须在 1 至 200 之间");
        }
        ItemRow before = beforeId == null ? null : items.findItem(beforeId)
                .filter(row -> operator.tenantId().equals(row.tenantId()) && project.id().equals(row.projectId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_FAILED, "分页游标无效"));
        ZoneId zone = date == null ? null : ZoneId.of(channels.tenantTimezone(operator.tenantId()));
        RecordFilter filter = filter(operator, project.id(), zone, date, date, blankToNull(status),
                blankToNull(contentType), bucket);
        return items.listDetails(filter, before, limit).stream()
                .map(detail -> new PublishExecutionService.RecordView(detail, items.listAttempts(detail.id())))
                .toList();
    }

    public byte[] export(AuthenticatedOperator operator, String projectId, LocalDate from, LocalDate to) {
        var project = guard.requireReviewer(operator, projectId);
        long days = ChronoUnit.DAYS.between(from, to);
        if (days < 0 || days >= 31) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "导出日期范围须为 1 至 31 天");
        }
        ZoneId zone = ZoneId.of(channels.tenantTimezone(operator.tenantId()));
        RecordFilter filter = filter(operator, project.id(), zone, from, to, null, null, null);
        List<ItemDetail> rows = items.listDetails(filter, null, EXPORT_LIMIT + 1);
        if (rows.size() > EXPORT_LIMIT) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "导出超过 1000 条，请缩小日期范围");
        }

        StringBuilder csv = new StringBuilder("\uFEFF");
        appendCsvRow(csv, "项目", project.displayName() == null ? project.name() : project.displayName(),
                "起始日期", from, "结束日期", to, "时区", zone.getId());
        appendCsvRow(csv, "日期口径", "已发布按回执确认日期，其他状态按计划日期");
        appendCsvRow(csv, "来源", "状态", "数量");
        Map<List<String>, Integer> counts = new LinkedHashMap<>();
        for (ItemDetail row : rows) {
            counts.merge(List.of(source(row), row.status()), 1, Integer::sum);
        }
        counts.forEach((key, count) -> appendCsvRow(csv, key.get(0), key.get(1), count));
        csv.append("\r\n");
        appendCsvRow(csv, "发布项 ID", "计划", "用途", "来源", "稿件标题", "账号", "渠道", "状态", "计划时间",
                "回执确认时间", "实际发布时间", "作品 ID", "发布凭证链接", "搜索凭证数");
        for (ItemDetail row : rows) {
            appendCsvRow(csv, row.id(), row.planName(), "TRIAL".equals(row.purpose()) ? "试发" : "正式",
                    source(row), row.draftTitle(), row.accountName(), row.channel(), row.status(),
                    row.scheduledAt().atZone(zone).toOffsetDateTime(),
                    "SUCCEEDED".equals(row.status()) && row.finishedAt() != null
                            ? row.finishedAt().atZone(zone).toOffsetDateTime() : null,
                    row.publishedAt() == null ? null : row.publishedAt().atZone(zone).toOffsetDateTime(),
                    row.externalId(), row.receiptUrl(), row.searchEvidenceCount());
        }
        audit.record(new AuditRecorder.AuditEntry(operator.tenantId(), operator.memberId(), "delivery.export",
                "client_project", project.id(), null, Map.of("from", from.toString(), "to", to.toString(),
                "timezone", zone.getId(), "dateBasis", DATE_BASIS, "itemCount", rows.size())));
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private RecordFilter filter(AuthenticatedOperator operator, String projectId, ZoneId zone, LocalDate from,
                                LocalDate to, String status, String contentType, RecordBucket bucket) {
        if (from != null && (from.getYear() < 1001 || to.getYear() > 9998)) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "日期超出支持范围");
        }
        return new RecordFilter(operator.tenantId(), projectId,
                from == null ? null : from.atStartOfDay(zone).toInstant(),
                to == null ? null : to.plusDays(1).atStartOfDay(zone).toInstant(), status, contentType, bucket);
    }

    private static String source(ItemDetail row) {
        return switch (row.mode()) {
            case "MANUAL" -> "人工交付";
            case "PLATFORM_NATIVE" -> "平台原生定时";
            case "TERMINAL" -> "终端执行";
            case "SERVER_ON_DUE" -> "服务端到点（本地模拟）";
            default -> "未知执行方式";
        };
    }

    private static void appendCsvRow(StringBuilder csv, Object... values) {
        String separator = "";
        for (Object value : values) {
            String cell = value == null ? "" : value.toString();
            String leading = cell.stripLeading();
            csv.append(separator).append('"');
            if ((!leading.isEmpty() && "=+-@＝＋－＠".indexOf(leading.charAt(0)) >= 0)
                    || (!cell.isEmpty() && "\t\r\n".indexOf(cell.charAt(0)) >= 0)) {
                csv.append('\'');
            }
            csv.append(cell.replace("\"", "\"\"")).append('"');
            separator = ",";
        }
        csv.append("\r\n");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
