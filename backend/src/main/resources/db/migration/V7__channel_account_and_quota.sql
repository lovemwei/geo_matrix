-- S1/S2 渠道账号：人工登记目标、授权状态、发布开关、账号分组与当日额度（设计文档 §6、§8.2、§9）。
-- 同租户同渠道的已归一账号标识唯一；人工登记与后续官方授权共用一条记录。
-- 额度桶按账号每日计量，日界按租户时区解释；读取时惰性重置。

CREATE TABLE channel_account (
    id                 CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id          CHAR(36)     NOT NULL,
    project_id         CHAR(36)     NOT NULL,
    channel            VARCHAR(24)  NOT NULL COMMENT 'DOUYIN / XIAOHONGSHU / VIDEO_ACCOUNT',
    account_identifier VARCHAR(191) NOT NULL COMMENT '归一的账号标识或主页地址',
    display_name       VARCHAR(128) NOT NULL,
    home_url           VARCHAR(512) NULL,
    source             VARCHAR(16)  NOT NULL COMMENT 'MANUAL 人工登记 / OAUTH 官方授权',
    auth_status        VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE'
                       COMMENT 'ACTIVE / PENDING / EXPIRED / REVOKED',
    publish_enabled    TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '发布开关，与授权状态独立',
    daily_limit        INT          NOT NULL DEFAULT 20 COMMENT '本系统套餐的每日上限',
    last_sync_at       DATETIME(6)  NULL,
    status             VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / ARCHIVED',
    created_by         CHAR(36)     NOT NULL,
    created_at         DATETIME(6)  NOT NULL,
    updated_at         DATETIME(6)  NULL,
    UNIQUE KEY uk_account_identifier (tenant_id, channel, account_identifier),
    KEY idx_account_project (tenant_id, project_id, channel, status, created_at),
    CONSTRAINT fk_ca_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_ca_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '渠道账号：授权、发布开关与额度分别建模';

CREATE TABLE account_group (
    id         CHAR(36)    NOT NULL PRIMARY KEY,
    tenant_id  CHAR(36)    NOT NULL,
    project_id CHAR(36)    NOT NULL,
    name       VARCHAR(64) NOT NULL,
    version    INT         NOT NULL DEFAULT 1 COMMENT '成员变更递增，更新需提交当前版本',
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NULL,
    UNIQUE KEY uk_account_group_name (project_id, name),
    KEY idx_account_group_project (tenant_id, project_id, created_at),
    CONSTRAINT fk_ag_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_ag_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '账号分组：同项目名称唯一，成员变更按版本控制';

CREATE TABLE account_group_member (
    group_id   CHAR(36)    NOT NULL,
    account_id CHAR(36)    NOT NULL,
    added_at   DATETIME(6) NOT NULL,
    PRIMARY KEY (group_id, account_id),
    KEY idx_agm_account (account_id),
    CONSTRAINT fk_agm_group FOREIGN KEY (group_id) REFERENCES account_group (id),
    CONSTRAINT fk_agm_account FOREIGN KEY (account_id) REFERENCES channel_account (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '分组与账号的成员关系';

CREATE TABLE quota_bucket (
    id          CHAR(36)    NOT NULL PRIMARY KEY,
    tenant_id   CHAR(36)    NOT NULL,
    project_id  CHAR(36)    NOT NULL,
    account_id  CHAR(36)    NOT NULL,
    daily_limit INT         NOT NULL,
    used_today  INT         NOT NULL DEFAULT 0,
    quota_date  DATE        NOT NULL COMMENT '计量所属日期，按租户时区',
    timezone    VARCHAR(64) NOT NULL,
    updated_at  DATETIME(6) NOT NULL,
    UNIQUE KEY uk_quota_account (account_id),
    KEY idx_quota_project (tenant_id, project_id),
    CONSTRAINT fk_qb_account FOREIGN KEY (account_id) REFERENCES channel_account (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '额度桶：按账号每日计量，日界按租户时区';
