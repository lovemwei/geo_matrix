-- B5 智能体中心（复刻方案「提示词与智能体」）：先做目录与系统提示词，聊天能力等模型权限到位再开。
-- 智能体按项目隔离，同项目内名称唯一；关联知识库用逗号分隔的 ID，最多 5 个。

CREATE TABLE agent_definition
(
    id                  CHAR(36)      NOT NULL PRIMARY KEY COMMENT 'UUID',
    tenant_id           CHAR(36)      NOT NULL,
    project_id          CHAR(36)      NOT NULL,
    name                VARCHAR(64)   NOT NULL,
    category            VARCHAR(64)   NOT NULL COMMENT '分类，例如 客服／文案／选题',
    description         VARCHAR(500)  NULL,
    system_prompt       VARCHAR(2000) NOT NULL COMMENT '系统提示词；当前只保存与展示，不调用模型',
    knowledge_base_ids  VARCHAR(512)  NULL COMMENT '关联知识库 ID，逗号分隔，最多 5 个',
    status              VARCHAR(16)   NOT NULL COMMENT 'ACTIVE / ARCHIVED',
    created_by          CHAR(36)      NOT NULL,
    created_at          DATETIME(6)   NOT NULL,
    updated_at          DATETIME(6)   NULL,
    UNIQUE KEY uk_agent_name (project_id, name),
    KEY idx_agent_list (tenant_id, project_id, category, status, created_at),
    CONSTRAINT fk_agent_project FOREIGN KEY (project_id) REFERENCES client_project (id),
    CONSTRAINT fk_agent_tenant FOREIGN KEY (tenant_id) REFERENCES tenant (id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '智能体目录：分类、系统提示词与关联知识库';
