package cn.itence.geo.creation;

import java.time.Instant;

/** 提示词版本：正文与变量，引用保持旧版本可查。 */
public record PromptVersion(String id, String templateId, int versionNo, String body, String variablesJson,
                            String createdBy, Instant createdAt) {
}
