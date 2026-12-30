package cn.itence.geo.media;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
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
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** 素材与分组接口。上传分两步：先登记并取签名地址，直传完成后再校验入库。 */
@RestController
@RequestMapping("/api/v1")
public class MediaController {

    private final MediaService service;
    private final OperatorResolver operators;

    public MediaController(MediaService service, OperatorResolver operators) {
        this.service = service;
        this.operators = operators;
    }

    public record CreateUploadRequest(
            @NotBlank String projectId,
            @NotBlank @Size(max = 255) String fileName,
            @NotBlank String contentType,
            @Positive long sizeBytes) {
    }

    public record CompleteUploadRequest(@Size(max = 64) String checksum) {
    }

    public record UpdateAssetRequest(@Size(max = 36) String groupId, Boolean archive) {
    }

    public record CreateGroupRequest(@NotBlank String projectId, @NotBlank @Size(max = 64) String name) {
    }

    public record BatchRegenerateRequest(@NotBlank String projectId,
                                         @NotEmpty @Size(max = 100) List<@NotBlank String> assetIds) {
    }

    public record BatchDownloadRequest(@NotBlank String projectId,
                                       @NotEmpty @Size(max = 50) List<@NotBlank String> assetIds) {
    }

    @PostMapping("/media-assets/uploads")
    public ResponseEntity<MediaService.UploadTicket> createUpload(@Valid @RequestBody CreateUploadRequest request,
                                                                  HttpServletRequest httpRequest) {
        MediaService.UploadTicket ticket = service.createUpload(operators.require(httpRequest),
                request.projectId(), request.fileName(), request.contentType(), request.sizeBytes());
        return ResponseEntity.status(201).body(ticket);
    }

    @PostMapping("/media-assets/uploads/{id}/complete")
    public MediaService.AssetResponse complete(@PathVariable String id,
                                               @RequestBody(required = false) CompleteUploadRequest request,
                                               HttpServletRequest httpRequest) {
        return service.complete(operators.require(httpRequest), id,
                request == null ? null : request.checksum());
    }

    /** 经 API 中转上传，避开桶跨域配置；与直传共用同一校验。 */
    @PostMapping(value = "/media-assets/{id}/content", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public MediaService.AssetResponse uploadContent(@PathVariable String id,
                                                    @RequestPart("file") MultipartFile file,
                                                    HttpServletRequest httpRequest) {
        return service.uploadDirect(operators.require(httpRequest), id, file);
    }

    @PostMapping("/media-assets/{id}/variants")
    public List<MediaService.VariantResponse> regenerateVariants(@PathVariable String id,
                                                                 HttpServletRequest request) {
        return service.regenerateVariants(operators.require(request), id);
    }

    @GetMapping("/media-assets/{id}/variants")
    public List<MediaService.VariantResponse> variants(@PathVariable String id, HttpServletRequest request) {
        return service.listVariants(operators.require(request), id);
    }

    @GetMapping("/media-assets/{id}/download")
    public MediaService.DownloadLink download(@PathVariable String id,
                                              @RequestParam(required = false) String kind,
                                              HttpServletRequest request) {
        return service.downloadUrl(operators.require(request), id, kind);
    }

    /** 缩略图字节：列表与组稿预览直接内联显示，不走跨域直连桶。 */
    @GetMapping("/media-assets/{id}/thumbnail")
    public ResponseEntity<byte[]> thumbnail(@PathVariable String id, HttpServletRequest request) {
        MediaService.Thumbnail thumbnail = service.thumbnail(operators.require(request), id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(thumbnail.contentType()))
                .header("Cache-Control", "private, max-age=300")
                .body(thumbnail.bytes());
    }

    /**
     * 素材列表：游标分页。beforeId 传上一页最后一条的 id，limit 为 1～200（默认 200）。
     * 返回列表满页时继续翻页，不返回总数以避免大表计数。
     */
    @GetMapping("/media-assets")
    public List<MediaService.AssetResponse> list(@RequestParam String projectId,
                                                 @RequestParam(required = false) String status,
                                                 @RequestParam(required = false) String groupId,
                                                 @RequestParam(required = false) String source,
                                                 @RequestParam(required = false) String name,
                                                 @RequestParam(required = false) String beforeId,
                                                 @RequestParam(defaultValue = "200") int limit,
                                                 HttpServletRequest request) {
        return service.list(operators.require(request), projectId, status, groupId, source, name, beforeId, limit);
    }

    /** 批量重算派生：逐条隔离失败，返回成功、跳过与失败明细。 */
    @PostMapping("/media-assets/variants/regenerate")
    public MediaService.BatchRegenerateResult regenerateBatch(@Valid @RequestBody BatchRegenerateRequest request,
                                                              HttpServletRequest httpRequest) {
        return service.regenerateBatch(operators.require(httpRequest), request.projectId(), request.assetIds());
    }

    /** 批量打包下载：先校验归属、状态与总量，ZIP 完整写好后一次性回写，避免中途失败产出损坏包。 */
    @PostMapping("/media-assets/batch-download")
    public void batchDownload(@Valid @RequestBody BatchDownloadRequest request, HttpServletRequest httpRequest,
                              HttpServletResponse response) throws IOException {
        MediaService.BatchPackage bundle = service.prepareBatchDownload(operators.require(httpRequest),
                request.projectId(), request.assetIds());
        Path zip = service.buildBatchFile(bundle);
        try {
            response.setContentType("application/zip");
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                    .filename(bundle.filename(), StandardCharsets.UTF_8).build().toString());
            response.setContentLengthLong(Files.size(zip));
            try (InputStream input = Files.newInputStream(zip)) {
                input.transferTo(response.getOutputStream());
            }
            response.flushBuffer();
        } finally {
            try {
                Files.deleteIfExists(zip);
            } catch (IOException cleanup) {
                // 响应可能已提交，清理失败不影响结果
            }
        }
    }

    @PatchMapping("/media-assets/{id}")
    public MediaService.AssetResponse update(@PathVariable String id,
                                             @RequestBody UpdateAssetRequest request,
                                             HttpServletRequest httpRequest) {
        return service.update(operators.require(httpRequest), id, request.groupId(),
                Boolean.TRUE.equals(request.archive()));
    }

    @GetMapping("/media-groups")
    public List<MediaService.GroupResponse> listGroups(@RequestParam String projectId,
                                                       HttpServletRequest request) {
        return service.listGroups(operators.require(request), projectId);
    }

    @PostMapping("/media-groups")
    public ResponseEntity<MediaService.GroupResponse> createGroup(@Valid @RequestBody CreateGroupRequest request,
                                                                  HttpServletRequest httpRequest) {
        return ResponseEntity.status(201).body(service.createGroup(operators.require(httpRequest),
                request.projectId(), request.name()));
    }
}
