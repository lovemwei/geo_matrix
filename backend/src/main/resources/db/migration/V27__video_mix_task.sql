-- B5-2 快速成片（复刻方案「私信与视频混剪 · 快速成片」）。
-- 最小集：标题 + 多镜头直拼 + 可选字幕；合成走可替换端口，本地替身用 jcodec 编真实 MP4，
-- 接入 FFmpeg 或外部合成服务时只换 VideoComposer 实现。

CREATE TABLE video_mix_task
(
    id                CHAR(36)      NOT NULL PRIMARY KEY COMMENT 'UUID，同时作为产物来源任务号',
    tenant_id         CHAR(36)      NOT NULL,
    project_id        CHAR(36)      NOT NULL,
    title             VARCHAR(120)  NOT NULL,
    script            VARCHAR(2000) NULL COMMENT '口播／字幕文本',
    subtitle_enabled  TINYINT(1)    NOT NULL DEFAULT 0,
    duration_seconds  INT           NOT NULL COMMENT '目标时长（3～60 秒）',
    spec              VARCHAR(32)   NOT NULL COMMENT '宽x高，边长 200～2048 且为偶数',
    clip_asset_ids    VARCHAR(1200) NOT NULL COMMENT '参与合成的视频素材 ID，逗号分隔，1～10 个',
    output_group_id   CHAR(36)      NULL COMMENT '产物进入的素材分组',
    status            VARCHAR(16)   NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / FAILED',
    output_asset_id   CHAR(36)      NULL,
    estimated_grain   BIGINT        NOT NULL,
    reserved_grain    BIGINT        NOT NULL,
    settled_grain     BIGINT        NOT NULL DEFAULT 0,
    attempts          INT           NOT NULL DEFAULT 0,
    available_at      DATETIME(6)   NOT NULL,
    lease_until       DATETIME(6)   NULL,
    last_error        VARCHAR(255)  NULL,
    created_by        CHAR(36)      NOT NULL,
    created_at        DATETIME(6)   NOT NULL,
    updated_at        DATETIME(6)   NULL,
    KEY idx_vmt_list (tenant_id, project_id, created_at),
    KEY idx_vmt_queue (status, available_at, created_at),
    CONSTRAINT fk_vmt_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_vmt_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_vmt_group FOREIGN KEY (output_group_id) REFERENCES media_group (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '快速成片任务：标题 + 多镜头直拼 + 可选字幕';
