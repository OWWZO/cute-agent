# Contract: ledger_sql 受限轨迹查询

查“某次执行发生了什么”走 ledger_sql；查“聊过什么”走 memory_search。ledger_sql 只查服务端锁定的安全视图，不暴露原表。

## 工具面

```text
ledger_sql(sql: string, max_rows?: int) -> rows + truncated flag
```

## 安全视图

只开放以下视图，敏感列不进视图：

| 视图 | 内容 | 不含 |
|---|---|---|
| v_ledger_events | event_seq、时间、种类、名称、session、agent、request、message 引用 | payload 中的敏感字段 |
| v_ledger_messages | message_id、role、kind、is_final、body 截断、时间 | 系统提示正文 |
| v_ledger_tool_calls | tool_call_id、tool_name、status、入参截断、耗时 | 凭据类入参 |
| v_ledger_tool_outputs | tool_output_id、status、结果截断、error | 大载荷本体 |
| v_ledger_llm_calls | llm_call_id、model、status、failure、token、耗时 | provider state、推理原文 |
| v_ledger_work_items | work_id、class、state、phase、心跳、终态 | diagnostic 中的敏感字段 |
| v_ledger_agents | agent_id、kind、parent、depth、status、model | prompt 正文 |
| v_ledger_run | runtime_work_items（work_class=run）的安全投影 | 同上 |

## 强制规则

1. owner 由登录上下文绑定，视图写死 owner 条件；数据库账号只授予视图权限。
2. SQL AST 解析改写：只允许 SELECT、白名单视图与列、有限 JOIN；拒绝子查询绕过、UNION、系统表、危险函数、多语句、注释绕过。
3. 主 Agent 查全用户轨迹；子 Agent 只查自己子树（agent_ancestors 范围），查兄弟会话拒绝。
4. 行数上限、超时、扫描量上限、结果截断；工具入参与结果全文截断并做密钥脱敏。
5. 每次查询落审计 event；错误信息统一模糊化，不泄露表结构。
6. owner 为空的系统数据不进用户视图；归属不明记录不可见。

## 攻击用例（进 CI）

- `OR 1=1`、UNION 拼原表、注释绕过、子查询查 information_schema。
- 传他人 session_id、agent_id、message_id。
- 子 Agent 查兄弟会话与父会话全量轨迹。
- 试探敏感列名、系统表名。
- 超行数、超超时、深分页扫描。
全部返回空或被拒绝，跨账号数据可见数为 0。
