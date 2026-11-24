-- 20261123: 清理 ai_agent_session_todo 的历史软删除行
--
-- 背景：
--   旧写入路径是「先软删（deleted=1）再插新行（deleted=0）」。
--   唯一键为 (session_id, task_id, deleted)，因此第二次整表替换会再软删一次
--   已存在的 deleted=1 行，直接撞唯一键。异常在 SessionTaskListStore 里被吞掉，
--   表现为「实时 Todo 正确，刷新后回到第一次的旧快照」。
--
--   代码已改为物理删除（deleteAllBySessionId），本文件只负责清理历史残留行。
--
-- 执行方式：项目没有 Flyway/Liquibase，本文件由人工执行。
-- 执行前请先做一次备份与计数核对（见下）。

-- 0) 执行前计数：记录 soft_deleted 基线
-- SELECT session_id, COUNT(*) AS total,
--        SUM(deleted = 0) AS live, SUM(deleted = 1) AS soft_deleted
-- FROM ai_agent_session_todo GROUP BY session_id ORDER BY MAX(update_time) DESC LIMIT 10;

-- 1) 备份（只备份软删除行，体积可控）
CREATE TABLE IF NOT EXISTS `ai_agent_session_todo_bak_softdel_20261123` AS
SELECT * FROM `ai_agent_session_todo` WHERE `deleted` = 1;

-- 2) 清理历史软删除行
DELETE FROM `ai_agent_session_todo` WHERE `deleted` = 1;

-- 3) 执行后校验：soft_deleted 必须全为 0
-- SELECT session_id, COUNT(*) AS total,
--        SUM(deleted = 0) AS live, SUM(deleted = 1) AS soft_deleted
-- FROM ai_agent_session_todo GROUP BY session_id ORDER BY MAX(update_time) DESC LIMIT 10;
