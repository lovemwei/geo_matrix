-- P2 终端执行：设备配对、账号授权范围与终端认领（设计文档 §9.2）。
-- 设备凭据只存 SHA-256 摘要；配对码短时一次性，同样只存摘要；账号范围按设备单独授权。
-- 终端认领复用 publish_item 的租约与发送许可，executor_device_id 记录认领设备，服务端认领为空。

ALTER TABLE publish_item
    ADD COLUMN executor_device_id CHAR(36) NULL COMMENT '终端认领设备，服务端认领为空';

CREATE TABLE executor_pair_code (
    id          CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id   CHAR(36)     NOT NULL,
    project_id  CHAR(36)     NOT NULL,
    code_hash   CHAR(64)     NOT NULL COMMENT '配对码 SHA-256，明文只在签发时返回一次',
    account_ids JSON         NOT NULL COMMENT '签发时选定的账号范围，配对时写入设备授权',
    status      VARCHAR(16)  NOT NULL COMMENT 'PENDING / CONSUMED / REVOKED',
    expires_at  DATETIME(6)  NOT NULL,
    consumed_at DATETIME(6)  NULL,
    device_id   CHAR(36)     NULL COMMENT '使用该配对码配对的设备',
    created_by  CHAR(36)     NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_exec_pair_code (code_hash),
    KEY idx_exec_pair_project (project_id, created_at),
    CONSTRAINT fk_epc_project FOREIGN KEY (project_id) REFERENCES client_project (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '终端配对码：短时一次性，配对成功后作废';

CREATE TABLE executor_device (
    id                CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id         CHAR(36)     NOT NULL,
    project_id        CHAR(36)     NOT NULL,
    name              VARCHAR(128) NOT NULL,
    platform          VARCHAR(32)  NOT NULL COMMENT 'WINDOWS / MACOS 等桌面平台',
    version           VARCHAR(32)  NULL COMMENT '终端最近一次上报的版本',
    status            VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / REVOKED',
    credential_hash   CHAR(64)     NOT NULL COMMENT '设备凭据 SHA-256，明文只在配对时返回一次',
    pair_code_id      CHAR(36)     NULL,
    last_heartbeat_at DATETIME(6)  NULL,
    last_error        VARCHAR(500) NULL,
    created_by        CHAR(36)     NOT NULL,
    created_at        DATETIME(6)  NOT NULL,
    revoked_at        DATETIME(6)  NULL,
    UNIQUE KEY uk_exec_device_credential (credential_hash),
    KEY idx_exec_device_project (tenant_id, project_id, status),
    CONSTRAINT fk_ed_project FOREIGN KEY (project_id) REFERENCES client_project (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '执行终端：配对后以设备身份心跳、认领与回传';

CREATE TABLE executor_account_grant (
    id                 CHAR(36)    NOT NULL PRIMARY KEY,
    tenant_id          CHAR(36)    NOT NULL,
    project_id         CHAR(36)    NOT NULL,
    device_id          CHAR(36)    NOT NULL,
    channel_account_id CHAR(36)    NOT NULL,
    status             VARCHAR(16) NOT NULL COMMENT 'ACTIVE / REVOKED',
    created_at         DATETIME(6) NOT NULL,
    revoked_at         DATETIME(6) NULL,
    UNIQUE KEY uk_exec_grant (device_id, channel_account_id),
    KEY idx_exec_grant_account (channel_account_id, status),
    CONSTRAINT fk_eag_device FOREIGN KEY (device_id) REFERENCES executor_device (id),
    CONSTRAINT fk_eag_account FOREIGN KEY (channel_account_id) REFERENCES channel_account (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '设备账号授权范围：认领只返回该范围内账号的发布项';
