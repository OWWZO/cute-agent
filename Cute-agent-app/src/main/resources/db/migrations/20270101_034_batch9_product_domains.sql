-- spec 034 第 9 批：产品域按路线落地
-- 预留域（activity/goals/spaces/ideas/feed 扩展/media 理解/ingest 扩展/
-- self_improvement/device/workflow/reactions）只登记契约、不建表，见
-- data-model.md 预留域契约节；功能立项时单独出 speckit 规格再建。
-- scheduler 四表（cron_mutations/resume 两表/terminal_signals）第 7 批已建，
-- 本批接线写入与唤醒，不新增 scheduler 表。
-- ai_agent_external_event 收编 runtime_work_items（work_class=external_event，
-- ext_* 扩展列）+ runtime_events 审计 + agent_message_mailbox 投递；
-- ai_agent_event_subscription 收编 scheduler_jobs（job_kind=event_subscription）。
-- 已有旧表的开发库手动执行本迁移；全新库走 schema.sql + data.sql，不要跑本迁移。

ALTER TABLE runtime_work_items
    ADD COLUMN ext_event_id VARCHAR(64) NULL COMMENT '扩展列：外部事件ID',
    ADD COLUMN ext_event_type VARCHAR(64) NULL COMMENT '扩展列：外部事件类型',
    ADD COLUMN ext_idempotency_key VARCHAR(160) NULL COMMENT '扩展列：外部事件幂等键',
    ADD COLUMN ext_delivery_mode VARCHAR(16) NULL COMMENT '扩展列：WAKE_NOW/INBOX_ONLY',
    ADD COLUMN ext_trust_level VARCHAR(32) NULL COMMENT '扩展列：信任级别',
    ADD COLUMN ext_summary VARCHAR(1024) NULL COMMENT '扩展列：事件摘要',
    ADD COLUMN ext_payload_json MEDIUMTEXT NULL COMMENT '扩展列：事件载荷',
    ADD COLUMN ext_occurred_at_ms BIGINT NULL COMMENT '扩展列：事件发生时间',
    ADD COLUMN ext_received_at_ms BIGINT NULL COMMENT '扩展列：事件接收时间',
    ADD COLUMN ext_replay_count INT NOT NULL DEFAULT 0 COMMENT '扩展列：重放次数',
    ADD COLUMN ext_version BIGINT NOT NULL DEFAULT 0 COMMENT '扩展列：乐观锁版本',
    ADD COLUMN ext_superseded_by_event_id VARCHAR(64) NULL COMMENT '扩展列：取代本行的新事件ID',
    ADD KEY idx_work_items_ext_event (work_class, ext_event_id);

INSERT IGNORE INTO runtime_work_items (
    work_id, session_id, source, work_class, state, status, queue, dedupe_key,
    ext_event_id, ext_event_type, ext_idempotency_key, ext_delivery_mode,
    ext_trust_level, ext_summary, ext_payload_json, ext_occurred_at_ms,
    ext_received_at_ms, error_msg, ext_replay_count, ext_version,
    ext_superseded_by_event_id, deleted, created_at, updated_at)
SELECT CONCAT('ext-event:', event_id), target_session_id, source, 'external_event',
       LOWER(status), status, 'external_event', CONCAT(source, ':', idempotency_key),
       event_id, event_type, idempotency_key, delivery_mode, trust_level, summary,
       payload_json, occurred_at_ms, received_at_ms, error_msg, replay_count,
       version, superseded_by_event_id, deleted, create_time, update_time
FROM ai_agent_external_event;

INSERT IGNORE INTO scheduler_jobs (
    job_id, owner_user_id, job_name, job_kind, payload_json, status)
SELECT UUID(), NULL, CONCAT('event-sub:', id), 'event_subscription',
       JSON_OBJECT('legacyId', id, 'source', source, 'filterJson', filter_json,
                   'targetSessionId', target_session_id, 'deliveryMode', delivery_mode),
       CASE WHEN enabled = 1 AND deleted = 0 THEN 'active' ELSE 'disabled' END
FROM ai_agent_event_subscription;

DROP TABLE IF EXISTS ai_agent_external_event;
DROP TABLE IF EXISTS ai_agent_event_subscription;
