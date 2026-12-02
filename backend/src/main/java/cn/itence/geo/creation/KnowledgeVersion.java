package cn.itence.geo.creation;

import java.time.Instant;

/** 知识库历史版本。 */
public record KnowledgeVersion(String id, String baseId, int versionNo, String snapshotJson,
                               String createdBy, Instant createdAt) {
}
