-- S1 后端骨架基线：幂等记录与审计日志。
-- 时间戳统一存 UTC：连接会话已强制 +00:00，DATETIME(6) 不做时区换算，直接写 UTC 字面值。

CREATE TABLE idempotency_record (
    id                     BIGINT UNSIGNED NOT NULL AUTO_INCREMENT PRIMARY KEY,
    tenant_id              VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '登录身份就绪后写入',
    operator_id            VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '登录身份就绪后写入',
    idem_key               VARCHAR(255) NOT NULL,
    scope                  VARCHAR(512) NOT NULL COMMENT '方法与路径，代表操作范围',
    scope_hash             CHAR(64)     NOT NULL COMMENT 'scope 的 SHA-256，参与唯一键',
    request_hash           CHAR(64)     NOT NULL COMMENT 'scope+查询串+正文的 SHA-256，同键同请求判定',
    status                 VARCHAR(16)  NOT NULL COMMENT 'IN_PROGRESS / COMPLETED',
    response_status        INT          NULL,
    response_body          MEDIUMTEXT   NULL,
    response_content_type  VARCHAR(128) NULL,
    created_at             DATETIME(6)  NOT NULL,
    expires_at             DATETIME(6)  NOT NULL COMMENT 'IN_PROGRESS 的接管期限，超时可被同请求重新接管',
    completed_at           DATETIME(6)  NULL,
    UNIQUE KEY uk_idempotency_scope (tenant_id, operator_id, scope_hash, idem_key),
    KEY idx_idempotency_completed (completed_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '关键写接口按租户、操作者、操作范围与键去重';

CREATE TABLE audit_log (
    id          CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    occurred_at DATETIME(6)  NOT NULL,
    tenant_id   VARCHAR(64)  NULL,
    operator_id VARCHAR(64)  NULL,
    action      VARCHAR(128) NOT NULL,
    entity_type VARCHAR(64)  NULL,
    entity_id   VARCHAR(64)  NULL,
    request_id  VARCHAR(64)  NULL,
    detail      JSON         NULL COMMENT '原因、结果等可展示字段',
    KEY idx_audit_tenant_time (tenant_id, occurred_at),
    KEY idx_audit_entity (entity_type, entity_id, occurred_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '发布、对账、授权、设备与算粒变化等关键操作留痕';
