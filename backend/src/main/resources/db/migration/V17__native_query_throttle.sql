-- V17 平台原生定时结果查询节流：记录最近一次查询时间。
-- 按状态扫描复用既有 idx_item_due (status, scheduled_at)，不重复建同构索引。

ALTER TABLE publish_item
    ADD COLUMN last_query_at DATETIME(6) NULL COMMENT '原生定时最近一次结果查询时间，用于查询节流';
