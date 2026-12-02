-- S3 执行保障与 S4 交付凭证（设计文档 §8.5 原子认领与提交、§9.1 租约、§9.3 核验交付）。
-- 发布项增加租约代数、发送许可、实际发布时间与重试时间；尝试记录增加事件标识用于去重；
-- 新增发布凭证与渠道事件表，凭证区分发布回执与搜索截图。

ALTER TABLE publish_item
    ADD COLUMN lease_owner         VARCHAR(64)  NULL COMMENT '认领者标识（worker / 设备）',
    ADD COLUMN lease_epoch         INT          NOT NULL DEFAULT 0 COMMENT '租约代数，每次认领递增',
    ADD COLUMN lease_expires_at    DATETIME(6)  NULL COMMENT '租约到期时间',
    ADD COLUMN external_business_key VARCHAR(128) NULL COMMENT '发送许可锁定的稳定外部业务键',
    ADD COLUMN dispatched_at       DATETIME(6)  NULL COMMENT '首次发放发送许可的时间',
    ADD COLUMN published_at        DATETIME(6)  NULL COMMENT '实际发布时间（平台确认或人工凭证）',
    ADD COLUMN retry_after         DATETIME(6)  NULL COMMENT '等待重试的下次检查时间';

ALTER TABLE publish_attempt
    MODIFY COLUMN finished_at DATETIME(6) NULL COMMENT '进入结果态的时间，租约与发送许可阶段为空',
    ADD COLUMN event_id   VARCHAR(128) NULL COMMENT '渠道事件标识，用于回执与回调去重',
    ADD COLUMN channel    VARCHAR(32)  NULL,
    ADD COLUMN lease_epoch INT         NULL,
    ADD UNIQUE KEY uk_attempt_event (item_id, event_id);

CREATE TABLE publish_evidence (
    id          CHAR(36)    NOT NULL PRIMARY KEY,
    tenant_id   CHAR(36)    NOT NULL,
    project_id  CHAR(36)    NOT NULL,
    item_id     CHAR(36)    NOT NULL,
    kind        VARCHAR(16) NOT NULL COMMENT 'PUBLISH_RECEIPT / SEARCH',
    keyword     VARCHAR(255) NULL COMMENT '搜索关键词',
    channel     VARCHAR(32)  NULL,
    region      VARCHAR(64)  NULL,
    captured_at DATETIME(6)  NULL COMMENT '凭证采集时间',
    source      VARCHAR(32)  NOT NULL COMMENT 'MANUAL / PLATFORM',
    note        VARCHAR(500) NULL,
    object_key  VARCHAR(512) NULL COMMENT '截图对象键',
    created_by  CHAR(36)    NOT NULL,
    created_at  DATETIME(6) NOT NULL,
    KEY idx_pe_item (item_id, kind),
    KEY idx_pe_project (tenant_id, project_id, captured_at),
    CONSTRAINT fk_pe_item FOREIGN KEY (item_id) REFERENCES publish_item (id),
    CONSTRAINT fk_pe_project FOREIGN KEY (project_id) REFERENCES client_project (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '发布凭证：发布回执与搜索截图分开存放，保留来源与采集时间';

CREATE TABLE channel_event (
    id          CHAR(36)    NOT NULL PRIMARY KEY,
    event_id    VARCHAR(128) NOT NULL COMMENT '渠道稳定事件标识',
    tenant_id   CHAR(36)    NOT NULL,
    item_id     CHAR(36)    NULL,
    channel     VARCHAR(32)  NOT NULL,
    payload     JSON         NULL,
    received_at DATETIME(6)  NOT NULL,
    processed   TINYINT      NOT NULL DEFAULT 0,
    UNIQUE KEY uk_ce_event (tenant_id, event_id),
    KEY idx_ce_item (item_id),
    CONSTRAINT fk_ce_item FOREIGN KEY (item_id) REFERENCES publish_item (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '渠道事件：按稳定事件标识去重，支持重复与乱序回调';
