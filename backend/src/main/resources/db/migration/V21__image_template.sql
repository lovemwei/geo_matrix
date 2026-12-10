-- P3 模板制图：固定字体与画布、版本化布局，预览与成品共用同一渲染参数（设计文档 §4、§7、R08）。
-- 模板只保存布局，不保存成品；每次渲染都把布局版本与文本一起固化到素材记录的来源里。
-- 字体使用 JDK 逻辑字体（SansSerif），不内嵌商用字体，避免字体授权风险。

CREATE TABLE image_template (
    id         CHAR(36)     NOT NULL PRIMARY KEY,
    tenant_id  CHAR(36)     NOT NULL,
    project_id CHAR(36)     NOT NULL,
    name       VARCHAR(64)  NOT NULL,
    width      INT          NOT NULL COMMENT '画布宽（像素），200～2048',
    height     INT          NOT NULL COMMENT '画布高（像素），200～2048',
    status     VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / ARCHIVED',
    revision   INT          NOT NULL COMMENT '当前布局版本号，从 1 起',
    created_by CHAR(36)     NOT NULL,
    created_at DATETIME(6)  NOT NULL,
    updated_at DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_image_template_name (project_id, name),
    KEY idx_image_template_project (tenant_id, project_id, status, created_at),
    CONSTRAINT fk_image_template_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_image_template_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '模板制图：画布与状态，布局按版本不可变保存';

CREATE TABLE image_template_version (
    id          CHAR(36)    NOT NULL PRIMARY KEY,
    template_id CHAR(36)    NOT NULL,
    revision    INT         NOT NULL,
    layout_json JSON        NOT NULL COMMENT '背景色与文本槽位（相对坐标、字号、颜色、对齐、行数与行距）',
    created_by  CHAR(36)    NOT NULL,
    created_at  DATETIME(6) NOT NULL,
    UNIQUE KEY uk_image_template_version (template_id, revision),
    CONSTRAINT fk_image_template_version_template FOREIGN KEY (template_id) REFERENCES image_template (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '模板布局版本：每次修改追加一版，渲染按版本取参数';
