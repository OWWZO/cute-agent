-- 20261228: 删除旧 openui 修复意图表 ai_agent_openui_repair_intent
-- 背景：智能界面已切 cute-ui JS 链路，修复意图落 ai_agent_cuteui_repair_intent
--       （迁移 db/migrations/20261224_cuteui_repair_intent.sql）。
--       全仓核查：旧表除本目录 20261018 建表迁移与历史文档外无任何代码引用
--       （无 Mapper / DAO / PO / SQL），删表对运行中系统无影响。
--
-- 执行约定（项目无 Flyway/Liquibase，手工执行）：ai-agent-station 库，低峰执行。
-- 本文件只登记迁移，不随应用启动自动执行；执行前先确认步骤 1 无代码引用。
--
-- 数据不可恢复：DROP 后旧 openui 时期的修复意图记录消失。
-- 如需保留，先执行步骤 2 的备份再删表。

-- ── 步骤 1：确认代码不再引用（仓库根目录执行，应无代码命中）──────────────────
-- git grep -rn "ai_agent_openui_repair_intent" -- "*.java" "*.xml" "*.yml"
-- 若仍有命中，说明部署的不是当前代码，立即中止。

-- ── 步骤 2：核对表存在与行数（可选备份）──────────────────────────────────────
SELECT TABLE_NAME, TABLE_ROWS, ENGINE
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = 'ai-agent-station'
  AND TABLE_NAME = 'ai_agent_openui_repair_intent';

-- CREATE TABLE ai_agent_openui_repair_intent_bak_20261228
--   AS SELECT * FROM ai_agent_openui_repair_intent;

-- ── 步骤 3：删表 ─────────────────────────────────────────────────────────────
DROP TABLE IF EXISTS ai_agent_openui_repair_intent;

-- ── 步骤 4：验证（期望空结果）────────────────────────────────────────────────
SELECT TABLE_NAME
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = 'ai-agent-station'
  AND TABLE_NAME = 'ai_agent_openui_repair_intent';

-- ── 回滚 ─────────────────────────────────────────────────────────────────────
-- 结构可由 db/migrations/20261018_openui_repair_intent.sql 重建；
-- 数据只能从步骤 2 的备份表恢复，无备份则不可恢复（旧链路已退役，默认不回滚）。
