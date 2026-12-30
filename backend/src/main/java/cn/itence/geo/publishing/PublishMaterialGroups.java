package cn.itence.geo.publishing;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;
import cn.itence.geo.content.ContentService.DraftFields;
import cn.itence.geo.creation.TextResource;
import cn.itence.geo.creation.TextResourceRepository;
import cn.itence.geo.media.MediaAsset;
import cn.itence.geo.media.MediaRepository;
import cn.itence.geo.media.MediaValidation;

@Component
class PublishMaterialGroups {

    private final MediaRepository media;
    private final TextResourceRepository texts;

    PublishMaterialGroups(MediaRepository media, TextResourceRepository texts) {
        this.media = media;
        this.texts = texts;
    }

    Allocation load(PublishPlan plan, PlanSelection selection) {
        if (!"IMAGE_POST".equals(plan.contentType()) || selection.mediaGroupId() == null
                || selection.titleGroupId() == null || selection.topicGroupId() == null
                || selection.descriptionGroupId() == null
                || (selection.contentIds() != null && !selection.contentIds().isEmpty())) {
            throw new BusinessException(ErrorCode.VALIDATION_FAILED, "图文资源组稿须选择图片、标题、话题和描述分组");
        }
        String tenantId = plan.tenantId();
        String projectId = plan.projectId();
        media.findGroup(selection.mediaGroupId())
                .filter(group -> tenantId.equals(group.tenantId()) && projectId.equals(group.projectId()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "图片分组不可访问"));
        List<String> images = media.listAssets(tenantId, projectId, "READY", selection.mediaGroupId(), null).stream()
                .filter(asset -> MediaValidation.isImage(asset.contentType()))
                .sorted(Comparator.comparing(MediaAsset::createdAt).thenComparing(MediaAsset::id))
                .map(MediaAsset::id).toList();
        return new Allocation(images, groupTexts(plan, "TITLE", selection.titleGroupId()),
                groupTexts(plan, "TOPIC", selection.topicGroupId()),
                groupTexts(plan, "DESCRIPTION", selection.descriptionGroupId()),
                selection.imagesPerPost(), selection.mediaReuse());
    }

    private List<String> groupTexts(PublishPlan plan, String kind, String groupId) {
        texts.findGroup(groupId).filter(group -> plan.tenantId().equals(group.tenantId())
                        && plan.projectId().equals(group.projectId()) && kind.equals(group.kind()))
                .orElseThrow(() -> new BusinessException(ErrorCode.RESOURCE_NOT_ACCESSIBLE, "文本分组不可访问"));
        // 组稿按分组取，不按分类过滤：分类只影响页面维护视角
        return texts.list(plan.tenantId(), plan.projectId(), kind, null, groupId, null, "ACTIVE").stream()
                .sorted(Comparator.comparing(TextResource::createdAt).thenComparing(TextResource::id))
                .map(TextResource::content).filter(text -> !"TOPIC".equals(kind) || !"#".equals(text))
                .toList();
    }

    static final class Allocation {
        private final List<String> images;
        private final List<String> titles;
        private final List<String> topics;
        private final List<String> descriptions;
        private final int imagesPerPost;
        private final String reuse;
        private final Map<String, List<String>> byAccount = new HashMap<>();
        private final Set<String> assigned = new HashSet<>();
        private int nextImage;
        private int draftCount;

        Allocation(List<String> images, List<String> titles, List<String> topics, List<String> descriptions,
                   int imagesPerPost, String reuse) {
            this.images = images;
            this.titles = titles;
            this.topics = topics;
            this.descriptions = descriptions;
            this.imagesPerPost = imagesPerPost;
            this.reuse = reuse;
        }

        boolean hasText() {
            return !titles.isEmpty() && !topics.isEmpty() && !descriptions.isEmpty();
        }

        int availableImages() {
            return images.size();
        }

        int remainingImages() {
            return images.size() - assigned.size();
        }

        int availableFor(String accountId) {
            if ("REUSE_ALLOWED".equals(reuse)) {
                return images.size();
            }
            return byAccount.containsKey(accountId) ? imagesPerPost : images.size() - nextImage;
        }

        DraftFields allocate(String accountId) {
            List<String> selected = switch (reuse) {
                case "REUSE_ALLOWED" -> images.subList(0, imagesPerPost);
                case "REUSE_WITHIN_ACCOUNT" -> byAccount.computeIfAbsent(accountId, id -> takeImages());
                default -> takeImages();
            };
            assigned.addAll(selected);
            int index = draftCount++;
            return new DraftFields(titles.get(index % titles.size()), List.of(topics.get(index % topics.size())),
                    descriptions.get(index % descriptions.size()), List.copyOf(selected), null);
        }

        private List<String> takeImages() {
            List<String> selected = images.subList(nextImage, nextImage + imagesPerPost);
            nextImage += imagesPerPost;
            return selected;
        }
    }
}
