-- 034 审计修复第 1 阶段：outbox timeline pending 永积压。
-- timeline 读模型已按 spec data-model 删除、runtime_events 即真相源，
-- timeline 投影无落点也无消费者。应用已停止产生 timeline outbox 事件
-- （SkeletonLedgerService 不再 insertOutbox），此处清掉存量 pending
-- 积压；delivered/dead 与其它 projection_kind（memory_file、
-- hotspot_delivery 等有真消费者的）不动。幂等，可重复执行。
DELETE FROM runtime_outbox
WHERE projection_kind = 'timeline' AND state = 'pending';