-- S3 素材派生：缩略图与压缩版（设计文档 §4 素材规格与处理）。
-- 每个素材每种派生只保留一条；处理失败也记录，便于排查与重试。

CREATE TABLE media_variant (
    id           CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id    CHAR(36)     NOT NULL,
    project_id   CHAR(36)     NOT NULL,
    asset_id     CHAR(36)     NOT NULL,
    kind         VARCHAR(16)  NOT NULL COMMENT 'THUMBNAIL / COMPRESSED',
    object_key   VARCHAR(512) NOT NULL,
    content_type VARCHAR(64)  NULL,
    width        INT          NULL,
    height       INT          NULL,
    size_bytes   BIGINT       NULL,
    status       VARCHAR(16)  NOT NULL COMMENT 'READY / FAILED',
    error        VARCHAR(500) NULL,
    created_at   DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_variant_kind (asset_id, kind),
    KEY idx_variant_project (tenant_id, project_id),
    CONSTRAINT fk_mv_asset FOREIGN KEY (asset_id) REFERENCES media_asset (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '素材派生：缩略图与压缩版对象键与规格';
