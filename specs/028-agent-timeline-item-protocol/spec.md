# Agent Timeline Item Protocol

## Goal

把实时 SSE 与历史回放统一到后端生成的 `TimelineItem` 语义协议。Execution Ledger 仍是唯一执行事实源；新增窄表只保存时间线目录，不复制正文、推理、工具结果或产物内容。

## Non-Goals

- 不新增完整事件大表。
- 不新增通用 checkpoint / resume。
- 不改变现有 SSE endpoint、心跳、断线重连或 `Last-Event-ID` 语义。
- 不改变用户可见的时间线、工具卡、文件卡、多 Agent 展示和交互。
- 不重构无关 Agent runtime。

## Required Behavior

1. 每个逻辑时间线项拥有稳定 `itemId`。
2. 同一工具调用从 `RUNNING` 到 `COMPLETED/FAILED` 始终只有一张逻辑卡。
3. Ledger 与时间线目录在同一事务中写入；目录写入失败必须回滚本次 Ledger 写入。
4. `orderKey` 首次写入后不可变；后到事件只能更新状态和 `updatedSeq`。
5. live 与 history 由同一套 `TimelineItem` 语义生成前端 payload。
6. `stream.closed` 只表示观察流关闭，不表示 run 结束。
7. 旧 run 没有目录时，history 当前请求从 Ledger 投影；目录随后可重建。
8. 历史读取必须按 run 批量取完整内容，禁止逐 item 查询。
9. 多 Agent 子会话明细只能出现在子 session 的 timeline；父 timeline 只保留摘要卡。

## Acceptance

- 中间 assistant 回复夹在工具项之间，刷新后最终答案不丢失。
- 工具 running/completed 事件不产生重复工具卡。
- `Last-Event-ID` 重放保持 item 顺序和最终状态。
- live 最终 item 与 history item 逐项一致。
- 20 个 run 的历史页没有 N+1 查询，`EXPLAIN` 命中 run/session 索引。
- `mvn test`、`pnpm test`、`pnpm build`、`pnpm lint` 通过。
