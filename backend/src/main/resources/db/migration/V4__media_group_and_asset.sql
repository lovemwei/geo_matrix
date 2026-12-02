-- S1 媒体：素材分组与素材记录。
-- 上传走短期签名直传；未完成校验的记录保持 PENDING，只有 READY 的素材可被稿件引用（R02）。
-- 原始对象键在记录创建时固定，归档只改状态，不移动对象，历史引用仍可读。

CREATE TABLE media_group (
    id         CHAR(36)    NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id  CHAR(36)    NOT NULL,
    project_id CHAR(36)    NOT NULL,
    name       VARCHAR(64) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_media_group_name (project_id, name),
    KEY idx_media_group_project (tenant_id, project_id, created_at),
    CONSTRAINT fk_media_group_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_media_group_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '素材分组：按客户区分素材池';

CREATE TABLE media_asset (
    id            CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id     CHAR(36)     NOT NULL,
    project_id    CHAR(36)     NOT NULL,
    group_id      CHAR(36)     NULL,
    source        VARCHAR(16)  NOT NULL COMMENT 'MANUAL 上传 / AI 生成',
    original_name VARCHAR(255) NOT NULL,
    object_key    VARCHAR(512) NOT NULL,
    content_type  VARCHAR(64)  NOT NULL,
    size_bytes    BIGINT       NOT NULL,
    width         INT          NULL,
    height        INT          NULL,
    checksum      VARCHAR(64)  NULL COMMENT '对象摘要，完成校验时写入',
    status        VARCHAR(16)  NOT NULL COMMENT 'PENDING 待上传 / READY 可用 / ARCHIVED 已归档',
    created_by    CHAR(36)     NOT NULL,
    created_at    DATETIME(6)  NOT NULL,
    updated_at    DATETIME(6)  NULL,
    completed_at  DATETIME(6)  NULL,
    UNIQUE KEY uk_media_object_key (object_key),
    KEY idx_media_asset_list (tenant_id, project_id, status, created_at),
    KEY idx_media_asset_group (group_id),
    CONSTRAINT fk_media_asset_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_media_asset_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_media_asset_group FOREIGN KEY (group_id) REFERENCES media_group (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '素材记录：图片与视频的统一入库口径';
