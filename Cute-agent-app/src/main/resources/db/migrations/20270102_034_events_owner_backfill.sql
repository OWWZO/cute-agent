-- 034 审计修复：runtime_events / background work item owner 存量回填。
-- timeline 事件（llm/tool/system）写入时只由 sessions 派生 owner，
-- 会话行缺失时落 NULL、ledger 视图（owner 非空过滤）不可见。
-- 写入方已改派生链 session -> request -> run -> agent 身份，本迁移按同链回填。
-- background work item 同理按 session/root/parent/request 回填。
-- 派生链全无来源的孤儿 timeline 事件（会话与 request 均已不存在，
-- timeline 本是派生读模型、按会话读取已无入口）删除，不猜测归属（FR-012）。
-- 幂等，可重复执行。

UPDATE runtime_events e
JOIN sessions s ON s.session_id = e.session_id
SET e.owner_user_id = s.owner_user_id
WHERE e.owner_user_id IS NULL AND s.owner_user_id IS NOT NULL;

UPDATE runtime_events e
JOIN runtime_requests r ON r.request_id = e.request_id
SET e.owner_user_id = r.owner_user_id
WHERE e.owner_user_id IS NULL;

UPDATE runtime_events e
JOIN runtime_work_items w
  ON w.work_class = 'run' AND w.request_id = e.request_id
SET e.owner_user_id = w.owner_user_id
WHERE e.owner_user_id IS NULL AND w.owner_user_id IS NOT NULL;

UPDATE runtime_events e
JOIN agent_agents a ON a.session_id = e.session_id
SET e.owner_user_id = a.owner_user_id
WHERE e.owner_user_id IS NULL AND a.owner_user_id IS NOT NULL;

UPDATE runtime_work_items w
JOIN sessions s ON s.session_id = w.session_id
SET w.owner_user_id = s.owner_user_id
WHERE w.work_class = 'background' AND w.owner_user_id IS NULL
  AND s.owner_user_id IS NOT NULL;

UPDATE runtime_work_items w
JOIN sessions s ON s.session_id = w.root_session_id
SET w.owner_user_id = s.owner_user_id
WHERE w.work_class = 'background' AND w.owner_user_id IS NULL
  AND s.owner_user_id IS NOT NULL;

UPDATE runtime_work_items w
JOIN sessions s ON s.session_id = w.parent_session_id
SET w.owner_user_id = s.owner_user_id
WHERE w.work_class = 'background' AND w.owner_user_id IS NULL
  AND s.owner_user_id IS NOT NULL;

UPDATE runtime_work_items w
JOIN runtime_requests r ON r.request_id = w.parent_request_id
SET w.owner_user_id = r.owner_user_id
WHERE w.work_class = 'background' AND w.owner_user_id IS NULL;

DELETE e FROM runtime_events e
WHERE e.owner_user_id IS NULL
  AND e.event_name IN ('timeline_item', 'timeline_item_deleted')
  AND NOT EXISTS (SELECT 1 FROM sessions s WHERE s.session_id = e.session_id)
  AND NOT EXISTS (SELECT 1 FROM runtime_requests r WHERE r.request_id = e.request_id)
  AND NOT EXISTS (SELECT 1 FROM runtime_work_items w
                  WHERE w.work_class = 'run' AND w.request_id = e.request_id)
  AND NOT EXISTS (SELECT 1 FROM agent_agents a WHERE a.session_id = e.session_id);
