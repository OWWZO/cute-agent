-- 034 审计修复第 1 阶段：删除零引用 runtime_run_view。
-- 生产代码零引用（只在 schema/旧迁移/文档出现），排障改读
-- runtime_work_items 与 v_ledger_run 安全投影；v_ledger_run 不动。
-- 幂等，可重复执行。
DROP VIEW IF EXISTS runtime_run_view;