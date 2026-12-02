-- S1 组织与身份：租户、租户成员、客户项目、项目成员与会话令牌。
-- 角色：租户级 ADMIN（企业管理员）/ OPERATOR（运营）/ REVIEWER（审核与发布），
-- 项目级分工见 project_member.role；同一成员可在不同项目承担不同分工。
-- 时间戳统一存 UTC：连接会话已强制 +00:00，DATETIME(6) 直接写 UTC 字面值。

CREATE TABLE tenant (
    id         CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    name       VARCHAR(128) NOT NULL,
    timezone   VARCHAR(64)  NOT NULL DEFAULT 'Asia/Shanghai',
    created_at DATETIME(6)  NOT NULL,
    updated_at DATETIME(6)  NULL,
    KEY idx_tenant_name (name)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '租户：成员与算粒的结算单位';

CREATE TABLE tenant_member (
    id            CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id     CHAR(36)     NOT NULL,
    username      VARCHAR(64)  NOT NULL,
    display_name  VARCHAR(64)  NOT NULL,
    password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt',
    role          VARCHAR(16)  NOT NULL COMMENT 'ADMIN / OPERATOR / REVIEWER',
    status        VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / DISABLED',
    created_at    DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_member_username (username),
    KEY idx_member_tenant (tenant_id, status),
    CONSTRAINT fk_member_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '租户成员；用户名全局唯一用于登录';

CREATE TABLE client_project (
    id           CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id    CHAR(36)     NOT NULL,
    name         VARCHAR(128) NOT NULL,
    display_name VARCHAR(128) NULL COMMENT '显示简称',
    status       VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / ARCHIVED，归档后保留历史与查阅权限',
    created_at   DATETIME(6)  NOT NULL,
    updated_at   DATETIME(6)  NULL,
    UNIQUE KEY uk_project_tenant_name (tenant_id, name),
    KEY idx_project_tenant_status (tenant_id, status, created_at),
    CONSTRAINT fk_project_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '客户项目：运营边界';

CREATE TABLE project_member (
    id         CHAR(36)    NOT NULL PRIMARY KEY COMMENT 'UUID',
    project_id CHAR(36)    NOT NULL,
    member_id  CHAR(36)    NOT NULL,
    role       VARCHAR(16) NOT NULL COMMENT 'OPERATOR / REVIEWER',
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_project_member (project_id, member_id),
    KEY idx_pm_member (member_id, project_id),
    CONSTRAINT fk_pm_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_pm_member FOREIGN KEY (member_id) REFERENCES tenant_member (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '项目分工：运营边界内的授权';

CREATE TABLE auth_session (
    token_hash CHAR(64)    NOT NULL PRIMARY KEY COMMENT '会话令牌的 SHA-256，明文令牌不落库',
    member_id  CHAR(36)    NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    KEY idx_session_member (member_id),
    KEY idx_session_expires (expires_at),
    CONSTRAINT fk_session_member FOREIGN KEY (member_id) REFERENCES tenant_member (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '登录会话：可撤销的不透明令牌';
