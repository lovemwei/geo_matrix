-- S2 稿件与审核：稿件、不可变版本与审核记录（设计文档 §4、§6、§7）。
-- 审核绑定具体版本与内容摘要；终稿修改产生新版本，已确认排期不随编辑改变。

CREATE TABLE content_draft (
    id               CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id        CHAR(36)     NOT NULL,
    project_id       CHAR(36)     NOT NULL,
    title            VARCHAR(120) NOT NULL,
    current_revision INT          NOT NULL DEFAULT 1,
    approved_revision INT         NULL COMMENT '审核通过时固定的版本号',
    status           VARCHAR(16)  NOT NULL COMMENT 'DRAFT / IN_REVIEW / APPROVED / REJECTED / ARCHIVED',
    created_by       CHAR(36)     NOT NULL,
    created_at       DATETIME(6)  NOT NULL,
    updated_at       DATETIME(6)  NULL,
    KEY idx_cd_list (tenant_id, project_id, status, created_at),
    CONSTRAINT fk_cd_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_cd_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '稿件：标题、话题、描述、图片序列与推广区域';

CREATE TABLE content_revision (
    id             CHAR(36)     NOT NULL PRIMARY KEY,
    draft_id       CHAR(36)     NOT NULL,
    tenant_id      CHAR(36)     NOT NULL,
    project_id     CHAR(36)     NOT NULL,
    version_no     INT          NOT NULL,
    title          VARCHAR(120) NOT NULL,
    topics         JSON         NOT NULL COMMENT '话题词数组',
    description    TEXT         NOT NULL,
    media_ids      JSON         NOT NULL COMMENT '图片素材 ID 序列',
    promotion_area VARCHAR(64)  NULL,
    content_hash   CHAR(64)     NOT NULL COMMENT '内容摘要，审核与发布引用',
    created_by     CHAR(36)     NOT NULL,
    created_at     DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_cr_version (draft_id, version_no),
    KEY idx_cr_project (tenant_id, project_id, created_at),
    CONSTRAINT fk_cr_draft FOREIGN KEY (draft_id) REFERENCES content_draft (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '稿件版本：不可变快照，发布项引用具体版本';

CREATE TABLE content_review (
    id           CHAR(36)     NOT NULL PRIMARY KEY,
    draft_id     CHAR(36)     NOT NULL,
    revision_id  CHAR(36)     NOT NULL,
    tenant_id    CHAR(36)     NOT NULL,
    project_id   CHAR(36)     NOT NULL,
    decision     VARCHAR(16)  NOT NULL COMMENT 'APPROVED / REJECTED',
    reason       VARCHAR(255) NULL,
    reviewer_id  CHAR(36)     NOT NULL,
    created_at   DATETIME(6)  NOT NULL,
    KEY idx_crev_draft (draft_id, created_at),
    CONSTRAINT fk_crev_draft FOREIGN KEY (draft_id) REFERENCES content_draft (id),
    CONSTRAINT fk_crev_revision FOREIGN KEY (revision_id) REFERENCES content_revision (id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '审核记录：绑定版本与内容摘要，保留审批人与理由';
