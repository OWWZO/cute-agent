-- 用户可见轮次身份：主 run 的 turn_id 等于 request_id；
-- HITL / Plan / DesktopControl 续跑继承源 run 的 turn_id。
ALTER TABLE ai_agent_dialogue_run
    ADD COLUMN turn_id VARCHAR(64) NULL COMMENT '用户可见轮次ID；续跑 run 共享源轮次' AFTER request_id,
    ADD KEY idx_dialogue_session_turn (session_id, deleted, turn_id);

-- 历史主 run：一轮就是自己的 requestId。
UPDATE ai_agent_dialogue_run
SET turn_id = request_id
WHERE turn_id IS NULL
  AND request_id NOT LIKE 'resume\_%';

-- 历史续跑：优先从三个 HITL 来源表恢复源 run，再继承源 run 已回填的 turn_id。
UPDATE ai_agent_dialogue_run r
JOIN ai_agent_user_question q
  ON q.resume_request_id = r.request_id
 AND q.deleted = 0
JOIN ai_agent_dialogue_run source
  ON source.request_id = q.source_request_id
 AND source.deleted = 0
SET r.turn_id = COALESCE(source.turn_id, source.request_id)
WHERE r.turn_id IS NULL
  AND r.request_id LIKE 'resume\_%';

UPDATE ai_agent_dialogue_run r
JOIN ai_agent_plan_approval p
  ON p.resume_request_id = r.request_id
 AND p.deleted = 0
JOIN ai_agent_dialogue_run source
  ON source.request_id = p.source_request_id
 AND source.deleted = 0
SET r.turn_id = COALESCE(source.turn_id, source.request_id)
WHERE r.turn_id IS NULL
  AND r.request_id LIKE 'resume\_%';

UPDATE ai_agent_dialogue_run r
JOIN ai_agent_desktop_control d
  ON d.resume_request_id = r.request_id
 AND d.deleted = 0
JOIN ai_agent_dialogue_run source
  ON source.request_id = d.source_request_id
 AND source.deleted = 0
SET r.turn_id = COALESCE(source.turn_id, source.request_id)
WHERE r.turn_id IS NULL
  AND r.request_id LIKE 'resume\_%';

-- 无法追溯源 run 的旧续跑只能退化为独立轮次；新链路不会再产生这种数据。
UPDATE ai_agent_dialogue_run
SET turn_id = request_id
WHERE turn_id IS NULL;
