-- P1 补齐：AI 图片创作（文生图 / 图生图）的独立请求与队列（设计文档 §7、R08）。
-- 与「AI 一键创作」共用算粒计价与素材入库口径，但不依赖知识库与提示词版本，
-- 因此单独建表；产物仍写 media_asset，用 creation_job_id + output_no 唯一约束保证补跑不重复入库。

CREATE TABLE image_generation
(
    id                   CHAR(36)      NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id            CHAR(36)      NOT NULL,
    project_id           CHAR(36)      NOT NULL,
    prompt               VARCHAR(1000) NOT NULL COMMENT '正向提示词',
    negative_prompt      VARCHAR(500)  NULL COMMENT '反向提示词',
    spec                 VARCHAR(32)   NOT NULL COMMENT '宽x高，例如 1080x1350',
    mode                 VARCHAR(16)   NOT NULL COMMENT 'TEXT2IMG 文生图 / IMG2IMG 图生图',
    image_count          INT           NOT NULL COMMENT '本次生成张数',
    group_id             CHAR(36)      NULL COMMENT '产物进入的素材分组',
    reference_asset_ids  VARCHAR(1200) NULL COMMENT '参考图素材 ID，逗号分隔，最多 3 个',
    status               VARCHAR(16)   NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / PARTIAL / FAILED',
    succeeded_count      INT           NOT NULL DEFAULT 0,
    estimated_grain      BIGINT        NOT NULL,
    reserved_grain       BIGINT        NOT NULL,
    settled_grain        BIGINT        NOT NULL DEFAULT 0,
    created_by           CHAR(36)      NOT NULL,
    created_at           DATETIME(6)   NOT NULL,
    updated_at           DATETIME(6)   NULL,
    KEY idx_ig_list (tenant_id, project_id, created_at),
    CONSTRAINT fk_ig_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_ig_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_ig_group FOREIGN KEY (group_id) REFERENCES media_group (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'AI 图片创作请求：不依赖知识库，按张预占算粒';

CREATE TABLE image_generation_job
(
    id              CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID，同时作为产物来源任务号',
    generation_id   CHAR(36)     NOT NULL,
    tenant_id       CHAR(36)     NOT NULL,
    project_id      CHAR(36)     NOT NULL,
    requested_count INT          NOT NULL,
    succeeded_count INT          NOT NULL DEFAULT 0,
    status          VARCHAR(16)  NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / FAILED',
    attempts        INT          NOT NULL DEFAULT 0 COMMENT '已认领次数',
    available_at    DATETIME(6)  NOT NULL COMMENT '最早可认领时间',
    lease_until     DATETIME(6)  NULL COMMENT '处理租约，过期可被其他 Worker 收回',
    last_error      VARCHAR(255) NULL,
    created_at      DATETIME(6)  NOT NULL,
    updated_at      DATETIME(6)  NULL,
    UNIQUE KEY uk_ig_job_generation (generation_id),
    KEY idx_ig_job_queue (status, available_at, created_at),
    CONSTRAINT fk_ig_job_generation FOREIGN KEY (generation_id) REFERENCES image_generation (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '图片生成任务：单请求单任务，按缺失序号补齐';
