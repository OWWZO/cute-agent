---
title: 初始语稿处理表
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: docs/zread + docs
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 初始语稿处理表

> 快照已从 `.zread/wiki/versions/2026-11-29-111909` 移植到 `docs/zread/2026-11-29-111909/`。
> 处理动作只允许：导入、合并、重写、归档、丢弃。
> 本表只声明“页面如何进入正式文档体系”；后续维护只依赖 `docs/`，不再读取 `.zread/`。

| 序号 | zread 文件 | zread 页面 | 处理动作 | 目标文档 | 证据状态 | 说明 |
|---|---|---|---|---|---|---|
| 1 | `1-gai-lan.md` | 概览 | 合并 | `docs/README.md`、`docs/product/capability-map.md` | 已核入口 | 只保留导航与能力线索 |
| 2 | `2-kuai-su-kai-shi.md` | 快速开始 | 重写 | `docs/guides/tutorials/quick-start.md` | 已核 README 命令锚点 | 精简为一条完整上手路径 |
| 3 | `3-he-xin-neng-li-yu-ying-yong-an-li.md` | 核心能力与应用案例 | 合并 | `docs/product/capability-map.md` | 已核能力表 | 案例细节暂不单独成文 |
| 4 | `4-ben-di-kai-fa-huan-jing-jian-qi-dong.md` | 本地开发环境一键启动 | 合并 | `docs/guides/how-to/local-setup.md` | 已核 README 命令锚点 | 不复制长命令 |
| 5 | `5-docker-compose-rong-qi-hua-bu-shu.md` | Docker Compose 容器化部署 | 归档 | `docs/dev-ops/` | 未核 | 保留在 `docs/zread/` 初稿中 |
| 6 | `6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md` | 异构多服务架构总览 | 重写 | `docs/architecture/module-map.md` | 已核 pom 与现有架构文档 | 按模块边界重排 |
| 7 | `7-java-hou-duan-ddd-fen-ceng.md` | Java 后端 DDD 分层 | 合并 | `docs/architecture/module-map.md` | 已核 pom 与边界测试 | DDD 细节不单独成文 |
| 8 | `8-qing-qiu-liu-yu-sse-shi-jian-liu.md` | 请求流与 SSE 事件流 | 重写 | `docs/architecture/request-flow.md`、`docs/architecture/runtime/sse-stream.md`、`docs/guides/runbooks/sse-no-events.md` | 已核关键类路径 | 按请求 / 观察 / 终态三段重排 |
| 9 | `9-llm-diao-yong-yu-xie-yi-lu-you.md` | LLM 调用与协议路由 | 合并 | `docs/reference/protocol-contracts.md`、`docs/rfcs/0003-dual-llm-protocol-fail-closed.md` | 已核迁移与测试 | 只保留跨模块契约 |
| 10 | `10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md` | ReAct 循环与工具执行管线 | 重写 | `docs/architecture/runtime/re-act-loop.md` | 已核关键类路径 | 已补运行时专题 |
| 11 | `11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md` | 执行账本与历史回放 | 合并 | `docs/architecture/data-model.md`、`docs/architecture/runtime/ledger-write.md`、`docs/reference/data-dictionary.md`、`docs/rfcs/0001-execution-ledger-as-source-of-truth.md` | 已核 schema 与现有架构文档 | 事实源结论已吸收 |
| 12 | `12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md` | 工作记忆与上下文压缩 | 合并 | `docs/architecture/data-model.md`、`docs/architecture/runtime/working-memory-hydrate.md`、`docs/decisions.md` | 已核运行时文档 | 明确“投影不是事实源” |
| 13 | `13-chang-qi-ji-yi-ti-xi.md` | 长期记忆体系 | 合并 | `docs/product/capability-map.md`、`docs/reference/tools-and-subagents.md` | 部分核 | 能力地图已补专题落点，仍只作线索 |
| 14 | `14-duo-zhi-neng-ti-xie-zuo-yu-hou-tai-ren-wu.md` | 多智能体协作与后台任务 | 合并 | `docs/architecture/runtime/subagent-spawn.md`、`docs/reference/tools-and-subagents.md`、`docs/rfcs/0002-child-session-replay-boundary.md` | 已核关键类路径 | 后台结算边界已吸收 |
| 15 | `15-human-in-the-loop-ren-ji-xie-zuo.md` | Human-in-the-loop 人机协作 | 重写 | `docs/architecture/runtime/hitl-resume.md`、`docs/guides/runbooks/hitl-resume-failed.md` | 已核 controller 路径 | 已补续跑链路与排障 |
| 16 | `16-gong-ju-fa-xian-yu-mcp-ji-cheng.md` | 工具发现与 MCP 集成 | 合并 | `docs/reference/tools-and-subagents.md`、`docs/reference/protocol-contracts.md`、`docs/guides/runbooks/mcp-timeout.md` | 已核 MCP 测试 | 已补超时排障 |
| 17 | `17-skill-runtime-yu-cheng-xu-xing-ji-yi.md` | Skill Runtime 与程序性记忆 | 合并 | `docs/reference/tools-and-subagents.md`、`docs/product/capability-map.md` | 部分核 | 工具生态索引 + 专题落点表 |
| 18 | `18-liu-lan-qi-yao-kong-yu-opencli.md` | 浏览器遥控与 OpenCLI | 归档 | `docs/reference/tools-and-subagents.md`、`docs/product/capability-map.md` 线索 | 未逐条核 | 本轮不单独展开 |
| 19 | `19-fastapi-gong-ju-fu-wu-jie-gou.md` | FastAPI 工具服务结构 | 合并 | `docs/reference/tools-and-subagents.md`、`docs/reference/config-reference.md`、`docs/product/capability-map.md` | 部分核 | 工具运行时索引 + 配置来源 |
| 20 | `20-deepsearch-shen-du-jian-suo.md` | DeepSearch 深度检索 | 合并 | `docs/product/capability-map.md`、`docs/reference/tools-and-subagents.md` | 部分核 | 能力落点表，不展开实现细节 |
| 21 | `21-duo-mo-tai-rag-yu-zhi-shi-ku.md` | 多模态 RAG 与知识库 | 合并 | `docs/product/capability-map.md`、`docs/reference/tools-and-subagents.md` | 部分核 | 能力落点表，不展开实现细节 |
| 22 | `22-nl2sql-yu-table-rag.md` | NL2SQL 与 Table RAG | 合并 | `docs/product/capability-map.md`、`docs/reference/tools-and-subagents.md` | 部分核 | 能力落点表，不展开实现细节 |
| 23 | `23-dai-ma-sha-xiang-yu-e2b-ji-cheng.md` | 代码沙箱与 E2B 集成 | 合并 | `docs/product/capability-map.md`、`docs/reference/tools-and-subagents.md` | 部分核 | 能力落点表，不展开实现细节 |
| 24 | `24-wen-dang-sheng-cheng-yu-chan-wu-jiao-fu.md` | 文档生成与产物交付 | 合并 | `docs/product/capability-map.md`、`docs/reference/tools-and-subagents.md` | 部分核 | 能力落点表，不展开实现细节 |
| 25 | `25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md` | React 工作台与流式渲染 | 合并 | `docs/architecture/request-flow.md`、`docs/reference/data-dictionary.md` | 已核前端关键路径 | 前端消费边界已吸收 |
| 26 | `26-genui-hua-bu-yu-3d-zhan-shi.md` | GenUI 画布与 3D 展示 | 归档 | 暂无 | 未核 | 本轮不新建专题 |
| 27 | `27-wen-jian-yu-lan-yu-li-shi-hui-fang-qian-duan.md` | 文件预览与历史回放前端 | 合并 | `docs/architecture/timeline-render-contract.md`、`docs/guides/runbooks/replay-missing-events.md`、`docs/rfcs/0002-child-session-replay-boundary.md` | 部分核 | 已补回放缺事件排障 |
| 28 | `29-agent-ping-ce-kuang-jia.md` | Agent 评测框架 | 合并 | `docs/reference/testing-contract.md`、`docs/product/capability-map.md` | 部分核 | 评测能力索引，不作为测试契约真相源 |
| 29 | `30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md` | 配置体系与认证安全 | 合并 | `docs/reference/config-reference.md`、`docs/reference/protocol-contracts.md`、`docs/product/capability-map.md` | 部分核 | 已补配置参考与专题落点 |

## 复审规则

- `已核入口` 或 `已核关键类路径`：可以作为正式文档的冷启动素材。
- `部分核`：只能作为索引或能力线索，不能写成当前事实。
- `未核`：保持归档；需要专题时重新核代码后新建正式文档。
- 处理动作变更时，必须同步更新目标文档的 `source_zread` 和 `verified_commit`。
