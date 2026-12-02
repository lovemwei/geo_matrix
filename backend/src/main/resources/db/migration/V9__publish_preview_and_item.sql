-- S2 预览与确认：预览快照 + 确认后的发布项（设计文档 §8.3、§8.4）。
-- 预览固化展开结果与冲突；确认在一个事务里建发布项、占当日额度，重复提交由唯一键与幂等头兜底。

CREATE TABLE publish_preview (
    id               CHAR(36)    NOT NULL PRIMARY KEY,
    tenant_id        CHAR(36)    NOT NULL,
    project_id       CHAR(36)    NOT NULL,
    plan_id          CHAR(36)    NOT NULL,
    plan_revision    INT         NOT NULL COMMENT '生成预览时的计划版本，确认时需与当前一致',
    timezone         VARCHAR(64) NOT NULL,
    status           VARCHAR(16) NOT NULL COMMENT 'READY / CONFIRMED / EXPIRED',
    candidate_count  INT         NOT NULL,
    conflict_count   INT         NOT NULL,
    candidates       JSON        NOT NULL COMMENT '候选快照：时点、账号、稿件、冲突标记',
    created_by       CHAR(36)    NOT NULL,
    created_at       DATETIME(6) NOT NULL,
    expires_at       DATETIME(6) NOT NULL,
    KEY idx_pp_plan (plan_id, created_at),
    CONSTRAINT fk_pp_plan FOREIGN KEY (plan_id) REFERENCES publish_plan (id),
    CONSTRAINT fk_pp_project FOREIGN KEY (project_id) REFERENCES client_project (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '发布预览：展开候选与冲突，确认前可重复查看';

CREATE TABLE publish_item (
    id                 CHAR(36)    NOT NULL PRIMARY KEY,
    tenant_id          CHAR(36)    NOT NULL,
    project_id         CHAR(36)    NOT NULL,
    plan_id            CHAR(36)    NOT NULL,
    preview_id         CHAR(36)    NOT NULL,
    draft_id           CHAR(36)    NOT NULL,
    draft_revision_id  CHAR(36)    NOT NULL COMMENT '引用已审稿件版本',
    draft_version      INT         NOT NULL,
    channel_account_id CHAR(36)    NOT NULL,
    content_type       VARCHAR(16) NOT NULL,
    scheduled_at       DATETIME(6) NOT NULL COMMENT 'UTC 时点',
    scheduled_local    DATETIME(6) NOT NULL COMMENT '计划时区本地字面值',
    timezone           VARCHAR(64) NOT NULL,
    status             VARCHAR(16) NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / FAILED / SKIPPED',
    attempts           INT         NOT NULL DEFAULT 0,
    last_error         VARCHAR(255) NULL,
    created_at         DATETIME(6) NOT NULL,
    updated_at         DATETIME(6) NULL,
    UNIQUE KEY uk_item_slot (plan_id, channel_account_id, scheduled_at),
    KEY idx_item_record (tenant_id, project_id, scheduled_at, status),
    CONSTRAINT fk_pi_plan FOREIGN KEY (plan_id) REFERENCES publish_plan (id),
    CONSTRAINT fk_pi_preview FOREIGN KEY (preview_id) REFERENCES publish_preview (id),
    CONSTRAINT fk_pi_account FOREIGN KEY (channel_account_id) REFERENCES channel_account (id),
    CONSTRAINT fk_pi_draft FOREIGN KEY (draft_id) REFERENCES content_draft (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '发布项：确认后排期生成的执行单元，引用稿件版本与账号';
