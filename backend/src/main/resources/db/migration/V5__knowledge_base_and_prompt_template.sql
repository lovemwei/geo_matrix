-- S1 创作基础：企业知识库与提示词模板，均按版本冻结（设计文档 §6、§7）。
-- 知识库：同项目名称唯一；默认库按项目唯一（用生成列 + 唯一索引在库层兜底）。
-- 提示词：系统模板 scope=SYSTEM 全局只读，项目模板 scope=PROJECT 按项目归属可维护。

CREATE TABLE knowledge_base (
    id              CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id       CHAR(36)     NOT NULL,
    project_id      CHAR(36)     NOT NULL,
    name            VARCHAR(128) NOT NULL,
    is_default      TINYINT(1)   NOT NULL DEFAULT 0,
    default_slot    CHAR(36)     GENERATED ALWAYS AS (CASE WHEN is_default = 1 THEN project_id ELSE NULL END) STORED
                                 COMMENT '仅默认库写入项目 ID，配合唯一索引保证项目内至多一个默认库',
    current_version INT          NOT NULL DEFAULT 1,
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / ARCHIVED',
    created_by      CHAR(36)     NOT NULL,
    created_at      DATETIME(6)  NOT NULL,
    updated_at      DATETIME(6)  NULL,
    UNIQUE KEY uk_kb_project_name (project_id, name),
    UNIQUE KEY uk_kb_project_default (default_slot),
    KEY idx_kb_project (tenant_id, project_id, status, created_at),
    CONSTRAINT fk_kb_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id),
    CONSTRAINT fk_kb_project FOREIGN KEY (project_id) REFERENCES client_project (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '企业知识库：结构化资料与默认库标记';

CREATE TABLE knowledge_version (
    id         CHAR(36)    NOT NULL PRIMARY KEY COMMENT 'UUID',
    base_id    CHAR(36)    NOT NULL,
    tenant_id  CHAR(36)    NOT NULL,
    project_id CHAR(36)    NOT NULL,
    version_no INT         NOT NULL,
    snapshot   JSON        NOT NULL COMMENT '该版本的完整资料快照，创作任务引用此版本',
    created_by CHAR(36)    NOT NULL,
    created_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_kv_version (base_id, version_no),
    KEY idx_kv_project (tenant_id, project_id, created_at),
    CONSTRAINT fk_kv_base FOREIGN KEY (base_id) REFERENCES knowledge_base (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '知识库版本：保存即生成新版本，历史任务读取当时版本';

CREATE TABLE prompt_template (
    id              CHAR(36)     NOT NULL PRIMARY KEY COMMENT 'UUID',
    scope           VARCHAR(16)  NOT NULL COMMENT 'SYSTEM 系统模板只读 / PROJECT 项目模板',
    tenant_id       CHAR(36)     NULL,
    project_id      CHAR(36)     NULL,
    name            VARCHAR(128) NOT NULL,
    type            VARCHAR(16)  NOT NULL COMMENT 'TITLE / TOPIC / DESCRIPTION / IMAGE / CONTEXT',
    channel         VARCHAR(32)  NOT NULL DEFAULT 'ALL' COMMENT 'ALL / DOUYIN / XIAOHONGSHU / VIDEO_ACCOUNT',
    description     VARCHAR(255) NULL,
    current_version INT          NOT NULL DEFAULT 1,
    status          VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    created_by      CHAR(36)     NULL,
    created_at      DATETIME(6)  NOT NULL,
    updated_at      DATETIME(6)  NULL,
    KEY idx_pt_project (tenant_id, project_id, type, status),
    KEY idx_pt_system (scope, type),
    CONSTRAINT fk_pt_project FOREIGN KEY (project_id) REFERENCES client_project (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '提示词模板：标题、话题、描述、图片、上下文五类';

CREATE TABLE prompt_version (
    id          CHAR(36)    NOT NULL PRIMARY KEY COMMENT 'UUID',
    template_id CHAR(36)    NOT NULL,
    tenant_id   CHAR(36)    NULL,
    project_id  CHAR(36)    NULL,
    version_no  INT         NOT NULL,
    body        TEXT        NOT NULL,
    variables   JSON        NULL COMMENT '可替换变量名列表',
    created_by  CHAR(36)    NULL,
    created_at  DATETIME(6) NOT NULL,
    UNIQUE KEY uk_pv_version (template_id, version_no),
    CONSTRAINT fk_pv_template FOREIGN KEY (template_id) REFERENCES prompt_template (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '提示词版本：模板正文与变量，引用保持旧版本可查';

-- 系统模板（只读）：覆盖五类提示词，供项目复制后自定义
INSERT INTO prompt_template (id, scope, tenant_id, project_id, name, type, channel, description,
                             current_version, status, created_by, created_at)
VALUES
 ('11111111-1111-4111-8111-111111111111', 'SYSTEM', NULL, NULL, '标题｜卖点直述', 'TITLE', 'ALL',
  '围绕主营业务与区域，输出可直接使用的标题候选', 1, 'ACTIVE', NULL, UTC_TIMESTAMP(6)),
 ('22222222-2222-4222-8222-222222222222', 'SYSTEM', NULL, NULL, '话题｜行业词组合', 'TOPIC', 'ALL',
  '把行业词与场景词组合成话题标签', 1, 'ACTIVE', NULL, UTC_TIMESTAMP(6)),
 ('33333333-3333-4333-8333-333333333333', 'SYSTEM', NULL, NULL, '描述｜真实案例口吻', 'DESCRIPTION', 'ALL',
  '500～800 字描述，要求真实可核对，不夸大', 1, 'ACTIVE', NULL, UTC_TIMESTAMP(6)),
 ('44444444-4444-4444-8444-444444444444', 'SYSTEM', NULL, NULL, '图片｜场景提示词', 'IMAGE', 'ALL',
  '按区域与场景生成图片描述，保持一致风格', 1, 'ACTIVE', NULL, UTC_TIMESTAMP(6)),
 ('55555555-5555-4555-8555-555555555555', 'SYSTEM', NULL, NULL, '上下文｜品牌一致性', 'CONTEXT', 'ALL',
  '生成前的统一约束：名称、禁用词与事实核对', 1, 'ACTIVE', NULL, UTC_TIMESTAMP(6));

INSERT INTO prompt_version (id, template_id, tenant_id, project_id, version_no, body, variables, created_by, created_at)
VALUES
 ('11111111-1111-4111-8111-1111111111a1', '11111111-1111-4111-8111-111111111111', NULL, NULL, 1,
  '你是本地生活服务的内容编辑。基于品牌「{{brand}}」、主营「{{business}}」与区域「{{city}}」，
生成 {{count}} 个中文标题，每个 18～26 字，要求：
1. 至少一半包含区域词；2. 不夸大、不使用绝对化用语；3. 每条独占一行，不带序号以外的符号。',
  JSON_ARRAY('brand', 'business', 'city', 'count'), NULL, UTC_TIMESTAMP(6)),
 ('22222222-2222-4222-8222-2222222222a2', '22222222-2222-4222-8222-222222222222', NULL, NULL, 1,
  '为「{{business}}」生成 {{count}} 个话题标签，每个 2～8 个字，不带 # 号，覆盖服务项目、场景与区域三类，每行一个。',
  JSON_ARRAY('business', 'count'), NULL, UTC_TIMESTAMP(6)),
 ('33333333-3333-4333-8333-3333333333a3', '33333333-3333-4333-8333-333333333333', NULL, NULL, 1,
  '以「{{brand}}」的第一人称写 {{count}} 段描述，每段 {{length}} 字左右。必须使用资料中的真实优势与案例：{{advantages}}。
如果资料不足以支撑某句话，就不要写。不要出现"最""第一""保证"等绝对化用语，结尾可给出一条到店建议但不承诺效果。',
  JSON_ARRAY('brand', 'count', 'length', 'advantages'), NULL, UTC_TIMESTAMP(6)),
 ('44444444-4444-4444-8444-4444444444a4', '44444444-4444-4444-8444-444444444444', NULL, NULL, 1,
  '为「{{business}}」生成 {{count}} 条图片描述，用于文生图。每条包含主体、场景、光线与构图，风格统一为真实门店环境，不出现文字水印与人脸特写。',
  JSON_ARRAY('business', 'count'), NULL, UTC_TIMESTAMP(6)),
 ('55555555-5555-4555-8555-5555555555a5', '55555555-5555-4555-8555-555555555555', NULL, NULL, 1,
  '统一约束：品牌名必须使用「{{brand}}」；不得编造资质、奖项与案例；不得使用绝对化用语；
涉及价格与优惠时以资料中的数字为准，资料未提供则不写；输出前自检名称与事实是否与资料一致。',
  JSON_ARRAY('brand'), NULL, UTC_TIMESTAMP(6));
