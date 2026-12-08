-- V16 P2 平台原生定时：发布项保存平台排期计划标识。
-- 原生定时在提交窗口内提前提交，平台返回计划标识；确认后不立即发送，等待查询结果。

ALTER TABLE publish_item
    ADD COLUMN platform_plan_id VARCHAR(128) NULL
        COMMENT '平台原生排期计划标识，提交成功后写入；非原生定时为空';
