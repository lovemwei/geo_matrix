package cn.itence.geo.publishing;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.core.io.InputStreamResource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import cn.itence.geo.common.auth.OperatorResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 发布记录、人工回执、批量回执、对账、凭证与重试跳过。 */
@RestController
@RequestMapping("/api/v1")
public class PublishRecordController {

    private final PublishExecutionService service;
    private final PublishRecordQuery query;
    private final ManualDeliveryService manualDelivery;
    private final OperatorResolver operators;

    public PublishRecordController(PublishExecutionService service, PublishRecordQuery query,
                                   ManualDeliveryService manualDelivery,
                                   OperatorResolver operators) {
        this.service = service;
        this.query = query;
        this.manualDelivery = manualDelivery;
        this.operators = operators;
    }

    public record ReceiptRequest(@NotBlank @Pattern(regexp = "^(SUCCEEDED|FAILED)$") String result,
                                 @Size(max = 1024) String receiptUrl,
                                 @Size(max = 500) String note,
                                 @Size(max = 128) String externalId, Instant publishedAt) {
    }

    public record BatchReceiptRequest(@NotEmpty List<String> itemIds, @Valid @NotNull ReceiptRequest receipt) {
    }

    public record ReconcileRequest(@NotBlank @Pattern(regexp = "^(SUCCEEDED|FAILED)$") String conclusion,
                                   @Size(max = 500) String reason,
                                   @Size(max = 128) String externalId,
                                   @Size(max = 1024) String receiptUrl, Instant publishedAt) {
    }

    public record BatchReconcileItem(@NotBlank String itemId,
                                     @NotBlank @Pattern(regexp = "^(SUCCEEDED|FAILED)$") String conclusion,
                                     @Size(max = 500) String reason,
                                     @Size(max = 128) String externalId,
                                     @Size(max = 1024) String receiptUrl, Instant publishedAt) {
    }

    public record BatchReconcileRequest(@NotEmpty @Size(max = 100) List<@Valid BatchReconcileItem> items) {
    }

    public record BatchRetryRequest(@NotEmpty @Size(max = 100) List<@NotBlank String> itemIds) {
    }

    public record ExportRequest(@NotBlank String projectId, @NotNull LocalDate from, @NotNull LocalDate to) {
    }

    @GetMapping("/workbench")
    public PublishRecordQuery.Workbench workbench(@RequestParam String projectId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            HttpServletRequest request) {
        return query.workbench(operators.require(request), projectId, date);
    }

    @GetMapping("/publish-records")
    public List<PublishExecutionService.RecordView> records(@RequestParam String projectId,
            @RequestParam(required = false) String status, @RequestParam(required = false) String contentType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) PreviewRepository.RecordBucket bucket,
            @RequestParam(required = false) String beforeId, @RequestParam(defaultValue = "200") int limit,
            HttpServletRequest request) {
        return query.records(operators.require(request), projectId, status, contentType, date, bucket, beforeId, limit);
    }

    @PostMapping("/delivery-exports")
    public ResponseEntity<byte[]> export(@Valid @RequestBody ExportRequest body, HttpServletRequest request) {
        byte[] csv = query.export(operators.require(request), body.projectId(), body.from(), body.to());
        String filename = "delivery-" + body.from() + "-" + body.to() + ".csv";
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(csv);
    }

    @GetMapping("/publish-items/{id}/materials")
    public void materials(@PathVariable String id, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        var materials = manualDelivery.prepare(operators.require(request), id);
        Path archive = Files.createTempFile("geo-publish-", ".zip");
        try {
            try (OutputStream output = Files.newOutputStream(archive)) {
                manualDelivery.write(materials, output);
            }
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                    ContentDisposition.attachment().filename(materials.filename()).build().toString());
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setContentLengthLong(Files.size(archive));
            Files.copy(archive, response.getOutputStream());
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    @PostMapping("/publish-items/{id}/receipt")
    public PublishExecutionService.RecordView receipt(@PathVariable String id,
                                                      @Valid @RequestBody ReceiptRequest body,
                                                      HttpServletRequest request) {
        return service.receipt(operators.require(request), id,
                new PublishExecutionService.ReceiptCommand(body.result(), body.receiptUrl(), body.note(),
                        body.externalId(), body.publishedAt()));
    }

    @PostMapping("/publish-items/batch-receipt")
    public List<PublishExecutionService.RecordView> batchReceipt(@Valid @RequestBody BatchReceiptRequest body,
            HttpServletRequest request) {
        var command = new PublishExecutionService.ReceiptCommand(body.receipt().result(), body.receipt().receiptUrl(),
                body.receipt().note(), body.receipt().externalId(), body.receipt().publishedAt());
        return service.batchReceipt(operators.require(request), body.itemIds(), command);
    }

    @PostMapping("/publish-items/{id}/reconcile")
    public PublishExecutionService.RecordView reconcile(@PathVariable String id,
            @Valid @RequestBody ReconcileRequest body, HttpServletRequest request) {
        return service.reconcile(operators.require(request), id, body.conclusion(), body.reason(), body.externalId(),
                body.receiptUrl(), body.publishedAt());
    }

    /** 批量对账：对多条待确认项逐条核对。 */
    @PostMapping("/publish-items/batch-reconcile")
    public List<PublishExecutionService.RecordView> batchReconcile(@Valid @RequestBody BatchReconcileRequest body,
            HttpServletRequest request) {
        List<PublishExecutionService.BatchReconcileItem> items = body.items().stream()
                .map(item -> new PublishExecutionService.BatchReconcileItem(item.itemId(), item.conclusion(),
                        item.reason(), item.externalId(), item.receiptUrl(), item.publishedAt()))
                .toList();
        return service.batchReconcile(operators.require(request), items);
    }

    /** 批量重试：对多条失败或等待重试项重新排队。 */
    @PostMapping("/publish-items/batch-retry")
    public List<PublishExecutionService.RecordView> batchRetry(@Valid @RequestBody BatchRetryRequest body,
            HttpServletRequest request) {
        return service.batchRetry(operators.require(request), body.itemIds());
    }

    @PostMapping("/publish-items/{id}/evidence")
    public PublishExecutionService.EvidenceView evidence(@PathVariable String id,
            @RequestParam @Pattern(regexp = "^(SEARCH|PUBLISH_RECEIPT)$") String kind,
            @RequestParam(required = false) @Size(max = 255) String keyword,
            @RequestParam(required = false) @Size(max = 32) String channel,
            @RequestParam(required = false) @Size(max = 64) String region,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant capturedAt,
            @RequestParam(required = false) @Pattern(regexp = "^(MANUAL|PLATFORM)$") String source,
            @RequestParam(required = false) @Size(max = 500) String note,
            @RequestPart(required = false) MultipartFile screenshot,
            HttpServletRequest request) throws IOException {
        byte[] bytes = screenshot == null ? null : screenshot.getBytes();
        return service.addEvidence(operators.require(request), id,
                new PublishExecutionService.EvidenceInput(kind, keyword, channel, region, capturedAt,
                        source == null ? "MANUAL" : source, note, bytes,
                        screenshot == null ? null : screenshot.getContentType()));
    }

    @GetMapping("/publish-items/{id}/evidence")
    public List<PublishExecutionService.EvidenceView> evidenceList(@PathVariable String id, HttpServletRequest request) {
        return service.listEvidence(operators.require(request), id);
    }

    @GetMapping("/publish-evidence/{id}/download")
    public ResponseEntity<InputStreamResource> downloadEvidence(@PathVariable String id,
            HttpServletRequest request) {
        var evidence = service.evidenceDownload(operators.require(request), id);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(evidence.filename()).build().toString())
                .body(new InputStreamResource(evidence.stream()));
    }

    @DeleteMapping("/publish-evidence/{id}")
    public Map<String, Object> deleteEvidence(@PathVariable String id, HttpServletRequest request) {
        service.deleteEvidence(operators.require(request), id);
        return Map.of("deleted", true);
    }

    @PostMapping("/publish-items/{id}/retry")
    public PublishExecutionService.RecordView retry(@PathVariable String id, HttpServletRequest request) {
        return service.retry(operators.require(request), id);
    }

    @PostMapping("/publish-items/{id}/skip")
    public PublishExecutionService.RecordView skip(@PathVariable String id, HttpServletRequest request) {
        return service.skip(operators.require(request), id);
    }
}
