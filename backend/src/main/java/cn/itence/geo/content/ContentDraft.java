package cn.itence.geo.content;

import java.time.Instant;

/** 稿件：当前版本号与审核状态，内容存在不可变版本里。 */
public record ContentDraft(String id, String tenantId, String projectId, String title, int currentRevision,
                           Integer approvedRevision, String status, String createdBy, Instant createdAt,
                           Instant updatedAt) {
}
