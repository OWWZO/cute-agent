-- 一次性存量清理（不自动执行）。
-- 目标：2026-12-02 会话里被 TaskStop 打断后永久停在 RUNNING 的 run 3054 / 3055，
-- 以及 run 3057 名下仍 running 的父侧 Agent 工具行 29746。
--
-- 执行前先备份；执行前后各查一次计数。

CREATE TABLE IF NOT EXISTS `ai_agent_dialogue_run_bak_20261206` AS
SELECT * FROM `ai_agent_dialogue_run` WHERE id IN (3054, 3055, 3057);

CREATE TABLE IF NOT EXISTS `ai_agent_tool_invocation_bak_20261206` AS
SELECT * FROM `ai_agent_tool_invocation` WHERE run_id IN (3054, 3055, 3057) OR id = 29746;

CREATE TABLE IF NOT EXISTS `ai_agent_llm_invocation_bak_20261206` AS
SELECT * FROM `ai_agent_llm_invocation` WHERE run_id IN (3054, 3055, 3057);

-- 执行前计数
SELECT 'before_runs' AS phase,
       SUM(status = 0) AS running_runs
FROM `ai_agent_dialogue_run`
WHERE id IN (3054, 3055);

SELECT 'before_tools' AS phase, COUNT(*) AS running_tools
FROM `ai_agent_tool_invocation`
WHERE (run_id IN (3054, 3055) OR id = 29746)
  AND status = 0
  AND finished_at IS NULL;

-- run 3054 / 3055：STOPPED + TASK_STOP
UPDATE `ai_agent_dialogue_run`
SET status = 4,
    error_code = 'TASK_STOP',
    error_msg = '被父 Agent 通过 TaskStop 停止（存量清理）',
    finished_at = NOW(),
    update_time = NOW()
WHERE id IN (3054, 3055)
  AND status = 0;

-- 关闭这两个 run 名下残留的 running 子行
UPDATE `ai_agent_tool_invocation`
SET status = 4,
    error_msg = '被父 Agent 通过 TaskStop 停止（存量清理）',
    finished_at = NOW(),
    update_time = NOW()
WHERE run_id IN (3054, 3055)
  AND status = 0
  AND finished_at IS NULL;

UPDATE `ai_agent_llm_invocation`
SET status = 4,
    finish_reason = 'cancelled',
    failure_code = 'TASK_STOP',
    error_msg = '被父 Agent 通过 TaskStop 停止（存量清理）',
    finished_at = NOW(),
    update_time = NOW()
WHERE run_id IN (3054, 3055)
  AND status = 0
  AND finished_at IS NULL;

-- run 3057 的父侧 Agent 工具行
UPDATE `ai_agent_tool_invocation`
SET status = 4,
    error_msg = '被父 Agent 通过 TaskStop 停止（存量清理）',
    finished_at = NOW(),
    update_time = NOW()
WHERE id = 29746
  AND status = 0
  AND finished_at IS NULL;

-- 3057 已有 STOPPED 状态但 error_code 为空：补原因码
UPDATE `ai_agent_dialogue_run`
SET error_code = 'TASK_STOP',
    error_msg = '被父 Agent 通过 TaskStop 停止（存量清理）',
    update_time = NOW()
WHERE id = 3057
  AND status = 4
  AND error_code IS NULL;

-- 执行后计数（都应为 0）
SELECT 'after_runs' AS phase,
       SUM(status = 0) AS running_runs
FROM `ai_agent_dialogue_run`
WHERE id IN (3054, 3055);

SELECT 'after_tools' AS phase, COUNT(*) AS running_tools
FROM `ai_agent_tool_invocation`
WHERE (run_id IN (3054, 3055) OR id = 29746)
  AND status = 0
  AND finished_at IS NULL;
