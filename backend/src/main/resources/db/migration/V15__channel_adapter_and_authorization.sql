-- V15 渠道适配与官方授权：账号令牌引用/到期、授权会话表（设计文档 §10、§11）。
-- 令牌不落明文：channel_account 只存加密后的令牌引用与到期时间。

ALTER TABLE channel_account
    ADD COLUMN auth_token_ref  VARCHAR(255) NULL COMMENT '令牌加密存储引用（不存明文）',
    ADD COLUMN auth_expires_at DATETIME(6)  NULL COMMENT '授权到期时间，到期前可续期',
    ADD COLUMN auth_provider   VARCHAR(32)  NULL COMMENT '授权实现，如 stub / douyin';

CREATE TABLE channel_authorization (
    id           CHAR(36)    NOT NULL PRIMARY KEY,
    tenant_id    CHAR(36)    NOT NULL,
    project_id   CHAR(36)    NOT NULL,
    account_id   CHAR(36)    NOT NULL,
    channel      VARCHAR(24) NOT NULL,
    state        VARCHAR(64) NOT NULL COMMENT '一次性随机状态，防伪造与重复使用',
    status       VARCHAR(16) NOT NULL COMMENT 'PENDING / COMPLETED / EXPIRED / REVOKED',
    redirect_uri VARCHAR(512) NULL,
    created_by   CHAR(36)    NOT NULL,
    created_at   DATETIME(6) NOT NULL,
    expires_at   DATETIME(6) NOT NULL,
    completed_at DATETIME(6) NULL,
    UNIQUE KEY uk_auth_state (tenant_id, state),
    KEY idx_auth_account (account_id),
    CONSTRAINT fk_auth_account FOREIGN KEY (account_id) REFERENCES channel_account (id),
    CONSTRAINT fk_auth_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_auth_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '渠道授权会话：一次性状态、时效校验与完成记录';
