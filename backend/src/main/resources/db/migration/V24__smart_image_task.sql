-- B3 智能制图：按标题分类 + 知识库派生 GEO 短文，再套模板出图（设计文档 §7、R08）。
-- 提交时冻结标题列表与模板，Worker 按序号补齐短文与成品，补跑不重复生成或重复扣费。

CREATE TABLE smart_image_task
(
    id                CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID，同时作为短文与产物的来源任务号',
    tenant_id         CHAR(36)     NOT NULL,
    project_id        CHAR(36)     NOT NULL,
    title_category    VARCHAR(64)  NOT NULL COMMENT '标题资源分类；提交时冻结',
    titles_json       TEXT         NOT NULL COMMENT '提交时冻结的标题列表（JSON 数组）',
    knowledge_base_id CHAR(36)     NULL COMMENT '短文取材的知识库；留空用项目默认库',
    template_id       CHAR(36)     NOT NULL COMMENT '渲染使用的图片模板',
    article_length    INT          NOT NULL COMMENT '短文目标字数',
    image_count       INT          NOT NULL COMMENT '本批张数，等于冻结标题数',
    group_id          CHAR(36)     NULL COMMENT '产物进入的素材分组',
    status            VARCHAR(16)  NOT NULL COMMENT 'PENDING / RUNNING / SUCCEEDED / PARTIAL / FAILED',
    succeeded_count   INT          NOT NULL DEFAULT 0 COMMENT '已出图张数',
    estimated_grain   BIGINT       NOT NULL,
    reserved_grain    BIGINT       NOT NULL,
    settled_grain     BIGINT       NOT NULL DEFAULT 0,
    attempts          INT          NOT NULL DEFAULT 0 COMMENT '已认领次数',
    available_at      DATETIME(6)  NOT NULL,
    lease_until       DATETIME(6)  NULL,
    last_error        VARCHAR(255) NULL,
    created_by        CHAR(36)     NOT NULL,
    created_at        DATETIME(6)  NOT NULL,
    updated_at        DATETIME(6)  NULL,
    KEY idx_sit_list (tenant_id, project_id, created_at),
    KEY idx_sit_queue (status, available_at, created_at),
    CONSTRAINT fk_sit_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_sit_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_sit_template FOREIGN KEY (template_id) REFERENCES image_template (id),
    CONSTRAINT fk_sit_group FOREIGN KEY (group_id) REFERENCES media_group (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '智能制图任务：分类标题 → GEO 短文 → 模板出图';
