-- 素材列表游标分页：按 (tenant, project, created_at, id) 倒序翻页。
-- 现有 idx_media_asset_list 以状态过滤为主；不分状态翻页时缺 id 会退化成文件排序。
-- 只加二级索引，不改表结构，历史数据无需回填。

ALTER TABLE media_asset
    ADD KEY idx_media_asset_page (tenant_id, project_id, created_at, id);
