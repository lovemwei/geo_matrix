package cn.itence.geo.graphics;

import java.time.Instant;

/** 模板制图的模板：画布规格与当前布局版本，布局正文按版本不可变保存。 */
public record ImageTemplate(String id, String tenantId, String projectId, String name, int width, int height,
                            String status, int revision, String createdBy, Instant createdAt, Instant updatedAt) {
}
