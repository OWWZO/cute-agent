-- 事件网关：把「重试抢占」从状态覆盖改成乐观锁 CAS。
--
-- 旧实现 reopenForRetry 对 RECEIVED 是空操作，两个并发 retry 都能把
-- FAILED/RECEIVED 改成 RECEIVED 然后双双处理；换 eventId 重试时旧行还会
-- 永远停在 RECEIVED。这里加 version 做条件更新，并补 SUPERSEDED 终态。

ALTER TABLE ai_agent_external_event
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号';

ALTER TABLE ai_agent_external_event
    ADD COLUMN superseded_by_event_id VARCHAR(64) NULL COMMENT '同幂等键下替代本行的新事件ID';

ALTER TABLE ai_agent_external_event
    MODIFY COLUMN status VARCHAR(16) NOT NULL
    COMMENT 'RECEIVED|PROCESSING|ROUTED|IGNORED|FAILED|REJECTED|SUPERSEDED';

ALTER TABLE ai_agent_external_event
    ADD KEY idx_external_event_status (status, received_at_ms);
