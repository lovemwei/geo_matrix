-- S3 视频规格：入库时读取时长与分辨率，并抽封面帧（设计文档 §4 视频校验）。
-- 时长以毫秒保存；封面帧复用 media_variant 的 THUMBNAIL。

ALTER TABLE media_asset
    ADD COLUMN duration_ms BIGINT NULL COMMENT '视频时长（毫秒），图片为空';
