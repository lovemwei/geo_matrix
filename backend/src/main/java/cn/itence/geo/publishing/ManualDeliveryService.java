package cn.itence.geo.publishing;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import cn.itence.geo.common.auth.AuthenticatedOperator;
import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.content.ContentRepository;
import cn.itence.geo.media.MediaAsset;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.media.MediaStorage;
import cn.itence.geo.project.ProjectAccessGuard;

@Component
public class ManualDeliveryService {

    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private final PreviewRepository items;
    private final PublishPlanRepository plans;
    private final ContentRepository contents;
    private final MediaRepository media;
    private final MediaStorage storage;
    private final ProjectAccessGuard guard;
    private final ObjectMapper objectMapper;

    public ManualDeliveryService(PreviewRepository items, PublishPlanRepository plans, ContentRepository contents,
                                 MediaRepository media, MediaStorage storage, ProjectAccessGuard guard,
                                 ObjectMapper objectMapper) {
        this.items = items;
        this.plans = plans;
        this.contents = contents;
        this.media = media;
        this.storage = storage;
        this.guard = guard;
        this.objectMapper = objectMapper;
    }

    record PackageContents(String filename, String copy, List<MediaAsset> assets) {
    }

    PackageContents prepare(AuthenticatedOperator operator, String itemId) {
        var item = items.findItem(itemId).filter(row -> operator.tenantId().equals(row.tenantId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        guard.requireViewable(operator, item.projectId());
        var plan = plans.findById(item.planId())
                .filter(row -> item.tenantId().equals(row.tenantId()) && item.projectId().equals(row.projectId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, null));
        if (!"MANUAL".equals(plan.mode())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "仅人工交付发布项可下载素材包");
        }

        var revision = contents.findRevision(item.tenantId(), item.projectId(), item.draftRevisionId())
                .filter(row -> item.draftId().equals(row.draftId()) && item.draftVersion() == row.versionNo())
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "排期稿件版本不可访问"));
        List<MediaAsset> assets = new ArrayList<>();
        for (String assetId : readList(revision.mediaIdsJson())) {
            MediaAsset asset = media.findAsset(assetId)
                    .filter(row -> item.tenantId().equals(row.tenantId()) && item.projectId().equals(row.projectId()))
                    .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "排期素材不可访问"));
            if (!List.of("READY", "ARCHIVED").contains(asset.status())) {
                throw new BusinessException(ErrorCode.CONFLICT, "排期素材尚不可下载");
            }
            assets.add(asset);
        }

        String copy = "标题\n%s\n\n话题\n%s\n\n正文\n%s\n".formatted(revision.title(),
                String.join("\n", readList(revision.topicsJson())), revision.description());
        if (revision.promotionArea() != null && !revision.promotionArea().isBlank()) {
            copy += "\n推广区域\n" + revision.promotionArea() + "\n";
        }
        return new PackageContents("publish-" + item.id() + ".zip", copy, List.copyOf(assets));
    }

    void write(PackageContents materials, OutputStream output) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(output, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("稿件.txt"));
            zip.write(materials.copy().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();

            int index = 0;
            for (MediaAsset asset : materials.assets()) {
                String extension = switch (asset.contentType()) {
                    case "image/jpeg" -> "jpg";
                    case "image/png" -> "png";
                    case "image/webp" -> "webp";
                    case "video/mp4" -> "mp4";
                    case "video/quicktime" -> "mov";
                    default -> throw new BusinessException(ErrorCode.CONFLICT, "排期素材格式不可下载");
                };
                String name = String.format(Locale.ROOT, "media/%02d.%s", ++index, extension);
                try (InputStream file = storage.openStream(asset.objectKey())) {
                    zip.putNextEntry(new ZipEntry(name));
                    if (file.transferTo(zip) != asset.sizeBytes()) {
                        throw new BusinessException(ErrorCode.MEDIA_STORAGE_UNAVAILABLE, "排期素材大小与入库记录不一致");
                    }
                    zip.closeEntry();
                }
            }
        }
    }

    private List<String> readList(String json) {
        try {
            return objectMapper.readValue(json, STRING_LIST);
        } catch (JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "排期稿件版本无法读取");
        }
    }
}
