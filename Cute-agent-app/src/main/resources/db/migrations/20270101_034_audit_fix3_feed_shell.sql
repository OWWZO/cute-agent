-- 034 审计修复第 3 阶段（缺口 13）：feed 空壳表退役。
-- feed_prompts/feed_runs/feed_run_steps 建而未用：提示词在代码/配置、
-- 运行账在 runtime_work_items 与 scheduler_job_runs，无任何读写方。
-- 二选一取删，不留兼容；HotspotStartupValidator 必需表清单同步移除。
DROP TABLE IF EXISTS feed_run_steps;
DROP TABLE IF EXISTS feed_runs;
DROP TABLE IF EXISTS feed_prompts;
