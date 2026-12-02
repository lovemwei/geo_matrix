-- S1 创作与算粒：资源分组、文本资源、算粒钱包与流水、创作请求与子任务（设计文档 §6、§7）。
-- 产物按 (job_id, output_no) 唯一，保证补跑只补缺失序号、不重复入库或重复扣费。

CREATE TABLE resource_group (
    id         CHAR(36)    NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id  CHAR(36)    NOT NULL,
    project_id CHAR(36)    NOT NULL,
    kind       VARCHAR(16) NOT NULL COMMENT 'TITLE / TOPIC / KEYWORD / DESCRIPTION / IMAGE',
    name       VARCHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_group_name (project_id, kind, name),
    KEY idx_group_project (tenant_id, project_id, kind, created_at),
    CONSTRAINT fk_rg_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_rg_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '资源分组：标题、话题、关键词、描述、图片的归类';

CREATE TABLE text_resource (
    id              CHAR(36)    NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id       CHAR(36)    NOT NULL,
    project_id      CHAR(36)    NOT NULL,
    group_id        CHAR(36)    NULL,
    kind            VARCHAR(16) NOT NULL COMMENT 'TITLE / TOPIC / KEYWORD / DESCRIPTION',
    content         TEXT        NOT NULL,
    source          VARCHAR(16) NOT NULL COMMENT 'AI / MANUAL',
    creation_job_id CHAR(36)    NULL,
    output_no       INT         NULL,
    status          VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
    created_by      CHAR(36)    NOT NULL,
    created_at      DATETIME(6) NOT NULL,
    updated_at      DATETIME(6) NULL,
    UNIQUE KEY uk_text_job_output (creation_job_id, output_no),
    KEY idx_text_list (tenant_id, project_id, kind, status, created_at),
    KEY idx_text_group (group_id),
    CONSTRAINT fk_tr_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_tr_group FOREIGN KEY (group_id) REFERENCES resource_group (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '文本资源：创作产物与手工录入共用';

ALTER TABLE media_asset
    ADD COLUMN creation_job_id CHAR(36) NULL COMMENT 'AI 生成的子任务',
    ADD COLUMN output_no INT NULL COMMENT '子任务内序号',
    ADD UNIQUE KEY uk_media_job_output (creation_job_id, output_no);

CREATE TABLE grain_wallet (
    tenant_id  CHAR(36)    NOT NULL PRIMARY KEY,
    available  BIGINT      NOT NULL DEFAULT 0 COMMENT '可用算粒',
    frozen     BIGINT      NOT NULL DEFAULT 0 COMMENT '预占算粒',
    updated_at DATETIME(6) NOT NULL,
    CONSTRAINT fk_gw_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '算粒钱包：金额为非负整数';

CREATE TABLE grain_ledger (
    id             CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id      CHAR(36)     NOT NULL,
    business_key   VARCHAR(128) NOT NULL COMMENT '业务幂等键，如 request/job 组合',
    action         VARCHAR(16)  NOT NULL COMMENT 'RESERVE / SETTLE / RELEASE / GRANT',
    amount         BIGINT       NOT NULL,
    available_after BIGINT      NOT NULL,
    frozen_after   BIGINT       NOT NULL,
    ref_type       VARCHAR(32)  NULL,
    ref_id         VARCHAR(64)  NULL,
    detail         JSON         NULL,
    created_at     DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_ledger_business (tenant_id, business_key, action),
    KEY idx_ledger_tenant (tenant_id, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '算粒流水：追加写，支持按流水复核余额';

CREATE TABLE creation_request (
    id                   CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id            CHAR(36)     NOT NULL,
    project_id           CHAR(36)     NOT NULL,
    knowledge_base_id    CHAR(36)     NOT NULL,
    knowledge_version    INT          NOT NULL,
    prompt_title_id      CHAR(36)     NULL,
    prompt_title_version INT          NULL,
    prompt_topic_id      CHAR(36)     NULL,
    prompt_topic_version INT          NULL,
    prompt_description_id CHAR(36)    NULL,
    prompt_description_version INT    NULL,
    prompt_image_id      CHAR(36)     NULL,
    prompt_image_version INT          NULL,
    prompt_context_id    CHAR(36)     NULL,
    prompt_context_version INT        NULL,
    business_words       VARCHAR(255) NOT NULL,
    region_mode          VARCHAR(16)  NOT NULL COMMENT 'NATIONAL / LOCAL',
    city                 VARCHAR(64)  NULL,
    brand_name           VARCHAR(128) NOT NULL,
    title_count          INT          NOT NULL DEFAULT 0,
    topic_count          INT          NOT NULL DEFAULT 0,
    description_count    INT          NOT NULL DEFAULT 0,
    image_count          INT          NOT NULL DEFAULT 0,
    description_length   INT          NOT NULL DEFAULT 400,
    image_spec           VARCHAR(64)  NULL,
    status               VARCHAR(16)  NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / PARTIAL / FAILED',
    estimated_grain      BIGINT       NOT NULL,
    reserved_grain       BIGINT       NOT NULL,
    settled_grain        BIGINT       NOT NULL DEFAULT 0,
    created_by           CHAR(36)     NOT NULL,
    created_at           DATETIME(6)  NOT NULL,
    updated_at           DATETIME(6)  NULL,
    KEY idx_cr_list (tenant_id, project_id, status, created_at),
    CONSTRAINT fk_cr_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_cr_kb FOREIGN KEY (knowledge_base_id) REFERENCES knowledge_base (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '创作请求：冻结知识库与提示词版本、业务词、区域与各类数量';

CREATE TABLE creation_job (
    id              CHAR(36)    NOT NULL PRIMARY KEY,
    request_id      CHAR(36)    NOT NULL,
    tenant_id       CHAR(36)    NOT NULL,
    project_id      CHAR(36)    NOT NULL,
    type            VARCHAR(16) NOT NULL COMMENT 'TITLE / TOPIC / DESCRIPTION / IMAGE',
    requested_count INT         NOT NULL,
    succeeded_count INT         NOT NULL DEFAULT 0,
    status          VARCHAR(16) NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / FAILED',
    estimated_grain BIGINT      NOT NULL,
    settled_grain   BIGINT      NOT NULL DEFAULT 0,
    attempts        INT         NOT NULL DEFAULT 0,
    last_error      VARCHAR(255) NULL,
    created_at      DATETIME(6) NOT NULL,
    updated_at      DATETIME(6) NULL,
    UNIQUE KEY uk_cj_type (request_id, type),
    KEY idx_cj_queue (status, created_at),
    CONSTRAINT fk_cj_request FOREIGN KEY (request_id) REFERENCES creation_request (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '创作子任务：四类独立推进，补跑只补缺失序号';
