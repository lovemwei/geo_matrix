package cn.itence.geo.publishing;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import cn.itence.geo.common.auth.OperatorResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 发布记录、人工回执、重试与跳过。 */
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
                                 @Size(max = 128) String externalId) {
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
                        body.externalId()));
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
