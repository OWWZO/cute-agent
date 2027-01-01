-- 034 审计修复第2阶段（缺口8）：引用列与因果链存量回填。
-- 代码侧已真填：context_item tool_call_id/tool_output_id/event_seq/llm_call_id、
-- event message_id/root/parent、request parent/root、backfill agent_id 不再写 sessionId。

-- agent_id 误写 session_id 的工具/LLM 调用行，按 agent_agents 修正。
UPDATE runtime_tool_calls t
JOIN agent_agents a ON a.session_id = t.session_id
SET t.agent_id = a.agent_id
WHERE t.agent_id = t.session_id;

UPDATE runtime_llm_calls l
JOIN agent_agents a ON a.session_id = l.session_id
SET l.agent_id = a.agent_id
WHERE l.agent_id = l.session_id;

-- context_item 引用列：tool_call_id 从 variant_json 提升为真列。
UPDATE agent_context_items
SET tool_call_id = JSON_UNQUOTE(JSON_EXTRACT(variant_json, '$.toolCallId'))
WHERE tool_call_id IS NULL
  AND JSON_EXTRACT(variant_json, '$.toolCallId') IS NOT NULL;

UPDATE agent_context_items ci
JOIN runtime_tool_outputs o ON o.tool_call_id = ci.tool_call_id
SET ci.tool_output_id = o.tool_output_id
WHERE ci.tool_output_id IS NULL AND ci.tool_call_id IS NOT NULL;

UPDATE agent_context_items ci
SET ci.event_seq = (SELECT MAX(e.event_seq) FROM runtime_events e
                    WHERE e.request_id = ci.request_id)
WHERE ci.event_seq IS NULL AND ci.request_id IS NOT NULL;

UPDATE agent_context_items ci
SET ci.llm_call_id = (SELECT l.llm_call_uuid FROM runtime_llm_calls l
                      WHERE l.request_id = ci.request_id
                      ORDER BY l.created_at DESC LIMIT 1)
WHERE ci.llm_call_id IS NULL
  AND ci.item_kind IN ('assistant_message', 'llm_response')
  AND ci.request_id IS NOT NULL;

-- runtime_requests 因果：子会话请求按派发账本回填父/根。
UPDATE runtime_requests r
SET r.parent_request_id = (
        SELECT sp.parent_request_id FROM agent_subagent_spawns sp
        WHERE sp.child_session_id = r.session_id
          AND sp.parent_request_id IS NOT NULL
        ORDER BY sp.run_no DESC LIMIT 1)
WHERE r.parent_request_id IS NULL;

UPDATE runtime_requests r
JOIN runtime_requests parent ON parent.request_id = r.parent_request_id
SET r.root_request_id = parent.root_request_id
WHERE r.parent_request_id IS NOT NULL
  AND r.root_request_id = r.request_id;

-- runtime_events 关联 message/root/parent。
UPDATE runtime_events e
JOIN runtime_requests r ON r.request_id = e.request_id
SET e.root_request_id = r.root_request_id,
    e.parent_request_id = r.parent_request_id
WHERE e.request_id IS NOT NULL
  AND (e.root_request_id IS NULL OR e.root_request_id = e.request_id);

UPDATE runtime_events e
SET e.message_id = (SELECT m.message_id FROM runtime_messages m
                    WHERE m.request_id = e.request_id
                      AND (e.role IS NULL OR m.role = e.role)
                    ORDER BY m.created_at DESC LIMIT 1)
WHERE e.message_id IS NULL AND e.request_id IS NOT NULL;
