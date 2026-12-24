# Quickstart: Hermes 长期记忆机制移植

## 1. 前置

- 分支：`023-hermes-ltm-transplant`
- 阅读：
  - [spec.md](./spec.md)
  - [plan.md](./plan.md)
  - [research.md](./research.md)
  - [data-model.md](./data-model.md)
  - 根 `CLAUDE.md` Persistence Architecture
  - `Reactor-agent-domain/CLAUDE.md` memory 子域说明

## 2. 推荐实现顺序

1. Schema 演进 + curated 仓储（用户级 owner）
2. `MemoryProvider` + `LtmManager` + Builtin provider
3. 会话开始冻结注入 curated（BaseAgent / system prompt）
4. `memory` tool + 写后镜像
5. Prefetch 围栏 + 超时降级
6. Holographic / OpenViking 实现与配置切换
7. 增强 `SessionContextCompactionService` 钩子
8. Session boundary end→switch
9. Background review（可选开关）
10. 测试与文档回填

## 3. 配置示例

```yaml
memory:
  ltm:
    enabled: true
    curated:
      char-limit: 2200
      user-char-limit: 1375
    provider: none   # none | holographic | openviking
    prefetch-timeout-ms: 8000
    flush-min-turns: 6          # 0=关闭压缩前 Memory Flush
    session-search:
      enabled: true             # ledger 按需检索（对齐 session_search 效果）
    write-approval:
      enabled: false
    background-review:
      enabled: true
      nudge-interval: 10
    # 注意：curated/user 禁止 embedding；向量仅深度 Provider 内部可选
```

## 4. 验证命令

### 编译

```powershell
chcp 65001
mvn --% -pl Reactor-agent-domain,Reactor-agent-infrastructure,Reactor-agent-app -am compile -DskipTests
```

### LTM 聚焦测试（实现后）

```powershell
mvn --% test -pl Reactor-agent-app -am -DskipTests=false "-Dtest=CuratedMemory*Test,LtmManager*Test,SessionBoundaryLtm*Test,SessionContextCompactionLtm*Test" "-Dsurefire.failIfNoSpecifiedTests=false"
```

### 回归

```powershell
mvn --% test -pl Reactor-agent-app -am -DskipTests=false "-Dtest=*WorkingMemory*,*Compaction*,*BoundaryTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

## 5. 手工最小闭环

1. `provider=none`：对话中「请记住我喜欢简洁中文」→ 新 session 验证风格沿用  
2. `provider=holographic`：写入深度事实 → 相关问题 prefetch 命中；关掉 holographic 主链路仍可用  
3. `provider=openviking`：同上  
4. 触发 working memory 压缩：明确长期记忆仍在  
5. 双用户 visitor/user：交叉不可见  

## 6. 禁止事项

- 不要接回 `ai_agent_session_memory`
- 不要把 LTM 当 history replay 源
- 不要同时激活两个外部 Provider
- 不要让 prefetch 失败导致整轮 500
)
