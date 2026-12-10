package cn.itence.geo.graphics;

import java.time.Instant;

/** 模板布局版本快照：渲染按版本取参数，历史成品仍可追溯到当时的布局。 */
public record ImageTemplateVersion(String id, String templateId, int revision, String layoutJson,
                                   String createdBy, Instant createdAt) {
}
