-- B2 补齐：文本资源加业务分类，供按分类维护与后续智能制图派生标题使用。
-- 分类可空：历史数据与 AI 产物默认不带分类，由运营在页面上归类；同项目按 (kind, category) 聚合成筛选项。

ALTER TABLE text_resource
    ADD COLUMN category VARCHAR(64) NULL COMMENT '业务分类，例如 品牌词／长尾词／同城' AFTER kind,
    ADD KEY idx_text_category (tenant_id, project_id, kind, category, status);
