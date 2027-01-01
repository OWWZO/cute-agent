-- spec 034 审计修复第2阶段第1批：子 Agent 生命周期接通生产链。
-- guidance 与 session inbox 统一状态机（queued->PENDING、terminal->DELIVERED），
-- 排队指导可被 SendMessage 唤醒/注入时合并消费，不再只进不出。
UPDATE agent_message_mailbox
SET state = 'PENDING'
WHERE submission_kind = 'guidance' AND state = 'queued';

UPDATE agent_message_mailbox
SET state = 'DELIVERED'
WHERE submission_kind = 'guidance' AND state = 'terminal';

-- ancestors/spawn/progress 的 id 空间统一为运行时 agentId：
-- 子会话 id 是 sub_<agentId> 确定性派生，存量混写会让整树取消查不到孙 Agent。
UPDATE agent_ancestors
SET ancestor_agent_id = SUBSTRING(ancestor_agent_id, 5)
WHERE ancestor_agent_id LIKE 'sub\_%';

UPDATE agent_ancestors
SET agent_id = SUBSTRING(agent_id, 5)
WHERE agent_id LIKE 'sub\_%';

UPDATE agent_subagent_spawns
SET parent_agent_id = SUBSTRING(parent_agent_id, 5)
WHERE parent_agent_id LIKE 'sub\_%';

UPDATE agent_subagent_spawns
SET child_agent_id = SUBSTRING(child_agent_id, 5)
WHERE child_agent_id LIKE 'sub\_%';

UPDATE agent_subagent_progress
SET parent_agent_id = SUBSTRING(parent_agent_id, 5)
WHERE parent_agent_id LIKE 'sub\_%';

UPDATE agent_subagent_progress
SET child_agent_id = SUBSTRING(child_agent_id, 5)
WHERE child_agent_id LIKE 'sub\_%';
