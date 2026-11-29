---
title: 文档深度化与证据化计划
type: plan
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: docs + scripts/check-docs.ps1 + scripts/check-docs-extended.ps1
supersedes:
superseded_by:
---

# 文档深度化与证据化计划

## 背景与目标

当前 Cute-agent 的文档系统已经覆盖产品、架构、运行时、指南、参考、决策、RFC 和 zread 初稿归档，但它更像“项目级文档骨架”和“主链路说明”，还没有达到“Agent 或新人只看文档就能接手具体模块修改”的程度。

本计划的目标是把现有文档从导航级升级到代码级，让文档具备：

- 明确的证据基线；
- 可定位的代码入口；
- 状态机和字段来源；
- 保护测试；
- 失败模式与排障入口；
- 可持续检查的证据完整度规则。

## 成功标准

完成后应满足：

1. 核心 active 文档都有“证据基线”小节。
2. 架构和运行时文档能定位主要类、方法、表、事件字段与保护测试。
3. 有一页全局数据流总图，串起输入、请求、运行、工具、账本、SSE、时间线、前端和产物。
4. 6 篇运行时专题各自包含主流程、状态机、关键分支、失败模式、测试与排障入口。
5. 参考文档能说明字段来源、默认值来源、影响范围和测试保护。
6. zread 高价值专题被吸收到正式文档，且只作为线索，不原样搬运。
7. 检查脚本能报告证据完整度问题。
8. 用 3 个反测问题验证文档可用性。
9. \docs/\ 已纳入 Git 版本控制。

## 非目标

- 不重写所有历史计划。
- 不修改业务代码。
- 不把 zread 初稿当真相源。
- 不合并 \specs/\ 和 \openspec/\。
- 不做 Git commit 或 push；只完成文件纳入版本控制与工作区变更。

## 文档影响

- 新增/更新：\docs/DOCUMENTATION.md\、\docs/_templates/\、\docs/architecture/\、\docs/reference/\、\docs/guides/\、检查脚本。
- 是否需要更新能力地图：是，吸收 zread 能力细节时要同步。
- 是否需要更新架构文档：是，重点深化架构与运行时文档。
- 是否需要更新参考文档：是，重点补字段来源、默认值来源和测试保护。
- 是否需要写决策记录：视深化过程中发现的新取舍补充。
- 是否需要更新 known-drift：是，记录未吸收的 zread 专题与冻结图表。
- 是否需要重跑 zread：否，本轮只使用已归档到 \docs/zread/\ 的初稿。
- 验证人 / 日期：wwz / 2026-11-29。

## 步骤 1：建立证据卡规范

目标：让文档里的每个核心结论都能追溯。

操作：

1. 在 \docs/DOCUMENTATION.md\ 增加“证据卡”规则。
2. 新增 \docs/_templates/evidence-card.md\。
3. 规定 active 的核心文档必须包含：

\\\md
## 证据基线
- 代码基线：
- 核对日期：
- 主要代码入口：
- 关键数据表 / 事件字段：
- 保护测试：
- 已知漂移：
\\\

4. 规定架构、运行时、参考、RFC 文档不得只写概念，必须至少给出一个代码路径或测试路径。

验证：

- 模板文件存在。
- 文档规范中能搜到“证据基线”。
- 检查脚本能识别证据卡小节。

## 步骤 2：补全局数据流总图

目标：让新人或 Agent 一页看懂数据如何穿过整个系统。

操作：

1. 在 \docs/architecture/README.md\ 或新增 \docs/architecture/data-flow-overview.md\ 中补总图。
2. 总图必须覆盖：

\\\	ext
用户输入
→ POST 入站
→ Run 创建
→ AgentContext 装配
→ 工作记忆装载
→ LLM 调用
→ 工具执行
→ Python 工具服务
→ Ledger 写入
→ SSE 帧
→ Timeline 投影
→ 前端渲染
→ Artifact 交付
\\\

3. 对每一段标注：
   - 负责模块；
   - 关键代码入口；
   - 关键数据；
   - 失败模式；
   - 相关文档。

验证：

- 总图覆盖从输入到产物的完整链路。
- 每一段都能点到一个正式文档或代码路径。
- 总图入口加入 \docs/README.md\。

## 步骤 3：深化 6 篇运行时专题

目标：把运行时文档从框架级升级为代码级。

涉及文件：

- \docs/architecture/runtime/re-act-loop.md\
- \docs/architecture/runtime/sse-stream.md\
- \docs/architecture/runtime/hitl-resume.md\
- \docs/architecture/runtime/subagent-spawn.md\
- \docs/architecture/runtime/ledger-write.md\
- \docs/architecture/runtime/working-memory-hydrate.md\

每篇至少补齐：

\\\md
## 证据基线
## 结论
## 代码证据表
## 主流程图
## 状态机
## 数据表 / 事件字段
## 关键分支
## 失败模式
## 保护测试
## 排障入口
## 已知漂移
\\\

重点要求：

- \e-act-loop.md\：补 \BaseAgent\、\ReactImplAgent\、\ToolExecutionPipeline\、截断恢复、HITL 让出。
- \sse-stream.md\：补两类 SSE、赋序、回放缓冲、Hub attach、前端游标。
- \hitl-resume.md\：补让出异常、决策落库、\esumeRequestId\、续跑分支、前端恢复状态。
- \subagent-spawn.md\：补派发、独立 run、Session Inbox、自动续跑、UI 结算与账本结算区别。
- \ledger-write.md\：补写入端口、幂等、终态守卫、Timeline 投影。
- \working-memory-hydrate.md\：补 hydrate 优先级、压缩触发、scope 隔离、resume 分支。

验证：

- 每篇至少有一个代码入口表。
- 每篇至少有一个保护测试路径。
- 每篇至少有一个失败模式表。
- 每篇都有证据基线。

## 步骤 4：增强参考文档

目标：让参考文档能指导改字段、改协议、改配置。

涉及文件：

- \docs/reference/data-dictionary.md\
- \docs/reference/protocol-contracts.md\
- \docs/reference/config-reference.md\
- \docs/reference/testing-contract.md\
- \docs/reference/tools-and-subagents.md\

每篇至少补齐：

\\\md
## 字段 / 契约来源
## 默认值来源
## 影响范围
## 保护测试
## 修改检查清单
\\\

重点要求：

- 数据字典：字段对应表、DTO、SSE frame、前端消费点。
- 协议契约：协议选择点、默认值、fail-closed 规则、测试。
- 配置参考：配置来源、模板、缺凭证处理、不要提交的内容。
- 测试契约：不变量到测试的映射要具体到测试文件。
- 工具与子智能体：工具入口、执行边界、失败模式。

验证：

- 每个关键字段都有来源。
- 每个协议有默认行为和测试。
- 每个关键配置有来源文件和风险提示。

## 步骤 5：吸收 zread 高价值专题

目标：把归档初稿中的有用细节转成正式文档，但不原文复制。

优先专题：

- 长期记忆
- 多智能体
- Skill Runtime
- 浏览器遥控
- FastAPI 工具服务
- DeepSearch
- 多模态 RAG
- NL2SQL
- E2B 沙箱
- 文档生成
- 前端工作台
- 文件预览与回放
- 评测框架
- 配置安全

操作：

1. 从 \docs/zread/2026-11-29-111909/\ 提取结构。
2. 回到当前代码核验类路径、配置、测试和表。
3. 将结论吸收到现有正式文档，不直接新建大量专题，除非目标目录允许。
4. 更新 \docs/zread-ingestion-map.md\ 的处理动作和证据状态。
5. 更新 \docs/architecture/known-drift.md\，登记仍未吸收的专题。

验证：

- 每个被吸收专题都有正式文档落点。
- 每个吸收结论都有代码证据。
- zread 原文仍保留为归档，不作为真相源。

## 步骤 6：扩展检查脚本

目标：让证据完整度可机械检查。

在 \scripts/check-docs-extended.ps1\ 中新增检查项：

1. 核心 active 文档是否包含 \## 证据基线\。
2. 核心 active 文档是否包含至少一个代码路径。
3. 运行时文档是否包含至少一个测试路径。
4. 文档中引用的代码路径是否存在。
5. active 文档中是否残留 \待补\、\未核\、\TODO\ 作为最终状态。
6. \erified_commit\ 与当前 HEAD 差距过大时给 warning。
7. 证据卡小节中的代码路径是否存在。

输出新增统计：

\\\	ext
missing evidence sections: N
missing code anchors: N
missing test anchors: N
broken code anchors: N
stale verified commits: N
\\\

验证：

- 脚本运行无失败项。
- 能报告上述统计。
- 不干扰历史计划 warning。

## 步骤 7：反测验收

用三个问题验证文档是否真正可用：

### 问题 1：HITL

> 新人或 Agent 想知道 HITL 续跑链路，只看 docs 能不能找到入口、状态、表、前端恢复逻辑和测试？

验收文档：

- \docs/architecture/runtime/hitl-resume.md\
- \docs/guides/runbooks/hitl-resume-failed.md\
- \docs/reference/data-dictionary.md\
- \docs/reference/testing-contract.md\

### 问题 2：SSE 字段

> Agent 要修改一个 SSE 字段，只看 docs 能不能知道影响哪些类、哪些协议、哪些前端消费点？

验收文档：

- \docs/architecture/runtime/sse-stream.md\
- \docs/reference/protocol-contracts.md\
- \docs/reference/data-dictionary.md\
- \docs/architecture/timeline-render-contract.md\

### 问题 3：回放缺事件

> Agent 要排查回放缺事件，只看 docs 能不能知道查哪张表、哪个服务、哪个前端 hook、哪些不变量？

验收文档：

- \docs/guides/runbooks/replay-missing-events.md\
- \docs/architecture/runtime/ledger-write.md\
- \docs/architecture/timeline-render-contract.md\
- \docs/rfcs/0001-execution-ledger-as-source-of-truth.md\

验收方式：

- 每个问题都能在文档中列出至少 5 个可验证信息点。
- 每个问题都能列出至少 1 个测试或排障命令入口。
- 每个问题都能列出至少 1 个已知风险或漂移。

## Git 版本控制策略

用户要求把 \docs/\ 加入 Git 版本控制。

采用策略：**不修改 \.gitignore\，使用 \git add -f\ 强制纳入 docs 文件。**

理由：

- 保持现有 \.gitignore\ 中本地文档约定不变。
- 只对明确加入的文档建立版本控制。
- 不把历史无关文档批量拖入 Git，除非用户明确要求。

操作：

1. 保留 \.gitignore\ 中的 \/docs/\。
2. 对本计划涉及和已建立的正式文档使用 \git add -f\。
3. zread 归档初稿是否全部纳入 Git，单独列出清单后再决定。
4. 不执行 commit 或 push。

验证：

- \git ls-files docs\ 能看到已加入文件。
- \.gitignore\ 未被修改。
- 没有 commit 或 push。

## 风险与回退

| 风险 | 表现 | 处理 |
|---|---|---|
| 文档越写越长但不可查 | 只有描述没有证据 | 强制证据卡和路径检查 |
| zread 内容污染正式文档 | 旧结论混入 active 文档 | 只吸收结构，结论必须重新核验 |
| 检查脚本误报 | 历史路径或可选字段被判失败 | 只检查核心目录，历史计划保持 warning |
| Git 加入范围不清 | 把大量历史材料拖入版本控制 | 分批 \git add -f\，保留清单 |
| 文档与代码继续漂移 | verified_commit 过期 | 脚本报告 stale verified commit |

回退方式：

- 新增文档有问题：改为 `status: draft`。
- Git 加入误操作：用 `git restore --staged <path>`，不删除文件。
- 证据检查误报：调整脚本规则，不删除文档。

## 结论与遗留项

当前状态：计划已建立，等待执行。

完成后应记录：

- 实际新增的证据卡数量。
- 实际深化的运行时文档数量。
- 实际吸收的 zread 专题数量。
- 检查脚本新增统计。
- Git 跟踪文件清单。
- 三个反测问题的答案。
