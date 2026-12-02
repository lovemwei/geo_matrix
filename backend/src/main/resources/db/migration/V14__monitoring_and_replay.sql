-- V14 运行保障：渠道事件重放与流水复核。
-- grain_ledger 增加自增序号，恢复演练按流水顺序复核算粒余额，避免依赖创建时间排序。

ALTER TABLE grain_ledger
    ADD COLUMN seq BIGINT NULL COMMENT '流水顺序，恢复演练按此复核余额';

SET @r = 0;
UPDATE grain_ledger SET seq = (@r := @r + 1) ORDER BY created_at, id;

ALTER TABLE grain_ledger
    MODIFY COLUMN seq BIGINT NOT NULL AUTO_INCREMENT,
    ADD KEY idx_grain_ledger_seq (seq);
