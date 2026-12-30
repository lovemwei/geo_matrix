-- B4 私信聚合与自动回复（设计文档 §11、复刻方案「私信与视频混剪」）。
-- 私信按账号与渠道写入；同一账号的外部消息号唯一，重复同步不重复入库。
-- 自动回复按规则匹配，一条消息只自动回一次（日志表唯一约束兜底）。

CREATE TABLE channel_message
(
    id                  CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id           CHAR(36)     NOT NULL,
    project_id          CHAR(36)     NOT NULL,
    account_id          CHAR(36)     NOT NULL,
    channel             VARCHAR(32)  NOT NULL,
    conversation_id     VARCHAR(128) NOT NULL COMMENT '平台会话标识',
    external_message_id VARCHAR(128) NOT NULL COMMENT '平台消息标识',
    direction           VARCHAR(8)   NOT NULL COMMENT 'IN 收到 / OUT 发出',
    sender_name         VARCHAR(128) NULL,
    content             TEXT         NOT NULL,
    sent_at             DATETIME(6)  NOT NULL,
    read_at             DATETIME(6)  NULL,
    replied_at          DATETIME(6)  NULL COMMENT '自动或人工回复时间',
    created_at          DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_message_external (account_id, external_message_id),
    KEY idx_message_list (tenant_id, project_id, account_id, sent_at),
    KEY idx_message_conversation (account_id, conversation_id, sent_at),
    CONSTRAINT fk_message_account FOREIGN KEY (account_id) REFERENCES channel_account (id),
    CONSTRAINT fk_message_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_message_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '私信消息：读与回复是两项独立能力，按账号能力开放';

CREATE TABLE channel_message_sync
(
    account_id     CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id      CHAR(36)     NOT NULL,
    project_id     CHAR(36)     NOT NULL,
    sync_cursor    VARCHAR(255) NULL COMMENT '平台同步游标（cursor 是 MySQL 保留字）',
    last_synced_at DATETIME(6)  NULL,
    last_error     VARCHAR(255) NULL,
    updated_at     DATETIME(6)  NOT NULL,
    CONSTRAINT fk_message_sync_account FOREIGN KEY (account_id) REFERENCES channel_account (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '私信同步游标：每账号一条，记录最近同步与错误';

CREATE TABLE auto_reply_rule
(
    id         CHAR(36)      NOT NULL PRIMARY KEY,
    tenant_id  CHAR(36)      NOT NULL,
    project_id CHAR(36)      NOT NULL,
    account_id CHAR(36)      NULL COMMENT '为空表示项目内全部账号',
    match_type VARCHAR(16)   NOT NULL COMMENT 'KEYWORD 关键词 / DEFAULT 默认回复',
    keywords   VARCHAR(255)  NULL COMMENT '逗号分隔，任意命中即算',
    reply_text VARCHAR(1000) NOT NULL,
    enabled    TINYINT(1)    NOT NULL DEFAULT 1,
    priority   INT           NOT NULL DEFAULT 100 COMMENT '数值小的先匹配',
    created_by CHAR(36)      NOT NULL,
    created_at DATETIME(6)   NOT NULL,
    updated_at DATETIME(6)   NULL,
    KEY idx_rule_match (tenant_id, project_id, account_id, enabled, priority),
    CONSTRAINT fk_rule_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_rule_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '自动回复规则：关键词触发与默认回复';

CREATE TABLE auto_reply_log
(
    id          CHAR(36)      NOT NULL PRIMARY KEY,
    tenant_id   CHAR(36)      NOT NULL,
    project_id  CHAR(36)      NOT NULL,
    account_id  CHAR(36)      NOT NULL,
    rule_id     CHAR(36)      NULL,
    message_id  CHAR(36)      NOT NULL,
    reply_text  VARCHAR(1000) NULL,
    status      VARCHAR(16)   NOT NULL COMMENT 'SENT / FAILED / SKIPPED',
    error       VARCHAR(255)  NULL,
    created_at  DATETIME(6)   NOT NULL,
    UNIQUE KEY uk_reply_message (message_id),
    KEY idx_reply_log (tenant_id, project_id, created_at),
    CONSTRAINT fk_reply_message FOREIGN KEY (message_id) REFERENCES channel_message (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '自动回复日志：一条消息只处理一次';
