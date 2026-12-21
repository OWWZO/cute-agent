-- 结算看门狗多实例安全：用「心跳租约」代替「bootId 不同就认定进程已死」。
--
-- boot_id 已经是每次启动唯一的实例身份，缺的是「该实例仍然活着」的证据：
-- 多实例部署时，实例 A 看到实例 B 刚跑完但还没结算的 run，会因为 boot_id
-- 不同而直接写成 SERVER_RESTART，把真实终态和摘要覆盖掉。
--
-- 每个实例周期性给自己名下 RUNNING 的 run 打心跳；看门狗只处理
-- 本实例 / 历史 NULL / 心跳过期的行。

ALTER TABLE `ai_agent_dialogue_run`
    ADD COLUMN `heartbeat_at` DATETIME(3) NULL
        COMMENT '所属实例最近一次心跳；看门狗据此判断实例是否仍存活' AFTER `boot_id`;

ALTER TABLE `ai_agent_dialogue_run`
    ADD KEY `idx_dialogue_run_status_heartbeat` (`status`, `deleted`, `heartbeat_at`);
