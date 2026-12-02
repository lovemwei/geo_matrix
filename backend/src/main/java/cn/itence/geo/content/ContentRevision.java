package cn.itence.geo.content;

import java.time.Instant;
import java.util.List;

/** 稿件版本快照：审核与发布引用具体版本。 */
public record ContentRevision(String id, String draftId, int versionNo, String title, List<String> topics,
                              String description, List<String> mediaIds, String promotionArea,
                              String contentHash, String createdBy, Instant createdAt) {
}
