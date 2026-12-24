# Quickstart: Hermes-Style Full Context Compaction

## 1. 前置

- 分支：`024-hermes-full-compact`
- 阅读：
  - [spec.md](./spec.md)
  - [plan.md](./plan.md)
  - [research.md](./research.md)
  - [data-model.md](./data-model.md)
  - [contracts/](./contracts/)
  - 根 `CLAUDE.md` Persistence Architecture（ledger 唯一主路径）

## 2. 推荐实现顺序

1. `CompactionBudget` + `application.yml` 新默认值（`session-memory-enabled: false`、ratio/head/序列化/120s）
2. `CompactionPrompt`：结构化模板、prefix/END、清洗；兼容旧 continuation 识别
3. `WorkingMemoryCompactor`：切窗（head/tail/锚点）、序列化辅助、grounding、角色/merge、本地 fallback
4. `SessionContextCompactionServiceImpl.fullCompact`：迭代更新、超时、永久 abort、熔断→fallback、策略审计
5. 绕过默认 session-memory 主路径
6. 单测锁死 US1–US5 关键断言
7. 回归 working memory / mid-run compact

## 3. 配置示例

```yaml
autobots:
  autoagent:
    compaction:
      enabled: true
      llm-enabled: true
      micro-enabled: false
      session-memory-enabled: false
      buffer-tokens: 13000
      max-output-reserve: 20000
      summary-target-ratio: 0.20
      protect-first-n: 3
      protect-last-n: 8
      content-max-chars: 6000
      content-head-chars: 4000
      content-tail-chars: 1500
      summary-input-max-chars: 160000
      summarizer-timeout-seconds: 120
      max-consecutive-failures: 3
      mid-run-enabled: true
      persist-projection: true
      audit-enabled: true
```

## 4. 验证命令

### 编译

```powershell
chcp 65001
mvn --% -pl Reactor-agent-domain,Reactor-agent-infrastructure,Reactor-agent-app -am compile -DskipTests
```

### 聚焦测试

```powershell
chcp 65001
mvn --% test -pl Reactor-agent-app -Dtest=WorkingMemoryCompactorTest -DskipTests=false
```

实现后补充服务级测试类名到命令中（见 plan Verification Plan）。

### 手工冒烟

1. 构造超阈值长会话，触发请求入口或 mid-run 压缩
2. 检查 working memory：handoff（新前缀）+ recent tail；最新 user 仍可行动
3. 再聊几轮再次超限：确认迭代更新而非静默丢 middle
4. 查 `ai_agent_working_memory_compaction.strategy` 为四策略之一
5. 确认 ledger 历史回放仍完整

## 5. 完成定义（DoD）

- Spec US1–US5 验收场景有对应测试或可重复手工步骤
- 默认不再走 session-memory 静默丢 middle
- microcompact / tool prune 未被改动
- 无 ledger schema 变更
