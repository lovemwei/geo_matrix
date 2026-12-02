package cn.itence.geo.content;

import java.time.Instant;

/** 审核记录：结论、理由、审批人与时间。 */
public record ContentReview(String id, String draftId, String revisionId, int revisionNo, String decision,
                            String reason, String reviewerId, Instant createdAt) {
}
