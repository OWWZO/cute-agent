-- 034 终审收尾：runtime_events.event_seq 列注释口径修正。
-- event_seq 是账本因果坐标（全库自增排序与归属追溯），不是 SSE 续传
-- 水位；续传水位为会话投影序号（SessionEventClock 发号、与快照 seq
-- 同值）。schema.sql 已同步注释，本迁移只改注释、不改列类型与数据，
-- 幂等，可重复执行。

ALTER TABLE runtime_events
    MODIFY COLUMN event_seq BIGINT NOT NULL AUTO_INCREMENT
    COMMENT '账本因果坐标（非 SSE 续传水位，续传为会话投影序号）';
