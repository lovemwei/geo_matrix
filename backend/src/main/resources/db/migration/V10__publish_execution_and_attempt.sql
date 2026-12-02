-- S2 发布执行：发布项认领与执行尝试、人工交付回执（设计文档 §7、§8.5）。
-- 每次执行写一条 attempt，保留回执与错误；发布项自身只留当前状态与最后错误。

ALTER TABLE publish_item
    ADD COLUMN claimed_at  DATETIME(6) NULL COMMENT '被 Worker 认领的时间',
    ADD COLUMN finished_at DATETIME(6) NULL COMMENT '进入终态的时间',
    MODIFY COLUMN last_error VARCHAR(500) NULL;

ALTER TABLE publish_item
    ADD KEY idx_item_due (status, scheduled_at);

CREATE TABLE publish_attempt (
    id           CHAR(36)     NOT NULL PRIMARY KEY,
    item_id      CHAR(36)     NOT NULL,
    tenant_id    CHAR(36)     NOT NULL,
    project_id   CHAR(36)     NOT NULL,
    attempt_no   INT          NOT NULL,
    result       VARCHAR(16)  NOT NULL COMMENT 'SUCCEEDED / FAILED',
    external_id  VARCHAR(128) NULL COMMENT '平台侧标识或人工凭证号',
    receipt_url  VARCHAR(1024) NULL,
    receipt_note VARCHAR(500) NULL,
    error        VARCHAR(500) NULL,
    started_at   DATETIME(6)  NOT NULL,
    finished_at  DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_attempt_no (item_id, attempt_no),
    KEY idx_attempt_project (tenant_id, project_id, finished_at),
    CONSTRAINT fk_pa_item FOREIGN KEY (item_id) REFERENCES publish_item (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '发布尝试：逐次记录结果、回执与错误';
