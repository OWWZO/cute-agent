-- 034 审计修复第2阶段（缺口9）：派生管线机械保证。
-- 三张零代码空表删除（backlog 职责由 runtime_outbox pending/dead + 重试任务承担，
-- fields/text_segments 无消费者，搜索走 runtime_search_documents）。
DROP TABLE IF EXISTS runtime_derived_backlog;
DROP TABLE IF EXISTS agent_context_item_fields;
DROP TABLE IF EXISTS agent_context_text_segments;

-- resume 投影水位存量推进：取会话单一 SSE 时钟水位。
UPDATE agent_context_item_resume_projection p
JOIN agent_agents a ON a.agent_id = p.agent_id
JOIN sessions s ON s.session_id = a.session_id
SET p.last_event_seq = GREATEST(p.last_event_seq, COALESCE(s.event_seq, 0));
