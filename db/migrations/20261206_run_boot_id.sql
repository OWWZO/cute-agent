-- 运行终态窄看门狗：区分「本进程漏结算」与「进程重启留下的孤儿」。
-- 只加列、不回填：历史行 boot_id 为 NULL，按「未知 boot」处理，不误判成本进程。

ALTER TABLE `ai_agent_dialogue_run`
    ADD COLUMN `boot_id` VARCHAR(64) NULL COMMENT '写入该 run 的进程启动标识' AFTER `entry_agent`;
