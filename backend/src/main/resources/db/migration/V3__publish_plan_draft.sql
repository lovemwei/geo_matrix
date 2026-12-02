-- S1 剩余：发布计划（草稿）与不可变版本快照。
-- 设计文档 6 节 publish_plan / publish_preview / publish_item 中，本迁移先落计划本体与版本，
-- 预览与发布项在 S2（预览展开、确认写入）追加；排期规则与候选选择以 JSON 快照保存，
-- 后续确认时按版本冻结，草稿修改不改变已确认排期。
-- 时间戳统一存 UTC：连接会话已强制 +00:00，DATETIME(6) 直接写 UTC 字面值。

CREATE TABLE publish_plan (
    id            CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id     CHAR(36)     NOT NULL,
    project_id    CHAR(36)     NOT NULL,
    name          VARCHAR(128) NOT NULL COMMENT '任务名：客户-业务-批次',
    purpose       VARCHAR(16)  NOT NULL COMMENT 'TRIAL 试发 / PRODUCTION 正式',
    content_type  VARCHAR(16)  NOT NULL COMMENT 'IMAGE_POST 图文 / VIDEO 视频',
    mode          VARCHAR(24)  NOT NULL COMMENT 'SERVER_ON_DUE / PLATFORM_NATIVE / TERMINAL / MANUAL',
    timezone      VARCHAR(64)  NOT NULL COMMENT 'IANA 时区，展开日期与每日时点按此解释',
    status        VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/READY/ACTIVE/PAUSED/STOPPED/COMPLETED',
    revision      INT          NOT NULL DEFAULT 1 COMMENT '草稿版本号，每次修改递增',
    schedule_json JSON         NOT NULL COMMENT '排期规则快照：立即/单次定时/周期',
    selection_json JSON        NOT NULL COMMENT '账号与素材选择快照：分组、账号、配图数、去重策略',
    created_by    CHAR(36)     NOT NULL COMMENT '创建者 tenant_member.id',
    created_at    DATETIME(6)  NOT NULL,
    updated_at    DATETIME(6)  NULL,
    KEY idx_plan_project_status (tenant_id, project_id, status, updated_at),
    KEY idx_plan_project_created (tenant_id, project_id, created_at),
    CONSTRAINT fk_plan_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_plan_project FOREIGN KEY (project_id) REFERENCES client_project (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '发布计划：草稿、排期规则与执行方式';

CREATE TABLE publish_plan_version (
    id         CHAR(36)    NOT NULL PRIMARY KEY COMMENT 'UUID',
    plan_id    CHAR(36)    NOT NULL,
    tenant_id  CHAR(36)    NOT NULL,
    project_id CHAR(36)    NOT NULL,
    revision   INT         NOT NULL,
    snapshot   JSON        NOT NULL COMMENT '该版本的完整计划快照，发布项与预览引用此版本',
    created_by CHAR(36)    NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_plan_version (plan_id, revision),
    KEY idx_plan_version_project (tenant_id, project_id, created_at),
    CONSTRAINT fk_version_plan FOREIGN KEY (plan_id) REFERENCES publish_plan (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '计划版本：不可变快照，供预览、确认与历史重现';
