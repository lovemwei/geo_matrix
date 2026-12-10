-- S3 素材处理队列：上传完成后的缩略图、压缩版与视频封面帧改由 Worker 异步派生（设计文档 §5、§7、§11）。
-- 同一素材同时只允许一个未完成任务：active_key 生成列只在 PENDING/RUNNING 时取 asset_id，靠唯一键去重。
-- Worker 用租约认领，失败按次数退避重试，超过上限置 FAILED，之后可再次提交重算。

CREATE TABLE media_processing_job (
    id               CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id        CHAR(36)     NOT NULL,
    project_id       CHAR(36)     NOT NULL,
    asset_id         CHAR(36)     NOT NULL,
    kind             VARCHAR(16)  NOT NULL COMMENT 'DERIVE 入库派生 / REGENERATE 重算',
    status           VARCHAR(16)  NOT NULL COMMENT 'PENDING / RUNNING / READY / FAILED',
    attempts         INT          NOT NULL DEFAULT 0,
    available_at     DATETIME(6)  NOT NULL COMMENT '可认领时间，失败退避后顺延',
    claimed_at       DATETIME(6)  NULL,
    lease_expires_at DATETIME(6)  NULL,
    last_error       VARCHAR(500) NULL,
    created_by       CHAR(36)     NULL,
    created_at       DATETIME(6)  NOT NULL,
    updated_at       DATETIME(6)  NOT NULL,
    active_key       CHAR(36) GENERATED ALWAYS AS (
        CASE WHEN status IN ('PENDING', 'RUNNING') THEN asset_id ELSE NULL END
    ) STORED COMMENT '未完成任务的素材键，唯一索引保证同素材只排一个任务',
    UNIQUE KEY uk_media_job_active (active_key),
    KEY idx_media_job_claim (status, available_at, id),
    KEY idx_media_job_project (tenant_id, project_id, status),
    CONSTRAINT fk_media_job_asset FOREIGN KEY (asset_id) REFERENCES media_asset (id),
    CONSTRAINT fk_media_job_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_media_job_project FOREIGN KEY (project_id) REFERENCES client_project (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '素材处理队列：缩略图、压缩版与视频封面帧的异步派生';
