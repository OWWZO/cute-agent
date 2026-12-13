-- 修复历史误判：中途指导消息已经写进工作记忆，但 lease 过期后被同一 run
-- 反复 claim，attempt_count 先到上限，failExhausted 在 ACK 之前把行标成 FAILED。
-- 仅收口能精确证明已投递的行：同 session、source_run_id 对应 run 的工作记忆里，
-- 存在与注入包裹完全一致的 USER 消息。

UPDATE ai_agent_session_inbox i
JOIN ai_agent_dialogue_run r
  ON r.request_id = i.source_run_id
 AND r.deleted = 0
JOIN ai_agent_working_memory_message m
  ON m.session_id = i.session_id
 AND m.run_id = r.id
 AND m.role = 'USER'
 AND m.deleted = 0
 AND m.content = CONCAT(
       '<system-reminder>\nThe user sent a mid-run guidance message. ',
       'Follow it carefully for the rest of this run.\n</system-reminder>\n\n',
       TRIM(JSON_UNQUOTE(JSON_EXTRACT(i.payload_json, '$.text'))))
SET i.state = 'DELIVERED',
    i.delivered_at_ms = COALESCE(i.delivered_at_ms, UNIX_TIMESTAMP() * 1000),
    i.claimed_by_run_id = NULL,
    i.lease_until_ms = NULL,
    i.next_attempt_at_ms = NULL,
    i.last_error_code = NULL,
    i.last_error_msg = NULL,
    i.update_time = NOW()
WHERE i.kind = 'USER_MESSAGE'
  AND i.state = 'FAILED'
  AND i.deleted = 0;
