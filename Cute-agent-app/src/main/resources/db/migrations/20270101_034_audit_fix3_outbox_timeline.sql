-- 034 审计修复第 3 阶段（第 2 阶段遗留）：开发库 timeline outbox
-- pending 积压清理。生产已停产（第 1 阶段 972c0f389）且迁移
-- 20270101_034_audit_fix2_outbox_timeline 已清过一轮；开发库仍有
-- 64 条 pending（停产前存量/重放），timeline 投影无消费者，
-- 直接删除，不进死信、不保留正文。
DELETE FROM runtime_outbox
WHERE projection_kind = 'timeline' AND state = 'pending';
