-- 034 审计修复：删除 runtime_event_payload_fields 死表。
-- 该表自建表以来无任何生产写入方（只有保留期清理在删空表），
-- 事件字段查询走 runtime_events.payload_json。schema.sql 已同步删表，
-- FR-025 表述已修订。幂等，可重复执行。

DROP TABLE IF EXISTS runtime_event_payload_fields;
