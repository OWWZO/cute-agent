---
title: Cute-agent 全栈性能排查与分批重构计划
type: plan
status: active
owner: wwz
created: 2026-12-30
last_reviewed: 2026-12-30
verified_commit: 2a0ff04f
scope: ui + trigger + case + domain + infrastructure + app + MySQL + cute-tool + Cute-BrowserStack + Hotspot
---

# Cute-agent 全栈性能排查与分批重构计划

交付目标是让用户更快看到首个有效回答、让长任务持续流畅，并在相同机器和模型配额下完成更多正确任务。建议先做 **A07、B14、C01、G01、E12、I01**。它们分别直接减少排序、全量计数、全表遍历、文件扫描和无关向量传输，验证范围小，能为后续架构决策提供基准。实时流积压与慢消费者实验 B03、B04、B09 应同时启动。

本次以主仓库 `2a0ff04f1344ce046e28bd98cc449df45891db7a` 及浏览器子模块 `957391d972576247c3572a8337b191560b61ce4e` 为定位基线，读取了当日工作区。审查期间前端入口、侧栏和热点页面有并行提交，已复核本计划引用的改动文件。入口已完成图标依赖拆分与首页并行预载，H05 聚焦剩余样式与预热成本。清单覆盖主要运行链及高成本分支，采用静态调用链分析和两个本机函数实验。生产数据库执行计划、真实用户流量、集群资源、浏览器整页性能和模型供应商计费仍需现场采集。

**共 141 项**。其中 2 项有本机实测，99 项能从源码确认开销动作，40 项取决于负载、配置或执行计划。相邻条目经常描述同一请求的不同阶段，收益不能相加。P0 共 26 项，优先复现和排期；P1 共 89 项，按使用频率和基线推进；P2 共 26 项，达到相应规模再投入。优先级是工程判断。下列性能目标均为建议值，只有“本机实验”表格列出本次实测值。

## 接手顺序与分工

| 工作包 | 涉及项 | 首个可独立交付的改动 | 依赖与合并顺序 |
|---|---|---|---|
| 测量负责人 | 全部 | 固定模型回放、长会话和慢客户端负载，采一次端到端基线 | 每批都复用同一组样本和设备 |
| 后端会话 | A01–A13、B14–B15 | A07 和 B14 消除重复排序，然后做 A02 列裁剪 | 与流负责人错开修改 SessionProjectionService，先约定快照所有权 |
| 实时传输 | B01–B13 | 先量各队列、锁和排空，再做 B01、B07 | B02、B03、B05、B09 共同设计顺序协议，由同一负责人合并 |
| 模型与执行 | C01–C18 | 先复用估算和上下文前缀，再削减空领取 | C05 与 C06 同一事务设计，C09 与 D10 联调，C12 先于调整并发 |
| 数据库与复盘 | D01–D13 | 抓 SQL 指纹和执行计划，先做 D12 批查与 D11 存在性判断 | D04 先验召回，再选索引。所有表变更同步 PO、DAO、Mapper、初始化与迁移脚本 |
| 工具和工作区 | E01–E23 | E12、E13 同组，E17 可单独做，随后 E10 | E10 先定 Home 批处理结果和幂等契约，再改 Java。浏览器子模块独立核对版本 |
| 研究与检索 | F01–F12 | F06 消除重复编码，F01 验证退出和背压 | F02、F03 涉及 Python、Java 和 UI 事件，统一切换 |
| 聊天前端 | G01–G20 | G01、G02 共享轮索引，接着做 G08 | 先对齐增量和快照结果，再衔接 G12–G14 的独立回放 |
| 富内容前端 | H01–H11 | H06 在生产构建验证 Worker，H01 增量解析 | H05 复用现有入口依赖回归测试，保持已有品牌球、逐字标题与审批交互 |
| 热点 | I01–I16 | I01、I02、I03 收紧读取范围 | I04 在批查生效后复测，I14–I16 可独立安排 |

每个工作包先记录一次可复现慢场景，再选改动。按“影响用户数 × 每用户发生频率 × 可节省时间”估计日收益，同时报告资源和风险。压力达不到触发条件、现有保护已覆盖或改动无净收益时，在对应 ID 记录证据并关闭。避免多个 Agent 同时修改同一个投影类或同一个 store。

## 怎样判断系统真的变快了

用户等待的关键路径按一次真实请求串起来。并发任务看最长依赖链，分别记录排队时间和真正执行时间。首次状态提示、首个模型片段、第一段可见正文、终答可见、账本结算完成使用不同时间点。

1. 前端记录点击发送、提交确认、首个可显示增量、React 提交、下一次绘制和终态。网络面板记录请求数、传输量与解压量。使用生产构建、React Profiler 和浏览器 Performance，对同设备分别跑正常速度与 4 倍 CPU 降速。
2. Java 记录鉴权、排队、工作记忆加载、模型首片、工具调用、账本提交、投影归约、排空、重同步和结算。优先复用 [AgentExecutorMetrics:17](../../../Cute-agent-app/src/main/java/org/wwz/ai/config/executor/AgentExecutorMetrics.java#L17) 和 [ConversationProjectionMetrics:26](../../../Cute-agent-app/src/main/java/org/wwz/ai/config/cute/ConversationProjectionMetrics.java#L26)，结合 JFR 的分配、锁、虚拟线程固定及 GC 事件。跨进程用 trace 上下文关联，本地阶段用单调时钟。
3. MySQL 按语句指纹收集次数、扫描行、返回行、临时表、锁等待和连接占用。仅在脱敏副本对代表性只读语句运行 EXPLAIN ANALYZE。真实表结构优先于 schema.sql。Python 记录事件循环延迟、队列字节、RSS、网络重试、SQLite 锁时间及磁盘读写量。
4. 每个成功任务统计模型调用、输入和输出 token、缓存命中 token、无效重试、工具 RPC、CPU 秒和费用。通过相同任务集逐项比对答案、工具结果、附件与任务成功率。模型慢时保留真实体验数据，另用固定流速和相同工具响应复测系统本身。
5. 标识符仅放采样追踪。指标标签选阶段、工具类型、状态、数据量区间，禁止把用户、会话、请求 ID 或提示词做高基数指标。采集前后对比测量本身的开销。

### 建议负载与验收门槛

| 场景 | 输入和入口 | 首轮验收建议 |
|---|---|---|
| 短问答与会话切换 | 新会话、旧会话、已结束会话、刷新运行中会话。分别冷缓存和热缓存，固定模型首片延迟 | 提交到首段可见正文 P95 至少下降 20%，另报服务端开销和实际模型等待 |
| 历史摘要及展开 | 10、50、100 个 run，每个 0、10、100 次工具，含大输出和附件。访问 [AgentConversationProjectionController:84](../../../Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java#L84)、按轮展开和向上翻页 | 重型样本首屏 P95 与 SQL 返回字节各下降 30%，普通样本回退不超过 5% |
| 长流和重连 | [AgentConversationProjectionController:322](../../../Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java#L322) 连续推 10 分钟，20、100、500 帧每秒，混合工具、审批、断流、跨页和慢读 | 正常窗口收到帧至提交 P95 低于 50 ms，主线程超过 50 ms 的任务数减半。观察完整水位与终答 |
| 多 Agent 并行 | 根会话从 1、8、32 逐级升压，每根 1、4、16 个子任务，注入限流、慢工具和取消 | 固定资源下成功任务每分钟提高 20%，稳定负载拒绝率不升。停止至可见终态 P95 目标 1 秒内 |
| 文件和检索 | 十万项工作区、单个长文件、小文件批写、混合 MRAG 与多章深搜。冷热分开 | 对应热点 P95 或 CPU、内存之一至少改善 20%，其他主要指标回退不超过 5%，引用与排序一致 |
| 长稳与混合业务 | 持续 60 分钟，周期性切换会话、打开预览、退出并触发热点刷新；另测关闭热点的对照组 | 等待清理窗口后比较存活堆、RSS、线程、连接、句柄和排队年龄。多轮低谷无持续上升 |

先预热 3 分钟，稳定段每档至少 10 分钟，重复 3 轮，交错跑改前改后。记录硬件、浏览器、JDK、数据库规模、部署配置、并发、命中率、请求量和失败数。每档至少 1000 个样本再报告 P99，小样本列原始值或范围。长任务另报完成数与耗时分布。以同一负载下三轮中位结果比较，若波动覆盖收益，延长采样。以上为实施阶段的测量设计。

## 本机实验

| 实验 | 规模 | 实测中位数 | 实测 P95 | 解释 |
|---|---:|---:|---:|---|
| G01 只更新最后一行 | 50 轮 / 500 行 | 0.0572、0.0330 ms | 0.1504、0.0599 ms | 每轮 10 行，缓存已热 |
| G01 同一函数 | 500 轮 / 5000 行 | 0.5247、0.4382 ms | 0.9294、0.7726 ms | 只增加历史 |
| G01 同一函数 | 5000 轮 / 50000 行 | 4.4899、5.1608 ms | 7.0558、8.1731 ms | 若以 60 Hz 绘制，一帧约 16.7 ms，分组已经占用其中一部分 |
| E12 只取前 10 行 | 1 MiB / 8192 行 | 35.92 ms | 样本少 | 返回 1280 字节并统计全部行 |
| E12 同一函数 | 8 MiB / 65536 行 | 218.21 ms | 样本少 | 同样返回 1280 字节 |

两项都是 Windows 本机的合成输入。G01 调用仓库真实 TypeScript 分组函数，计时不含 store、React、DOM 和网络。E12 调用 Python 真实按行读取函数，计时不含 HTTP、鉴权、版本建档和哈希。没有由这两个数字外推线上加速比。

<details>
<summary>实验一复现命令 · 仓库根目录 PowerShell，Node 24.16.0</summary>

每组预热 60 次、测 300 次，按行数先升后降，验证未变轮复用和最新正文。使用 Node 加载钩子解析项目 TypeScript 的无后缀相对导入。

```powershell
@'
import {registerHooks} from 'node:module';
registerHooks({resolve(spec,ctx,next){return next(spec.startsWith('.')&&!spec.endsWith('.ts')?spec+'.ts':spec,ctx)}});
const {buildTurnRenderUnits: build}=await import('./ui/src/conversation/render/buildTurnRenderUnits.ts');
for(const count of [50,500,5000,5000,500,50]){
 const revisions={}, rows=[], cache=new Map();
 for(let t=0;t<count;t++){
   const turnId='turn-'+t; revisions[turnId]=1;
   for(let i=0;i<10;i++) rows.push({turnId,runId:turnId,rowId:turnId+'-'+i,kind:['turnHeader','userInput'][i]||'assistantText',status:t===count-1?'RUNNING':'COMPLETED',payload:i?{text:'ok'}:{hasToolFailure:false}});
 }
 const opts={cache,revisions,namespace:'session',rowsSorted:true};
 const first=build(rows,opts),elapsed=[];
 for(let k=0;k<360;k++){
   const r=rows.at(-1);rows[rows.length-1]={...r,payload:{text:'v'+k}};revisions[r.turnId]++;
   const start=performance.now();const result=build(rows,opts); const dt=performance.now()-start;
   if(result[0]!==first[0]||result.at(-1).rows.at(-1).payload.text!=='v'+k) throw Error('invalid');
   if(k>=60)elapsed.push(dt);
 }
 elapsed.sort((a,b)=>a-b);console.log(count,elapsed[149].toFixed(4),elapsed[284].toFixed(4));
}
'@ | node --input-type=module
```

</details>

<details>
<summary>实验二复现命令 · 仓库根目录 PowerShell，Python 3.11.14</summary>

本机 cute-tool 虚拟环境中，用临时文本每行 128 字节，6 次调用丢弃第一次，取剩余 5 次中位数。新实现若引入索引，补测真实 Home API，区分首次与重复读取。

```powershell
@'
import sys, time, tempfile, statistics, pathlib
sys.path.insert(0,'cute-tool')
from cute_tool.home.service import HomeService
svc=HomeService(None,None)
with tempfile.TemporaryDirectory() as temp:
    path=pathlib.Path(temp)/'sample.txt'
    for size in [1024*1024,8*1024*1024]:
        path.write_bytes((b'a'*127+b'\n')*(size//128))
        times=[]
        for n in range(6):
            start=time.perf_counter()
            r=svc._read_lines(path,offset_line=1,limit_lines=10,limit_bytes=1048576)
            times.append(round(1000*(time.perf_counter()-start),2))
            assert r['bytesRead']==1280 and r['totalLines']==size//128
        print(sys.version.split()[0],size,times,statistics.median(times[1:]))
'@ | cute-tool/.venv/Scripts/python.exe -B -
```

</details>

## 问题清单使用方法

每一行是一个可分派的工作项。点击文件名可查看对应基线附近的实现。标记“实测”表示有上述实验，“源码”表示已核对执行动作，“条件”表示需要特定负载、部署或数据分布才可能形成瓶颈。实测和源码项都要在目标环境复核收益。验收列给出该项的专用检查，通用回归要求见文末。

## A　会话首屏、历史与冷回放

打开旧会话时，先测 SQL 读了多少字节，再看返回包。当前有分页、按轮补载和批量取事实，摘要仍有机会把计算前移到查询层。入口从 [SessionProjectionService:196](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L196) 到 [ExecutionLedgerQueryServiceImpl:279](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java#L279)。

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **A01**<br>P0 · 源码 | 摘要在构建完整行之后才过滤。工具越多，用户没展开也承担转换成本。<br>[SessionProjectionService:374](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L374) [SessionProjectionService:1071](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1071) | 按已结束轮先取轮头、用户输入、终答及摘要所需元数据。复用现有行构造器，活动轮与显式展开才读取细节。 | 同一会话 summary 与完整投影再裁剪逐字段对齐。折叠轮非摘要工具正文读取量为零。 |
| **A02**<br>P0 · 源码 | 批量回放读到 LLM 的 provider_state_json、推理正文及工具的完整输入、结果。<br>[ExecutionLedgerReadRepository:79](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerReadRepository.java#L79) [llm_invocation_ledger_mapper.xml:75](../../../Cute-agent-app/src/main/resources/mybatis/mapper/llm_invocation_ledger_mapper.xml#L75) [tool_invocation_ledger_mapper.xml:38](../../../Cute-agent-app/src/main/resources/mybatis/mapper/tool_invocation_ledger_mapper.xml#L38) | 先追踪每个 projector 实际消费字段，建立用途明确的列清单，去掉仅续推理需要的列。详情查询独立保留审计语义。 | 固定 100 个 run 对比 JDBC 字节、对象分配与回放内容，工作记忆仍可恢复 provider 状态。 |
| **A03**<br>P1 · 源码 | 构建行时合并所有产物，再补结构化输出并分组。大文件清单或混合工具增加临时对象。<br>[ExecutionLedgerQueryServiceImpl:300](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java#L300) | 先按工具类型、可见行及产物 ID 筛选，按需批读详情，直接填目标分组。 | 含 1000 个附件时只读取所需元数据，产物链接、折叠归属一致。 |
| **A04**<br>P1 · 源码 | 冷缓存查询前已查 recent、扩展边界并探测更早页；命中后仍刷新队列和名册。<br>[SessionProjectionService:1013](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1013) [SessionProjectionService:1029](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1029) | 用轻量会话版本先判不可变历史段，队列、名册单独按版本刷新。撤回、补录、终态变化与跨实例写入都失效。 | 连续打开同一终态页，第二次无历史范围查询。注入新消息立即可见。 |
| **A05**<br>P1 · 条件 | 缓存查找与放入各自加锁，构建在两者之间。并发冷开可能重复查库。<br>[SessionProjectionService:1027](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1027) [SessionProjectionService:2111](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2111) | 同权限域、版本与页键合并在途构建，共享不可变结果，失败移除，旧版本禁止回填。 | 20 个并发相同请求只构建一次，失败后可重试，互相取消不干扰。 |
| **A06**<br>P1 · 源码 | 冷缓存限 32 项，空闲活会话另限 32 项，单项行数和大字段体积悬殊。<br>[SessionProjectionService:78](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L78) [SessionProjectionService:132](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L132) [ConversationDeltaLog:30](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationDeltaLog.java#L30) | 分别核算行、日志和驻留对象的实际重量，用 Caffeine 加权淘汰冷段，空闲会话按堆水位回收，保护正在观察的连接。 | 冷热交替 200 个大小会话，回收后堆趋稳，记录续传命中率与重建成本。 |
| **A07**<br>P0 · 源码 | 一次 snapshot 在同一锁里排序两次，每次还复制列表。<br>[SessionProjection:354](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java#L354) [SessionProjection:1744](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java#L1744) | 方法内只计算一次有序视图供 state 和 rows 共用，避免把可变行引用当作跨时刻快照。 | 计数器每次快照一次排序，状态与行水位相同。 |
| **A08**<br>P1 · 源码 | 按轮请求先取整会话快照再过滤，即使目标只有几行。<br>[SessionProjectionService:213](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L213) | 维护 turnId 到行 ID 的索引，按需复制该轮。冷缺失复用已有按轮取数和缺失 turnId 的有界处理。 | 总历史扩大十倍，单轮访问行数保持相同，续跑段完整。 |
| **A09**<br>P1 · 源码 | 翻页边界遇到续跑需额外向前读，再为 hasOlder 查一行。旧数据可向前查多批。<br>[SessionProjectionService:1413](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1413) [SessionProjectionService:1448](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1448) | 查询多取一条探测，已知 turnId 直接补齐边界轮并重新确定游标；旧数据仍按现有语义处理。 | 测试跨 1、21、50 个续跑段及旧数据，往返数受控且无拆轮、重行。 |
| **A10**<br>P1 · 条件 | 批读事实异常会降级到逐 run，缺失结果也可能再次单查。数据库变慢时会放大负载。<br>[ConversationHistoryReplayService:222](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java#L222) [ConversationHistoryReplayService:253](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java#L253) [SessionProjectionService:1473](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1473) | 将缺失、坏数据、瞬时故障分开处理。仅对可隔离坏记录分块重试一次，统一受请求预算约束，保留现有缺失提示。 | 注入批查超时，100 个 run 不触发 100 次单查；单条坏记录不吞掉正常轮。 |
| **A11**<br>P1 · 源码 | 按轮冷构建也进入会话级名册装配，补派发卡的条件分支还查询最多 200 个树节点。<br>[SessionProjectionService:257](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L257) [SessionProjectionService:1096](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1096) [SessionProjectionService:1197](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L1197) | 区分轮内引用与会话全局状态，批查引用的子会话和本轮缺失派发，复用已装配的权威目录。 | 无子任务轮不触发扫描，历史孤立派发仍可定位。 |
| **A12**<br>P2 · 条件 | 可选 includeFiles 的 bootstrap 在历史之后取会话产物，随后才装配待审批数据。<br>[ConversationSessionBootstrapApplicationService:71](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/query/ConversationSessionBootstrapApplicationService.java#L71) | 统计仍启用文件的调用方。对确需清单的页面先返回版本与首批索引，剩余分页，保留等待输入的即时交付。 | 万产物会话分别测开关两种调用，现有关闭文件的首屏零文件查询。 |
| **A13**<br>P2 · 源码 | bootstrap 摘要页已查上下文使用量，行回放也会查询，同一次切换可能重复。<br>[ConversationHistoryReplayService:144](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java#L144) [ConversationHistoryReplayService:225](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java#L225) | 先关联同一次切换的请求；重叠时按已结束 run 版本复用轻量 usage，运行中由最新事件覆盖。 | 统计同版本重复查询，验证多模型及内部调用选择规则。 |

## B　实时流、会话锁与连接容量

行流使用 logEpoch 和 seq，原始会话流使用 eventSeq。行流已有合帧、续传、单连接排空和超限重同步。下面的改动以保持有序和准确终态为前提。

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **B01**<br>P0 · 源码 | 正文与推理每片都把旧字符串与新片拼起来，广播合并发生得更晚。<br>[SessionProjection:910](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java#L910) [SessionProjectionService:2588](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2588) | 活动行按块追加，只在快照、覆盖及封口时生成不可变全文，广播仍发原增量；检查所有直接读 payload 的路径。 | 相同 1 MiB 正文按 16、256、4096 字符分片，累计复制量接近线性，重连全文逐字一致。 |
| **B02**<br>P0 · 源码 | 生命周期帧在会话锁内同步刷新目录，队列变化也在锁内取数。慢 SQL 会堵同一会话其他帧。<br>[SessionProjectionService:2573](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2573) [SessionProjectionService:2602](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2602) [SessionProjectionService:2730](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2730) | 按会话串行提交，版本化读取在锁外执行，连续刷新合并；保留触发帧与名册的提交屏障，拒绝过时结果。 | 注入 200 ms 慢查询，锁内无 JDBC，乱序完成与并发子任务状态完全一致。 |
| **B03**<br>P0 · 源码 | 发布函数在调用线程依次执行订阅回调，投影工作会占用发布者。<br>[AgentSessionStreamHub:69](../../../Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java#L69) [AgentSessionStreamHub:396](../../../Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java#L396) [SessionProjectionService:860](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L860) | 给投影消费者有界的会话串行队列，先合并允许合并的事件，超限按水位重建。账本提交、停止与审批事件保序。 | 一个订阅回调慢 500 ms 时，记录发布线程、其他会话 P99 和队列上限，终态零丢失。 |
| **B04**<br>P0 · 条件 | 行流排空池为 cachedThreadPool，连接队列有限，阻塞发送仍可能带来大量平台线程。<br>[SessionProjectionService:109](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L109) [SessionProjectionService:113](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L113) [SessionProjectionService:2321](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2321) | 先压慢客户端。Java 21 虚拟线程配全局及用户在途发送限额，核查阻塞写和 pinned 事件，设置写截止时间并释放断连资源。 | 1000 连接中 10% 极慢，平台线程数有上界，正常连接尾延迟和重连数达标。 |
| **B05**<br>P1 · 源码 | 两个调度线程同时承担延迟合帧和回放缓冲刷新，定时任务进入同步区并做合并。<br>[SessionProjectionService:103](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L103) [SessionProjectionService:2240](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2240) [SessionProjectionService:2765](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2765) | 定时器只发到期信号，由每会话排空器做合并，统计预定时间与实际时间差。 | 突发 500 个到期任务，P95 调度迟到低于合帧窗口，终态立即刷新。 |
| **B06**<br>P1 · 源码 | 增量日志深复制嵌套结构并估字节，连接还会再次遍历估算。<br>[ConversationDeltaLog:52](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationDeltaLog.java#L52) [ConversationDeltaLog:144](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationDeltaLog.java#L144) [ConversationDeltaLog:248](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationDeltaLog.java#L248) [SessionProjectionService:2387](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2387) | 构建不可变帧时一次完成复制和重量计算；相同权限、相同帧视图复用结果，裁剪后重新计量。 | 1、10、50 个订阅者下同一 payload 深遍历次数与视图种类相关，修改源对象不污染旧帧。 |
| **B07**<br>P1 · 源码 | 快照入队连续两次计算估算大小，估算遍历每行。<br>[SessionProjectionService:2288](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2288) [SessionProjectionService:2393](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2393) | 局部保存重量给队列节点和 pendingBytes 共用。 | 大快照每次入队只估一次，出队后字节计数归零。 |
| **B08**<br>P1 · 条件 | 溢出判断要求队列非空，单个超大帧或重同步快照可能越过 4 MiB 目标。<br>[SessionProjectionService:2299](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2299) | 单列大帧预算。大快照按同一水位分段、校验完整后原子替换，超大详情转按需加载，防止无限重同步。 | 发送大于预算的单帧、慢读和中途断线，峰值受限且不出现半页或重试循环。 |
| **B09**<br>P0 · 条件 | 活投影订阅后、启动排空完成前，新帧进入 ArrayList。若持续到达速度超过处理速度，可能堆积且每批复制。<br>[SessionProjectionService:2442](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2442) [SessionProjectionService:2468](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2468) [SessionProjectionService:2533](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2533) | 引入启动字节上限与时间上限，压缩相邻追加，越界使用一致水位重新取基线，控制帧独立保序。 | 在订阅成功后延迟处理 5 秒并持续发帧，内存有界且实时结果与冷回放相同。 |
| **B10**<br>P1 · 源码 | 原始流 Conn 在锁内发送，接入期逐帧排队，释放时仍持锁逐条发。<br>[AgentSessionStreamHub:287](../../../Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java#L287) [AgentSessionStreamHub:309](../../../Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/cute/support/AgentSessionStreamHub.java#L309) | 核对该入口流量，复用有界单写者排空机制，按 eventSeq 去重并保留 attach 语义。 | 暂停单个原始流客户端，其他观察者继续接收，断开不停止 run。 |
| **B11**<br>P1 · 源码 | 轮头、审批、计划、子任务更新触发全行排序和状态归约。普通正文已跳过。<br>[SessionProjection:375](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java#L375) [SessionProjection:715](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java#L715) | 维护参与状态计算的有序子集，终态、删除、替换时同步更新。用旧全量算法作为离线测试判定器。 | 历史正文增至 5 万行，单次审批只遍历状态相关行，随机序列逐步比对通过。 |
| **B12**<br>P1 · 条件 | 启动重建后逐个订阅者生成快照，同一会话多观察者重复排序、裁剪。<br>[SessionProjectionService:2516](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2516) [SessionProjectionService:995](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L995) | 同一提交水位生成一次不可变快照，按 detail 级别分组生成输出，连接独立排队。 | 20 个观察者两种 detail，构建次数最多对应两种视图，无跨权限共享。 |
| **B13**<br>P2 · 源码 | 子任务归并、派发行去重和终答去重在部分写路径扫描 rowsById。<br>[SessionProjection:1558](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java#L1558) [SessionProjection:1687](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java#L1687) | 按 turn、派发标识和终答候选维护小索引，先用火焰图确认收益。 | 大量重复派发及补帧时只访问同轮候选，去重结果不变。 |
| **B14**<br>P1 · 源码 | 创建活会话时日志参数为 projection.rows().size()，即使 debug 关闭，求值也要复制排序。重建判空类似。<br>[SessionProjectionService:850](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L850) [SessionProjectionService:2490](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L2490) [SessionProjection:290](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjection.java#L290) | 由投影暴露同步的常数时间计数和判空，避免为取数量物化有序列表。 | 关闭日志时无额外排序；打开日志时行数正确。 |
| **B15**<br>P1 · 条件 | liveSessions.compute 回调内会冷构建、重建或恢复订阅，可能阻塞并发更新。<br>[SessionProjectionService:823](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L823) [SessionProjectionService:848](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java#L848) | 映射内只登记初始化占位，在外部构建，按代次原子发布；关闭、失败和重试都清理对应代次。 | 慢库下同键只有一个有效订阅，不同键并发打开无额外锁等待。 |

## C　Agent 步进、上下文、模型与并发

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **C01**<br>P0 · 源码 | 已有供应商 token 基线时仍先计算完整本地估算，再估增量。<br>[ContextTokenTracker:75](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/ContextTokenTracker.java#L75) [TokenCounter:374](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/TokenCounter.java#L374) | 拆开形状指纹与完整计数，基线、长度和前缀版本有效时只计新增消息，裁剪、替换、换模型时重算。 | 跟踪被遍历的消息条数，正常追加只遍历增量，压缩和换工具结果与原算法一致。 |
| **C02**<br>P1 · 源码 | 估算过程遍历工具、整理名称、生成稳定 schema 和指纹。工具集大时多次重复。<br>[TokenCounter:272](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/TokenCounter.java#L272) [TokenCounter:386](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/TokenCounter.java#L386) | 在工具集合定版时生成只读描述和估算，按协议、权限、工具版本失效。MCP 刷新或工具集合变动时立即换版。 | 固定 200 个工具跑 50 步，稳定 schema 仅生成一次，动态注入后正确失效。 |
| **C03**<br>P1 · 源码 | 请求观测再次估算 prompt 并生成多条日志。<br>[LlmPromptObservability:58](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservability.java#L58) [LlmPromptObservability:66](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservability.java#L66) [LlmPromptObservability:236](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmPromptObservability.java#L236) | 同一次调用共享估算对象，合并成功摘要日志并采样高频明细。错误、用量、审计及缓存命中指标完整保留。 | 比对每次调用估算次数、日志字节、分配量和账本记录数。 |
| **C04**<br>P1 · 源码 | 工作记忆加载先查全部 READY 轮，再批读全部消息、按轮分组和还原。长上下文启动占内存。<br>[SessionWorkingMemoryServiceImpl:75](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java#L75) [working_memory_message_mapper.xml:109](../../../Cute-agent-app/src/main/resources/mybatis/mapper/working_memory_message_mapper.xml#L109) | 按有效压缩边界和消息序号流式还原，用完整前缀版本复用已验证的不可变段。保持工具配对和 provider 状态装载。 | 一万条消息测首次及连续下一轮，模型输入顺序、内容、估算与基线相同。 |
| **C05**<br>P0 · 源码 | 追加已有轮要查最新轮、查最大序号、批插、更新统计。<br>[SessionWorkingMemoryServiceImpl:156](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java#L156) [SessionWorkingMemoryServiceImpl:187](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java#L187) | 在短事务里对轮头做版本校验并原子分配序号区间，分配与写入、统计共成败。存量先从真实最大序号校准。 | 统计 SQL 往返；并发追加、重复提交、插后故障和重启无丢失或序号碰撞。 |
| **C06**<br>P1 · 条件 | 64 个分段锁覆盖追加和压缩写入，碰撞的无关会话相互等待。<br>[SessionWorkingMemoryServiceImpl:52](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java#L52) [SessionWorkingMemoryServiceImpl:142](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java#L142) [SessionWorkingMemoryServiceImpl:260](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/cute/service/impl/SessionWorkingMemoryServiceImpl.java#L260) | 先量每段等待，结合 C05 把投影计算移出临界区，由数据库并发控制兜底。进程内按活跃键收敛，及时释放。 | 构造同段不同会话并发及同会话多节点写，慢会话不阻塞无关键。 |
| **C07**<br>P1 · 源码 | 已增量写消息，成功后仍拷贝整个消息列表保存新基线。<br>[BaseAgent:1057](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java#L1057) [BaseAgent:1105](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java#L1105) | 区分只需数量的调用方和真正需要快照的调用方，使用不可变分段前缀与已持久化位置，压缩后换代。 | 百步任务累计复制引用数量近线性，停止、失败重试、收尾追加无重复。 |
| **C08**<br>P1 · 源码 | 正常裁剪已递减 token，但反复复制剩余列表；handoff 分支还循环重新估算。<br>[WorkingMemoryCompactor:252](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java#L252) [WorkingMemoryCompactor:280](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java#L280) [WorkingMemoryCompactor:289](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/WorkingMemoryCompactor.java#L289) | 预计算每条代价与安全切点，维护左右边界，最后一次物化。保留交接、摘要及工具请求响应配对。 | 一万条短消息逐条裁剪，分配量和估算次数接近线性，随机样本输出逐条相同。 |
| **C09**<br>P0 · 源码 | 步进边界按用户输入、后台通知等分别领取；无预领取时每类都会先清理耗尽项再锁定查询。<br>[BaseAgent:337](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java#L337) [BaseAgent:390](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java#L390) [BaseAgent:472](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java#L472) [MyBatisSessionInboxPersistence:86](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java#L86) | 一次事务批量领取所需种类，保留每类额度、顺序、租约和预领取排除条件；空闲快检不能漏掉数据库跨节点消息。 | 空队列百步 SQL 下降，覆盖提交恰逢终答、过期租约、失败补投和重启。 |
| **C10**<br>P1 · 源码 | 失败和停止后按行释放 claim，大批消息产生多次写。<br>[MyBatisSessionInboxPersistence:160](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java#L160) [MyBatisSessionInboxPersistence:199](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java#L199) | 按目标状态与退避时间分组批量条件更新，校验 session、run、原状态及受影响行。 | 100 条领取后并发停止，写次数由状态分组决定，无误释放他人 claim。 |
| **C11**<br>P1 · 源码 | 后台任务注册表按所有者或子会话多次遍历任务集合。<br>[RuntimeBackgroundTaskRegistry:715](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java#L715) [RuntimeBackgroundTaskRegistry:747](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java#L747) | 按 owner、childSession 建活跃索引，注册、终态、恢复、删除同一处维护。 | 任务量增加十倍，单 owner 查询只访问其任务，压力结束索引项归零或符合保留策略。 |
| **C12**<br>P0 · 条件 | 生产模板 task 32、tool 128、llm 64、dispatch 32，主库连接池 25。下游同时变慢时可能集中等待或拒绝。<br>[application-prod.yml:190](../../../Cute-agent-app/src/main/resources/application-prod.yml#L190) [application-prod.yml:274](../../../Cute-agent-app/src/main/resources/application-prod.yml#L274) [BoundedVirtualThreadExecutor:65](../../../Cute-agent-app/src/main/java/org/wwz/ai/config/executor/BoundedVirtualThreadExecutor.java#L65) | 按实际持连接时间、模型限额和工具服务容量配额。对交互、后台和结算分别保留预算，逐级升压找吞吐拐点。 | 记录成功任务每分钟、连接等待、拒绝率与停止耗时；禁止把四个并发值直接相加当连接需求。 |
| **C13**<br>P1 · 条件 | 同步子 Agent 许可在生产模板最长等 240 秒，等待可能耗尽整轮预算。<br>[application-prod.yml:272](../../../Cute-agent-app/src/main/resources/application-prod.yml#L272) [SubAgentConcurrencyGate:75](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentConcurrencyGate.java#L75) | 按剩余截止时间截断等待，支持取消唤醒，按根任务公平准入，保留嵌套重入规则。 | 32 个许可占满时，新交互有保留容量，取消的等待者及时退出，无许可泄漏。 |
| **C14**<br>P1 · 条件 | 后台子 Agent 单独使用每任务一个线程的执行器，线程便宜但任务持有上下文与外部资源。<br>[BackgroundSubAgentExecutor:61](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java#L61) [BackgroundSubAgentExecutor:176](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/BackgroundSubAgentExecutor.java#L176) | 盘点树限额和运行中实际数量，在入口统一核算根任务、用户及全局后台配额，持久化等待项只保留最小标识。 | 多根任务同时分叉，最大在途数受配额约束，拒绝或排队有确定终态和回传。 |
| **C15**<br>P1 · 源码 | 派发繁忙时在提交循环内直接执行子 Agent，会推迟同批后续工具的提交。<br>[ToolExecutionPipeline:126](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java#L126) [ToolExecutionPipeline:138](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java#L138) | 先提交独立且可执行的同批任务，再按原序执行被拒的内联任务，保留防父子互等与结果排序。 | 故意占满派发池，短工具启动延迟下降，嵌套分叉不死锁，审批独占规则通过。 |
| **C16**<br>P0 · 条件 | 批量工具以 allOf 汇合，含长工具时批次级超时为 0。个别下游卡住会拖延整轮。<br>[ToolBatchRunner:60](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolBatchRunner.java#L60) [ToolBatchRunner:62](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolBatchRunner.java#L62) | 逐工具传递截止时间和取消钩子，长任务依现有心跳与进度续租，完成后按调用顺序合并。核查底层已有超时。 | 模拟一快一慢、无响应、长时有进度三种情况，阻塞能中止，成功工具不重跑。 |
| **C17**<br>P1 · 条件 | 空响应补试、同步退避与异步重试分散在不同实现，连续故障中可能占用预算。<br>[LlmResilientCompletionPort:60](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/retry/LlmResilientCompletionPort.java#L60) [LlmRequestRetry:108](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestRetry.java#L108) [LlmRequestRetry:213](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestRetry.java#L213) | 先按真实调用栈对账实际尝试次数，统一使用现有重试预算、剩余时间和 Retry-After，已发可见增量时禁止盲重放。 | 模拟空答、429、超时及首片后断线，逐次核对请求数、计费 token 与最终文本。 |
| **C18**<br>P2 · 源码 | 同步重试用 sleep，等待期间取消反馈可能滞后。<br>[LlmRequestRetry:347](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/LlmRequestRetry.java#L347) | 查清同步入口流量，改为取消信号可唤醒的延时，延时期间归还纯网络并发许可，继续使用独立结算池。 | 退避中 stop，立即终止后续尝试，结算完整。 |

## D　MySQL、会话搜索与任务复盘

先在脱敏副本核对 SHOW CREATE TABLE、SHOW INDEX 和数据分布。下列 SQL 形态可从 Mapper 定位，扫描行数、临时表、回表和锁竞争需执行计划确认。建议索引只列候选列，实施前先排除已有等价索引。

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **D01**<br>P1 · 条件 | 侧栏每个根会话带相关子查询统计子会话。<br>[dialogue_session_ledger_mapper.xml:112](../../../Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml#L112) | 对比现有索引探测和先定页再按 root_session_id 批量聚合，检查 root_session_id、deleted、session_id 的覆盖。 | 50 个根、每根千子会话，对比实际循环和读取行，计数含后代且排除自身。 |
| **D02**<br>P1 · 条件 | 侧栏归属为本人或绑定渠道，置顶与普通会话的游标条件叠加。<br>[dialogue_session_ledger_mapper.xml:357](../../../Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml#L357) [dialogue_session_ledger_mapper.xml:408](../../../Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml#L408) | 分别验证 user_id 与 binding_id 起始的索引。必要时各路限量取键，去重后按原完整排序取页。 | 同时间戳、置顶切换、兼属两路、解绑均无遗漏或越权，深页读取规模稳定。 |
| **D03**<br>P1 · 源码 | 侧栏标题和最近问题使用双边模糊匹配，普通前缀索引难以缩小文本匹配。<br>[dialogue_session_ledger_mapper.xml:388](../../../Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_session_ledger_mapper.xml#L388) | 按用户先缩小候选。验证 MySQL ngram 或可重建字符倒排索引，原条件精确复核，单字、标点和转义必须保持召回。 | 冷热词、单汉字、百分号、下划线和中英文混排与旧查询结果完全一致。 |
| **D04**<br>P0 · 源码 | 记忆扩展词已合成一次往返，但每词一个 UNION 分支，带字符转换、正文及工具 JSON 模糊匹配、窗口排序。<br>[working_memory_message_mapper.xml:233](../../../Cute-agent-app/src/main/resources/mybatis/mapper/working_memory_message_mapper.xml#L233) [working_memory_message_mapper.xml:261](../../../Cute-agent-app/src/main/resources/mybatis/mapper/working_memory_message_mapper.xml#L261) | 去重等价词，索引先返回受权限和可见性约束的候选 ID，再按原语义逐词精排，只对命中行取宽列。 | 1、8、32 词对比扫描字节、排序与耗时，保持每词 top-N、分组、顺序及 MODEL_ONLY 过滤。 |
| **D05**<br>P2 · 条件 | 部分历史摘要路径使用 offset 分页。<br>[ConversationHistoryReplayService:129](../../../Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java#L129) [dialogue_run_ledger_mapper.xml:209](../../../Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_run_ledger_mapper.xml#L209) | 识别深页流量，迁移到已有时间加 ID 游标，一次更新消费者、接口与测试，保留历史数据可读。 | 第 1 与第 1000 页扫描量同阶，并发插入时连续翻页无重复。 |
| **D06**<br>P1 · 条件 | usage 批量查询通过分组与 NOT EXISTS 选择每轮最后有效调用。<br>[llm_invocation_ledger_mapper.xml:214](../../../Cute-agent-app/src/main/resources/mybatis/mapper/llm_invocation_ledger_mapper.xml#L214) | 评估 run_id、deleted、id 索引；若内部调用密集，单次条件聚合算出首选与兜底 ID，再按主键回表。 | 多次重试、纯内部调用、混合调用均返回同一 usage，减少子查询循环。 |
| **D07**<br>P1 · 条件 | 查最近工具记录的派生表先按工具调用聚合产物，再关联并限量。<br>[tool_invocation_ledger_mapper.xml:306](../../../Cute-agent-app/src/main/resources/mybatis/mapper/tool_invocation_ledger_mapper.xml#L306) | 用计划确认下推程度，先取当前用户本页工具 ID，再仅聚合这些 ID 的产物。 | 历史产物扩大十倍，取同一页的聚合行数基本不变。 |
| **D08**<br>P2 · 源码 | 最近工具列表还随行带 input_json、model_content_json、tool_result。<br>[tool_invocation_ledger_mapper.xml:294](../../../Cute-agent-app/src/main/resources/mybatis/mapper/tool_invocation_ledger_mapper.xml#L294) | 对实际列表消费字段做清单，列表使用必要预览，详情按 ID 和归属取全量。 | 大工具输出时记录响应字节与堆占用，详情完整，卡片展示一致。 |
| **D09**<br>P2 · 源码 | 撤回时对剩余运行分别 COUNT，再多次取最新记录。<br>[dialogue_run_ledger_mapper.xml:373](../../../Cute-agent-app/src/main/resources/mybatis/mapper/dialogue_run_ledger_mapper.xml#L373) | 一次条件聚合各计数，一次稳定排序取最新行，和撤回同事务更新。 | 万轮会话撤回对比 SQL 扫描行和锁时长，空会话、失败、停止状态正确。 |
| **D10**<br>P1 · 条件 | 领取队列查询同时匹配到期 pending 和过期 claimed，按 ID 排序加锁。<br>[session_inbox_mapper.xml:55](../../../Cute-agent-app/src/main/resources/mybatis/mapper/session_inbox_mapper.xml#L55) | 用两种状态占比测试选择性与锁范围。必要时先按状态索引选候选，再按 ID 统一锁定、复核与领取。 | 并发领取无双领，按约定顺序，锁等待和死锁率下降。 |
| **D11**<br>P2 · 源码 | 多处只问是否存在却执行 COUNT 大于零。<br>[MyBatisSessionInboxPersistence:253](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/inbox/MyBatisSessionInboxPersistence.java#L253) [session_inbox_mapper.xml:236](../../../Cute-agent-app/src/main/resources/mybatis/mapper/session_inbox_mapper.xml#L236) | 仅布尔调用用 EXISTS 或 LIMIT 1，真实计数接口保留精确结果。 | 大量待投时首个命中停止读取，空集和过期条件正确。 |
| **D12**<br>P1 · 源码 | 复盘树逐会话查摘要，再逐 run 查详情；指定 ID 路径也逐条查归属摘要与详情。已有 20 个 run 上限。<br>[TaskReviewApplicationService:108](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/review/TaskReviewApplicationService.java#L108) [TaskReviewApplicationService:237](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/review/TaskReviewApplicationService.java#L237) | 批量验证可见 ID、批量读取详情并按输入重排，树分支先整体检查上限。复用包含审计事实的 queryRunDetails。 | 20 个 run SQL 数不再随节点数逐条增加，越权和超限保持拒绝。 |
| **D13**<br>P1 · 源码 | 复盘包完整构建后先转 JSON 再转 UTF-8 数组测 20 MiB 上限。<br>[TaskReviewApplicationService:66](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/review/TaskReviewApplicationService.java#L66) [TaskReviewApplicationService:148](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/review/TaskReviewApplicationService.java#L148) | 按脱敏后内容向有上限的缓冲流写一次，越界立即停止，校验通过后提交响应。 | 19、20、21 MiB 和多字节正文，峰值内存与预算挂钩，超限无半包。 |

## E　MCP、浏览器、文件、沙箱和媒体

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **E01**<br>P1 · 源码 | 部分同步 MCP 路径持有 runtime 锁等待远端返回，慢请求阻塞同实例。<br>[McpRegistry:1629](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java#L1629) [McpRegistry:1492](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java#L1492) | 按传输协议和服务能力区分必须串行与允许多路复用的调用。可并发的只锁状态切换并限并发，进度和取消按请求路由。 | 一慢九快调用测排队时间，独占服务保持串行，无回包串线。 |
| **E02**<br>P2 · 源码 | STDIO 临时模式每次创建和关闭运行时，规避已有 transport 失效问题。<br>[McpRegistry:1646](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java#L1646) | 测启动占比。仅对生命周期测试通过的服务采用隔离租赁池、健康检查和失败销毁；无法安全复用时改进子进程冷启动。 | 连续 1000 次含崩溃重连，进程、句柄收敛且调度器持续可用。 |
| **E03**<br>P1 · 源码 | 注册表按服务逐个建客户端、发现工具、资源和模板，慢服务延长整轮刷新。<br>[McpRegistry:143](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java#L143) [McpRegistry:984](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpRegistry.java#L984) | 在临时快照中有界并发发现，不跨客户端共享非线程安全对象。按原顺序解决命名冲突后原子发布。 | 注入一个不可达服务，健康服务可用时间、冷却和旧资源回收符合预期。 |
| **E04**<br>P1 · 条件 | BSK 默认按 session 串行，忙时加入双端队列，执行中的慢命令会积压后续命令。<br>[BskSessionQueue:45](../../../Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskSessionQueue.java#L45) [BskSessionQueue:97](../../../Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskSessionQueue.java#L97) | 在现有独立控制面之外给每个 session 和用户设置队列字节、长度与排队期限；过期命令出队前取消。 | 同一会话持续提交，内存稳定、动作严格有序，停止命令可及时生效。 |
| **E05**<br>P2 · 条件 | 走主机 CLI 适配器的调用会建进程并等待退出。已有 BSK 常驻会话。<br>[HostProcessCliAdapter:57](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/port/HostProcessCliAdapter.java#L57) [BskServeSession:188](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/BskServeSession.java#L188) | 按后端统计进程创建占比，确实支持常驻协议的命令复用现有会话，按用户、环境与工作目录隔离，超时销毁。 | 连续 50 条短命令，报告进程数及首条、后续延迟，跨用户上下文隔离。 |
| **E06**<br>P1 · 源码 | 浏览器下载与截图将 Base64 逐块解码后收集，再 Buffer.concat 复制整包。<br>[files.ts:182](../../../Cute-BrowserStack/adapter-host/src/bsk/commands/files.ts#L182) [screenshot.ts:116](../../../Cute-BrowserStack/adapter-host/src/bsk/commands/screenshot.ts#L116) | 已知长度则预分配校验偏移，写文件的消费者直接流式写临时文件，校验后发布，失败清理与释放传输句柄。 | 大文件及多截图并发测峰值 RSS，乱序、断流、空文件与哈希验证通过。 |
| **E07**<br>P2 · 条件 | 长截图逐片检查标签状态、截取并将数据 URL 经 Blob 解码。<br>[screenshot-full-page.ts:217](../../../Cute-BrowserStack/BrowserSkill/apps/extension/src/tools/screenshot-full-page.ts#L217) [screenshot-full-page.ts:232](../../../Cute-BrowserStack/BrowserSkill/apps/extension/src/tools/screenshot-full-page.ts#L232) | 拆分 CDP、解码、拼接、导出计时。只在内存预算内让上一片编码与下一片准备重叠，及时关闭位图，保留逐片归属检查。 | 超长页面拼接无错位，切页立即终止，峰值像素与耗时可控。 |
| **E08**<br>P2 · 源码 | Code Mode 已共享 Engine，但每次仍构造包装源码并 eval，工作区缓存命中前也会 stat。<br>[GraalJsContextFactory:57](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/GraalJsContextFactory.java#L57) [GraalJsCodeModeExecutor:150](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/GraalJsCodeModeExecutor.java#L150) [GraalJsCodeModeExecutor:290](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/GraalJsCodeModeExecutor.java#L290) | 测编译和 stat 占比，按源码哈希及包装器版本缓存受限 Source，按可信版本失效。每次独立 Context、绑定和取消。 | 同脚本百次执行计编译次数，变更即时生效，跨用户无变量残留。 |
| **E09**<br>P1 · 源码 | Code Mode 大文件分片读后累积到输出流，再复制为字节数组，二进制还需 Base64。<br>[WorkspaceCodeCapability:87](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/WorkspaceCodeCapability.java#L87) [WorkspaceCodeCapability:105](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/WorkspaceCodeCapability.java#L105) [WorkspaceCodeCapability:320](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/WorkspaceCodeCapability.java#L320) | 按可信文件大小和预算预分配，文本分块解码，大二进制在跨服务层使用流式传输，JS 入口按需编码一次。 | 接近上限文件记录分配倍数，含 BOM、多字节跨片和超限样本正确。 |
| **E10**<br>P0 · 源码 | writeMany 的 overlay 刷盘仍逐项校验、注册产物和插 file_record，网络往返随文件数增长。<br>[WorkspaceCodeCapability:122](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/WorkspaceCodeCapability.java#L122) [WorkspaceCodeCapability:146](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/WorkspaceCodeCapability.java#L146) | Home 端批量比较版本并按文件幂等落盘，返回明确的成功、冲突、失败清单。Java 批量登记成功项，登记失败可用同一键补齐。 | 100 文件比较 RPC 和 SQL 次数，注入版本冲突、半途断线与重放，零覆盖、零重复。 |
| **E11**<br>P1 · 源码 | Home 批读接口在单次 HTTP 内逐路径调用 service.read。<br>[home_batch.py:42](../../../cute-tool/cute_tool/api/home_batch.py#L42) | 批量查索引，按路径去重读内容再依请求顺序分发，限制累计返回字节并保留逐项错误与拒绝规则。 | 重复、缺失、拒绝、超大及正常文件混合，物理读取次数随唯一合法路径数增长。 |
| **E12**<br>P0 · 实测 | 按行读取为了 totalLines 会读到 EOF，即使只取前十行。<br>[home/service.py:432](../../../cute-tool/cute_tool/home/service.py#L432) [home/service.py:451](../../../cute-tool/cute_tool/home/service.py#L451) | 按文件版本和编码保存行总数与稀疏字节偏移，写入或首次完整遍历时生成；命中后 seek 最近安全解码点。 | 复跑实验二，首次完整计数和缓存命中分别报时；命中只读目标附近，修改后总行数准确。 |
| **E13**<br>P1 · 源码 | 行解析反复查找换行并切掉字符串前缀，短行密集时复制后缀，超长单行会积累 pending。<br>[home/service.py:420](../../../cute-tool/cute_tool/home/service.py#L420) [home/service.py:425](../../../cute-tool/cute_tool/home/service.py#L425) | 在块内移动游标，跨块只保存有预算的目标行片段与计数状态，保留换行和编码边界。 | 同体积短行、单行、无尾换行、GB18030 与 CRLF 用例，峰值内存不随单行长度增长。 |
| **E14**<br>P1 · 源码 | 目录游标分页先列出、排序、过滤所有可见子项，再切页。<br>[home/service.py:119](../../../cute-tool/cute_tool/home/service.py#L119) [home/service.py:621](../../../cute-tool/cute_tool/home/service.py#L621) | 按 owner、目录、版本及规则维护稳定有序的可见项索引，游标二分定位；外部写入需有失效及重扫机制。 | 十万项目录翻十页，除首次构建外无逐页全目录扫描，拒绝项不影响计数。 |
| **E15**<br>P1 · 源码 | 目录列表为每个子目录统计可见孩子；树到深度边界仅判断有无子项也构建完整列表。<br>[home/service.py:132](../../../cute-tool/cute_tool/home/service.py#L132) [home/service.py:549](../../../cute-tool/cute_tool/home/service.py#L549) [home/service.py:613](../../../cute-tool/cute_tool/home/service.py#L613) | 布尔探测找到首个合法条目即停，精确计数复用版本化索引或无排序计数，权限过滤前置。 | 200 个子目录逐个计数与基线相同，仅含隐藏文件时不泄露存在性。 |
| **E16**<br>P1 · 源码 | 未索引或元数据变化时，读取小片段也可能计算整文件哈希。<br>[home/service.py:294](../../../cute-tool/cute_tool/home/service.py#L294) [home/service.py:305](../../../cute-tool/cute_tool/home/service.py#L305) | 上传、同步、写入时流式同步计算哈希，外部改动按稳定版本合并在途计算，校验读前后状态。 | 冷读与热读分别测磁盘字节，首次并发只计算一次，写入冲突保护有效。 |
| **E17**<br>P0 · 源码 | 异步上传循环直接写临时文件，异步产物登记和技能包解析也同步执行。<br>[home_transfer.py:88](../../../cute-tool/cute_tool/api/home_transfer.py#L88) [home_transfer.py:201](../../../cute-tool/cute_tool/api/home_transfer.py#L201) [home_transfer.py:225](../../../cute-tool/cute_tool/api/home_transfer.py#L225) | 将阻塞写入、SQLite 及解包放在有界工作线程，按块背压，保留一次性票据与取消清理。 | 多路慢磁盘上传期间事件循环延迟和普通 stat P95 达标，取消无遗留文件。 |
| **E18**<br>P1 · 条件 | Home 索引开启 WAL，写事务 BEGIN IMMEDIATE，多个写方仍争一个 SQLite 写入口。<br>[store.py:140](../../../cute-tool/cute_tool/home/store.py#L140) [store.py:419](../../../cute-tool/cute_tool/home/store.py#L419) | 测 busy 时间和事务长度，复用 record_upserts 合并小写，耗时文件处理放到事务外。跨主机写需求明确后再评估分片。 | 1、8、32 并发写，比较锁等待、吞吐与变化序号，崩溃后可恢复。 |
| **E19**<br>P1 · 源码 | E2B 重建基线要遍历本地、计算哈希、加载全部索引，再构造批量条目。<br>[e2b_home_sync.py:1019](../../../cute-tool/cute_tool/tool/e2b_home_sync.py#L1019) [e2b_home_sync.py:1042](../../../cute-tool/cute_tool/tool/e2b_home_sync.py#L1042) | 新副本优先读取已校验的版本清单，分段校验未知文件，分块传输，最终以完整版本一次发布。 | 十万小文件冷开统计扫描与哈希字节，重建中断不能标记完整。 |
| **E20**<br>P1 · 源码 | 对账路径已跳过全量哈希，但仍同时装入本地、索引、远端和路径集合。<br>[e2b_home_sync.py:1645](../../../cute-tool/cute_tool/tool/e2b_home_sync.py#L1645) | 按目录版本缩小差异范围，有序分批归并；保留周期全量核验，覆盖日志缺口、删除墓碑与双边冲突。 | 十万文件改十个时记录枚举数、峰值 RSS 和传输字节，丢事件仍最终一致。 |
| **E21**<br>P2 · 源码 | 后台 Shell 完成观察采用固定 30 秒间隔休眠再访问远端。<br>[ShellCompletionWatcher:35](../../../Cute-agent-app/src/main/java/org/wwz/ai/config/ShellCompletionWatcher.java#L35) [ShellCompletionWatcher:95](../../../Cute-agent-app/src/main/java/org/wwz/ai/config/ShellCompletionWatcher.java#L95) | 后端支持时改用带游标的完成通知或长轮询，统一管理到期与重连；断线后依权威状态补查。 | 统计命令退出至父任务收到通知的 P95，空闲请求量、重启补投和取消均验收。 |
| **E22**<br>P1 · 源码 | 参考图压缩在判断是否需要缩放前完整 ImageIO 解码，还可能同时持有原图和目标图。<br>[ImageGenerationClient:1149](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/imagegeneration/ImageGenerationClient.java#L1149) | 先用 ImageReader 读取头和像素，符合条件直接透传，大图解码阶段采样，按像素总量管并发。 | 小图无完整解码，大图记录堆峰值，方向、透明度、掩膜坐标通过样图比对。 |
| **E23**<br>P1 · 条件 | 终答推送和 QQ 连接使用固定线程池，提交速度持续高于发送速度时等待队列增长。<br>[ChannelTerminalPushService:59](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/agent/channel/outbound/ChannelTerminalPushService.java#L59) [QqBotConnectionManager:50](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/QqBotConnectionManager.java#L50) | 按绑定合并重复连接请求，推送有界排队、幂等投递和慢渠道隔离；先核对现有重试与持久化语义。 | 渠道断网 10 分钟，队列和堆稳定，恢复后终答无重复、用户停止不误发。 |

## F　深度研究与多模态检索

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **F01**<br>P0 · 条件 | 章节任务有并发信号量，事件队列未设 maxsize；慢消费者会积累内容。<br>[deepsearch.py:661](../../../cute-tool/cute_tool/tool/deepsearch.py#L661) [deepsearch.py:686](../../../cute-tool/cute_tool/tool/deepsearch.py#L686) | 按条数与字节双限，同章节中间进度只保留最新，完成和错误单独保序。生成器关闭时取消并回收生产者，防队满时退出死等。 | 下游降到每秒 1 帧并中途断开，队列受控，子任务清零。 |
| **F02**<br>P1 · 源码 | 每个 search 事件重新遍历所有章节和文档生成累计 JSON。<br>[deepsearch.py:551](../../../cute-tool/cute_tool/tool/deepsearch.py#L551) [deepsearch.py:692](../../../cute-tool/cute_tool/tool/deepsearch.py#L692) | 章节版本化，仅编码变化的检索结果，接收端按章节和查询身份更新，最后输出完整有序结果。 | 20 章各 10 个来源时统计编码字节与 CPU，引用序号、去重和回放保持一致。 |
| **F03**<br>P1 · 源码 | 摘要流每批发送从开头到当前位置的 acc，长章累计带宽随刷新次数放大。<br>[deepsearch.py:794](../../../cute-tool/cute_tool/tool/deepsearch.py#L794) | 协议支持按章追加、改写时显式替换和终稿校验，Java 适配与前端一次切换；先减少同窗口重复中间态。 | 同一篇长报告改变 flush_every，传输接近正文加有限元数据，反思改写不重复。 |
| **F04**<br>P1 · 条件 | 章节、抓取、搜索动作各有局部并发限制，多请求叠加时可能冲高上游并发。<br>[deepsearch.py:274](../../../cute-tool/cute_tool/tool/deepsearch.py#L274) [deepsearch.py:658](../../../cute-tool/cute_tool/tool/deepsearch.py#L658) [deepsearch.py:1320](../../../cute-tool/cute_tool/tool/deepsearch.py#L1320) [deepsearch.py:1461](../../../cute-tool/cute_tool/tool/deepsearch.py#L1461) | 对实际外部 I/O 设置进程级、来源级及任务级配额，只在网络调用阶段占许可，按启动 worker 数折算。 | 多任务并行测每来源并发、429、排队与完成率，无嵌套取许可死锁。 |
| **F05**<br>P2 · 源码 | 阶段切换处存在固定 100 ms 等待。<br>[deepsearch.py:417](../../../cute-tool/cute_tool/tool/deepsearch.py#L417) | 验证该等待是否用于流式刷新，改为实际发送完成信号或让出事件循环。 | 对比首检索事件间隔、事件先后及断连处理，确认节省后移除固定等待。 |
| **F06**<br>P0 · 源码 | 启用图片索引时，同一 queries 分别在图片、页面召回中调用同一文本图像编码器。<br>[mrag/retrieval/retriever.py:46](../../../cute-tool/cute_tool/tool/mrag/retrieval/retriever.py#L46) [image_retriever.py:49](../../../cute-tool/cute_tool/tool/mrag/retrieval/image_retriever.py#L49) [image_retriever.py:74](../../../cute-tool/cute_tool/tool/mrag/retrieval/image_retriever.py#L74) | 请求内共享一次向量计算，用同一批向量并发执行两路检索。保留禁用、空向量和维度校验。 | 开启时编码入口调用两次降为一次，关闭时为零，两路命中和排序一致。 |
| **F07**<br>P1 · 源码 | 每次 MRAG 检索新建最多四线程的池并等待结果。<br>[mrag/retrieval/retriever.py:38](../../../cute-tool/cute_tool/tool/mrag/retrieval/retriever.py#L38) | 按应用生命周期复用有界执行器，为 CPU 编码、远程检索分别管容量，关闭时回收；保留按 query 下标归并。 | 50 请求并发线程数有界，召回完整且慢路可按预算取消。 |
| **F08**<br>P1 · 源码 | 文本 embedding 每次方法调用创建 OpenAI 和 HTTP 客户端。<br>[text_embedding.py:30](../../../cute-tool/cute_tool/tool/mrag/embedding/text_embedding.py#L30) | 每 worker 按供应商及凭据版本复用连接池，生命周期关闭，配置轮换失效。 | 连续 100 批比较连接新建数与 TLS 耗时，跨配置隔离。 |
| **F09**<br>P1 · 源码 | 文本向量按固定 10 条串行请求，长短文混合时单批成本差异大。<br>[text_embedding.py:36](../../../cute-tool/cute_tool/tool/mrag/embedding/text_embedding.py#L36) | 按模型 token 和条数双预算装批，限并发提交，按输入下标还原，失败只补缺批。 | 一千条长短文本测吞吐、重试费用、顺序和维度，在线查询延迟不恶化。 |
| **F10**<br>P1 · 源码 | Qdrant 写入先为整批创建点对象，再每千点同步确认。<br>[qdrant_vector_store.py:171](../../../cute-tool/cute_tool/tool/mrag/storage/qdrant_vector_store.py#L171) [qdrant_vector_store.py:202](../../../cute-tool/cute_tool/tool/mrag/storage/qdrant_vector_store.py#L202) | 按估算字节流式构造点并提交，确定稳定批次身份，控制在途批数，等待所有确认再标记入库完成。 | 大文档峰值随批预算变化，故障重试无重复向量，完成后立即可查。 |
| **F11**<br>P2 · 条件 | 批量向量查询已关闭向量回传，但仍要求完整 payload。<br>[qdrant_vector_store.py:246](../../../cute-tool/cute_tool/tool/mrag/storage/qdrant_vector_store.py#L246) | 核对每种召回消费字段，先取排序、引用和过滤所需字段，合并后批取入选正文。 | 统计总 RPC、字节和 P95，只有总成本下降且召回与引用一致时采用。 |
| **F12**<br>P1 · 源码 | 图像编码器的批量文本接口内部逐文本调用，网络层使用 requests.post。<br>[image_embedding.py:132](../../../cute-tool/cute_tool/tool/mrag/embedding/image_embedding.py#L132) [image_embedding.py:171](../../../cute-tool/cute_tool/tool/mrag/embedding/image_embedding.py#L171) | 验证供应商批量支持和维度约束，优先真实批请求，否则复用连接并在统一配额内并发，结果按索引还原。 | 多条子问题统计连接数、总请求数和延迟，重试不改变向量顺序。 |

## G　React 会话、时间线与回放

前端已经使用 Zustand、按批应用增量、轮次版本缓存、主列表虚拟化及 Markdown 增量切块。即使 DOM 数量受控，向 React 提交数据之前仍会处理屏幕之外的历史。

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **G01**<br>P0 · 实测 | 轮次缓存只跳过未变轮的重建，每次仍扫描全部行、登记顺序并生成整份数组。<br>[useConversationProjection.ts:171](../../../ui/src/conversation/data/useConversationProjection.ts#L171) [buildTurnRenderUnits.ts:267](../../../ui/src/conversation/render/buildTurnRenderUnits.ts#L267) [buildTurnRenderUnits.ts:291](../../../ui/src/conversation/render/buildTurnRenderUnits.ts#L291) | 在 store 维护有序 turnId 与分轮行桶，提交变动轮集合，正文追加仅替换该轮。兼顾轮次交错、撤销、乐观行、平移和历史补齐。 | 复跑实验一。5 万行尾部更新 P95 目标低于 2 ms，未变轮对象身份稳定。 |
| **G02**<br>P0 · 源码 | 批量落行先浅拷贝全部 sortedRows，即使只是状态或一行文本。<br>[conversationProjectionStore.ts:916](../../../ui/src/conversation/data/conversationProjectionStore.ts#L916) | 与 G01 共用分段只读视图；状态帧延迟到真正改行才复制，列表按页结构共享，禁止破坏已发布快照。 | 正文更新复制量取决于变更页，纯状态帧复制行数为零。断序仍提交有效前缀。 |
| **G03**<br>P1 · 源码 | 补齐轨迹逐行二分后 splice，大量中部插入反复移动尾部。<br>[conversationProjectionStore.ts:334](../../../ui/src/conversation/data/conversationProjectionStore.ts#L334) [conversationProjectionStore.ts:1164](../../../ui/src/conversation/data/conversationProjectionStore.ts#L1164) | 大量更新先按 rowId 合并、再排序变动集并线性归并，沿用平移与终态保护。 | 在 5 万行中间补 2000 行，结果与逐条应用相同，移动量近线性。 |
| **G04**<br>P1 · 源码 | 重连时浅比较失败后对两份 payload 做 JSON.stringify，嵌套工具数据大时增加临时字符串。<br>[conversationProjectionStore.ts:229](../../../ui/src/conversation/data/conversationProjectionStore.ts#L229) | 优先用服务端内容修订号，覆盖同毫秒续跑、状态与嵌套变更。若协议成本高则做可短路的结构比较。 | 同内容重连复用行，单字段变化立即显示，比较过程无整行双序列化。 |
| **G05**<br>P1 · 条件 | 非活跃会话按 8 个计数淘汰，快照保留更早页，单个超长会话可以一直增长。<br>[conversationProjectionStore.ts:37](../../../ui/src/conversation/data/conversationProjectionStore.ts#L37) [conversationProjectionStore.ts:779](../../../ui/src/conversation/data/conversationProjectionStore.ts#L779) [conversationProjectionStore.ts:1084](../../../ui/src/conversation/data/conversationProjectionStore.ts#L1084) | 按页记录估算重量、锚点和游标，先淘汰非活跃大页，活动会话远端历史在可准确回取后再释放。 | 连续翻页和切换 50 次，堆稳定，滚回原位置无跳动或重复。 |
| **G06**<br>P1 · 源码 | 所有订阅方都读整份 optimistic，存在待确认命令时对账遍历会话行。<br>[useConversationProjection.ts:78](../../../ui/src/conversation/data/useConversationProjection.ts#L78) [optimisticCommands.ts:43](../../../ui/src/conversation/data/optimisticCommands.ts#L43) [optimisticCommands.ts:50](../../../ui/src/conversation/data/optimisticCommands.ts#L50) | 按 session 分片订阅，维护 commandId、requestId 到确认信息的索引，快照时重建。 | A 会话发送不触发 B 会话相关组件提交，刷新、失败、重试无双气泡。 |
| **G07**<br>P1 · 源码 | ChatView 每次轮数组变化重新生成全部包装对象，又为判断占位收集所有 turnId。<br>[ChatView/index.tsx:1993](../../../ui/src/components/ChatView/index.tsx#L1993) [ChatView/index.tsx:2030](../../../ui/src/components/ChatView/index.tsx#L2030) | 直接把稳定 unit 交给虚拟列表，回放仅替换对应轮；占位判断复用轮次索引。 | 长对话输入尾帧时历史包装对象创建数为零，回放与排队占位正确。 |
| **G08**<br>P0 · 源码 | 终答每次变更都可能重新过滤同轮全部过程行，重建分段和展示块。<br>[ConversationTurnView.tsx:390](../../../ui/src/conversation/render/ConversationTurnView.tsx#L390) [ConversationTurnView.tsx:398](../../../ui/src/conversation/render/ConversationTurnView.tsx#L398) | 把终答、过程和工作段分成独立修订，正文追加复用已有过程块，工具更新只重算受影响分组。 | 一轮 1000 条工具记录持续输出回答，过程分组函数不随正文帧执行。 |
| **G09**<br>P1 · 源码 | 工具组标题重复构造名称集合；过程摘要分别遍历思考和工具行。<br>[ConversationTurnView.tsx:618](../../../ui/src/conversation/render/ConversationTurnView.tsx#L618) [ConversationTurnView.tsx:724](../../../ui/src/conversation/render/ConversationTurnView.tsx#L724) | 一次归约得到唯一名称、失败数、思考时长和工具数，按块版本复用；能直接使用轮头字段的先验证口径。 | 长轮折叠与展开的摘要逐项相同，纯正文帧无历史统计遍历。 |
| **G10**<br>P1 · 条件 | 浏览器待应用队列按 240 条限流，溢出重连；帧重量与条数无固定比例。<br>[sessionConnection.ts:81](../../../ui/src/conversation/data/sessionConnection.ts#L81) [sessionConnection.ts:468](../../../ui/src/conversation/data/sessionConnection.ts#L468) | 加入字节及帧时间预算，合并连续同字段追加，使用受限时间片追赶。保留序号检查、终态立即提交和明确缺口恢复。 | 模拟隐藏页恢复、低端 CPU、超大工具帧，重连次数和最大积压字节可控。 |
| **G11**<br>P1 · 源码 | 多标签页 leader 发送快照时带上全部已加载 sortedRows，经 BroadcastChannel 结构化克隆。<br>[sessionConnection.ts:755](../../../ui/src/conversation/data/sessionConnection.ts#L755) [streamLeader.ts:132](../../../ui/src/conversation/data/streamLeader.ts#L132) | 跟随者带上窗口与水位，只发所需完整轮或连续差量，保留缺口重拉和接任逻辑。 | leader 已翻 100 页再开 5 个标签，传输字节由请求窗口决定，切主无漏帧。 |
| **G12**<br>P1 · 源码 | 回放每个 delta 复制整份 rowsById、有序数组和版本表，一个时钟周期可处理多条事件。<br>[replayProjection.ts:45](../../../ui/src/conversation/replay/replayProjection.ts#L45) [useTurnReplay.ts:81](../../../ui/src/conversation/replay/useTurnReplay.ts#L81) | 用同会话批次可变工作区依次应用，一次发布不可变结果，复用实时行更新语义，快照为批次屏障。 | 8 倍速回放和单步逐帧最终一致，每个会话每 tick 最多一次全量准备。 |
| **G13**<br>P1 · 源码 | 回放视图传入 revisions 但未传轮次缓存，增量分支要求两者同时存在。<br>[replayProjection.ts:108](../../../ui/src/conversation/replay/replayProjection.ts#L108) [buildTurnRenderUnits.ts:259](../../../ui/src/conversation/render/buildTurnRenderUnits.ts#L259) | 每次回放实例独立维护轮缓存，替换快照、跳转和关闭时清除失效版本。 | 子会话和主会话同 turnId 不串数据，未变轮复用，关闭后内存释放。 |
| **G14**<br>P1 · 源码 | 拖动进度条会从第 0 个事件重新播放至目标。<br>[useTurnReplay.ts:375](../../../ui/src/conversation/replay/useTurnReplay.ts#L375) [useTurnReplay.ts:382](../../../ui/src/conversation/replay/useTurnReplay.ts#L382) | 按事件密度记录有限快照检查点，向前短跳沿当前状态推进，后退从最近检查点恢复。 | 十万事件随机跳转 100 次，逐点和全量重放对齐，报告 P95 及检查点占用。 |
| **G15**<br>P2 · 条件 | 独立会话面板直接 map 所有轮，长子任务展开时 DOM 可能增加。<br>[SessionPane.tsx:131](../../../ui/src/conversation/SessionPane.tsx#L131) [ConversationTimeline.tsx:61](../../../ui/src/conversation/render/ConversationTimeline.tsx#L61) | 先确认该入口实际轮数与渲染成本，达到阈值再复用主列表的动态测高与锚点保持。 | 长子会话滚动挂载量受窗口约束，展开、键盘定位、回到尾部正常。 |
| **G16**<br>P2 · 源码 | 断线秒钟和等待审批时钟更新位于 ChatView 顶层。<br>[ChatView/index.tsx:918](../../../ui/src/components/ChatView/index.tsx#L918) [ChatView/index.tsx:2173](../../../ui/src/components/ChatView/index.tsx#L2173) | 将计时订阅下沉到显示时间的组件，时间使用真实时间差，后台恢复时校正。 | 仅计时变化不触发主列表提交，审批不被打断，倒计时准确。 |
| **G17**<br>P1 · 条件 | 树弹窗和目录树各有活动期 4 秒刷新，并订阅即时事件。<br>[AgentTreeDialog.tsx:114](../../../ui/src/pages/Home/AgentTreeDialog.tsx#L114) [SubAgentDirectoryPanel.tsx:269](../../../ui/src/components/Dialogue/SubAgentDirectoryPanel.tsx#L269) | 按会话共用在途查询和可见订阅计数，事件合并为一次刷新，隐藏暂停，恢复时校准。 | 两个入口同时可见且网络慢于周期，同一会话最多一个在途查询，全部结束后停止。 |
| **G18**<br>P2 · 源码 | 浏览器配对中每秒、其他状态每 5 秒取状态，定时器不等待上次完成。<br>[BrowserRelayChip.tsx:49](../../../ui/src/components/GeneralInput/BrowserRelayChip.tsx#L49) [BrowserRelayChip.tsx:123](../../../ui/src/components/GeneralInput/BrowserRelayChip.tsx#L123) | 上次完成后再定时，隐藏暂停，使用连接变化事件提前刷新，故障退避。 | 模拟 8 秒延迟与标签切换，最多一个在途请求，旧响应不能反转状态。 |
| **G19**<br>P1 · 条件 | 侧栏收到跨页索引变化后刷新最近列表，有搜索时再调搜索。已有防抖与在途保护。<br>[useRecentSessions.ts:390](../../../ui/src/pages/Home/useRecentSessions.ts#L390) [useRecentSessions.ts:405](../../../ui/src/pages/Home/useRecentSessions.ts#L405) | 按变更会话与字段失效，纯状态变化更新局部；影响排序及搜索命中时才重取对应页。 | 10 个标签并发完成 20 个任务，对比列表和搜索请求数，排序及搜索结果准确。 |
| **G20**<br>P1 · 源码 | 目录和预览各自探测 Home 版本，变化后目录会刷新根与已展开层。<br>[useWorkspaceFilePreviewProbe.ts:40](../../../ui/src/components/ActionView/useWorkspaceFilePreviewProbe.ts#L40) [useWorkspaceDirectoryBrowser.ts:420](../../../ui/src/components/ActionView/useWorkspaceDirectoryBrowser.ts#L420) [useWorkspaceDirectoryBrowser.ts:464](../../../ui/src/components/ActionView/useWorkspaceDirectoryBrowser.ts#L464) | 同一权限域共享版本探针，完成后再调度；按变更路径只刷新受影响层，日志断档才全量校正。 | 同时开目录和预览，稳定期每周期最多一次探测，单文件变化不重读无关层。 |

## H　富内容渲染、办公预览与前端资源

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **H01**<br>P1 · 源码 | 流式消息出现 cute-ui 围栏后，内容变化会重新匹配全文行。<br>[CuteUiMarkdown.tsx:599](../../../ui/src/components/cuteui/CuteUiMarkdown.tsx#L599) [fence.ts:100](../../../ui/src/lib/cuteui/fence.ts#L100) | 复用已结束段，保留未闭合围栏起点和末行解析状态，非追加改写从首个变化位置重新解析。 | 长文夹多个块逐字符回放，分段等同完整解析，半截围栏无闪烁。 |
| **H02**<br>P1 · 源码 | 编译调度对最新源码正则匹配全部闭合标记，Worker 每次接收请求。<br>[compile-client.ts:39](../../../ui/src/lib/cuteui/compile-client.ts#L39) [compile-client.ts:152](../../../ui/src/lib/cuteui/compile-client.ts#L152) [compile-client.ts:369](../../../ui/src/lib/cuteui/compile-client.ts#L369) | 按追加量维护闭合计数，保持现有合并等待者机制，若消息复制占比高再传版本化尾段。 | 200 KiB 块小片追加，调度时间随新增内容变化，最终编译和修复诊断一致。 |
| **H03**<br>P1 · 源码 | CuteUI 查询、定时器和查询结果使用 stringify 比较，部分签名又 parse 回对象。<br>[CuteUiBlock.tsx:188](../../../ui/src/components/cuteui/CuteUiBlock.tsx#L188) [CuteUiBlock.tsx:339](../../../ui/src/components/cuteui/CuteUiBlock.tsx#L339) [CuteUiBlock.tsx:364](../../../ui/src/components/cuteui/CuteUiBlock.tsx#L364) [CuteUiBlock.tsx:395](../../../ui/src/components/cuteui/CuteUiBlock.tsx#L395) | 在状态写入点生成稳定版本与只读值，按 key 更新结果，避免渲染时反复编码。 | 大 JSON 卡片无变化重渲染时序列化次数为零，真实更新只触发一次应用。 |
| **H04**<br>P2 · 条件 | 每个已完成块最多 8 个定时器，最小间隔 250 ms，已有隐藏页暂停。<br>[CuteUiBlock.tsx:400](../../../ui/src/components/cuteui/CuteUiBlock.tsx#L400) [CuteUiBlock.tsx:417](../../../ui/src/components/cuteui/CuteUiBlock.tsx#L417) | 仅对展示性刷新共享最近到期调度，离屏降低刷新频率，业务计时按真实时间追赶。 | 几十个块滚离视口，记录唤醒次数、后台 CPU 和恢复后数值。 |
| **H05**<br>P2 · 源码 | 入口全局加载聊天、地图和旧组件样式，8 秒后空闲预热编译器和沙箱。<br>[main.tsx:7](../../../ui/src/main.tsx#L7) [main.tsx:33](../../../ui/src/main.tsx#L33) | 对登录、热点、聊天拆首屏资源瀑布；专属样式随对应路由加载，预热依据可见性、使用意图、网络和内存。 | 非聊天深链无需下载聊天专用资源，首个 CuteUI 可用时间、布局偏移和主题切换不回退。 |
| **H06**<br>P0 · 源码 | CSV 先完整读文本，同线程转工作簿并重写为 XLSX 给查看器，查看器 Worker 因构建问题被关闭。<br>[TableRenderer.tsx:110](../../../ui/src/components/ActionPanel/TableRenderer.tsx#L110) [TableRenderer.tsx:116](../../../ui/src/components/ActionPanel/TableRenderer.tsx#L116) [TableRenderer.tsx:218](../../../ui/src/components/ActionPanel/TableRenderer.tsx#L218) | 修正打包后的 Worker URL，CSV 解析和转换移入自有 Worker，转移 ArrayBuffer 所有权。验证直接消费分页表格数据能否去掉中间格式。 | 在生产构建打开接近上限的 CSV 和 Excel，交互可响应、编码和单元格相同，Worker 无加载错误。 |
| **H07**<br>P1 · 源码 | Word 先完整取 buffer，renderAsync 无取消，快速切换时旧工作可能继续。<br>[WordRenderer.tsx:180](../../../ui/src/components/ActionPanel/WordRenderer.tsx#L180) [WordRenderer.tsx:225](../../../ui/src/components/ActionPanel/WordRenderer.tsx#L225) [WordRenderer.tsx:353](../../../ui/src/components/ActionPanel/WordRenderer.tsx#L353) | 请求可取消、解析队列只保留最新待处理项；将可拆的解包解析移至 Worker，DOM 分批挂载，销毁离屏旧容器。 | 快速切换十份文档，最终只保留最后一份，堆可回落，字体与分页正确。 |
| **H08**<br>P2 · 条件 | PPTX 下载完整数组缓冲区后才能交给解析器。<br>[PptxRenderer.tsx:787](../../../ui/src/components/ActionPanel/PptxRenderer.tsx#L787) | 分别测下载、解压、布局和图片解码，先显示首张所需资源，再按当前页邻域加载。验证库是否暴露按页能力。 | 百页图片型演示统计首张可见时间和峰值，跳页、缩放和清理正确。 |
| **H09**<br>P1 · 源码 | 图片输入转 Data URL，蒙版导出同步 toDataURL，在主线程产生大字符串。<br>[WorkspaceImageGeneration/utils.ts:161](../../../ui/src/pages/WorkspaceImageGeneration/utils.ts#L161) [useImageEditor.ts:342](../../../ui/src/pages/WorkspaceImageGeneration/useImageEditor.ts#L342) | 预览用可回收对象 URL，导出用 toBlob 或 OffscreenCanvas，边界需要 Base64 时仅编码一次。 | 多张 4K 图连续编辑，主线程长任务下降，图片和蒙版尺寸、透明通道一致。 |
| **H10**<br>P2 · 源码 | 大画布抽样逐行 getImageData，可能多次触发 GPU 回读。<br>[WorkspaceImageGeneration/utils.ts:210](../../../ui/src/pages/WorkspaceImageGeneration/utils.ts#L210) | 绘制与擦除时维护受影响区域，必要时分块一次读取验证，避免漏掉细笔。 | 测试细线、清空、撤销、全透明蒙版，核对回读次数及提交耗时。 |
| **H11**<br>P2 · 条件 | 普通 Markdown 已缓存块和元素，超长单块或未闭合代码块仍可能反复解析变化块。<br>[MarkdownRenderer.tsx:205](../../../ui/src/components/ActionPanel/MarkdownRenderer.tsx#L205) [MarkdownRenderer.tsx:377](../../../ui/src/components/ActionPanel/MarkdownRenderer.tsx#L377) [MarkdownRenderer.tsx:406](../../../ui/src/components/ActionPanel/MarkdownRenderer.tsx#L406) | 单独测长围栏和长表格，稳定前缀复用，活动块按可见范围更新，闭合时再做完整高亮。 | 相同字数的单块与多块分别追踪长任务，最终复制文本、公式、链接与渲染结果一致。 |

## I　热点生产、索引、检索与公开阅读页

热点有独立数据源。是否与 Agent 争用同一 MySQL、宿主 CPU、模型网关或 Python 服务取决于部署，分别跑单业务和混合负载。

| 编号 | 问题与源码 | 解决方案 | 该项验收 |
|---|---|---|---|
| **I01**<br>P0 · 源码 | 成员向量查询先按时间加载最近 65 天的文章向量，再在 Java 按需要的 ID 过滤，SQL 返回 vec_i8。<br>[HotspotGroupingService:1735](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L1735) [HotspotEventRepositoryAdapter:65](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/HotspotEventRepositoryAdapter.java#L65) | 新增按目标 ref_id 分批取候选的方法，在库内限制 kind 和时间，保留现有模型匹配、空值、版本选择与解码规则。 | 固定 5 个成员扩大历史数量，JDBC 回传向量仅来自目标 ID，选出的向量逐个一致。 |
| **I02**<br>P0 · 源码 | 刷新编辑索引逐事实查成员，随后逐成员查文章和发布记录。<br>[ActiveEditorialIndex:180](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/ActiveEditorialIndex.java#L180) [ActiveEditorialIndex:233](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/ActiveEditorialIndex.java#L233) [ActiveEditorialIndex:245](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/ActiveEditorialIndex.java#L245) [ActiveEditorialIndex:255](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/ActiveEditorialIndex.java#L255) | 按事实分批拿关系，按唯一 articleId 批查所需字段，在块内组装；逐一比对撤稿、回填、来源和时间过滤。 | 千事实万成员，SQL 次数随批数增长，索引内容和候选分数一致。 |
| **I03**<br>P1 · 源码 | 刷新索引又逐故事调用 listFactIdsByStory。<br>[ActiveEditorialIndex:187](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/ActiveEditorialIndex.java#L187) | 批量取 story 到 fact 的关系，按原约定整理成员顺序后选核心。 | 故事翻十倍时查询按批次增长，相同分数的核心选择稳定。 |
| **I04**<br>P0 · 条件 | ensureFresh 与 refresh 同步执行，过期时在锁内加载三类向量、事实及故事。<br>[ActiveEditorialIndex:174](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/ActiveEditorialIndex.java#L174) [ActiveEditorialIndex:224](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/events/ActiveEditorialIndex.java#L224) | 新代数据在锁外构建后一次交换，按版本合并刷新期间写入。首建单飞，撤稿与权限变化同步失效，严格新鲜度请求等对应版本。 | 刷新时混合写读，监控锁等待、峰值堆与版本延迟，无半更新或已撤稿内容回流。 |
| **I05**<br>P1 · 源码 | 事实召回按输入重新遍历活动事实和签名，临时构造词项映射。<br>[HotspotGroupingService:1980](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L1980) [HotspotGroupingService:2033](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L2033) | 在现有活动索引维护词项、实体、产物到候选 ID 映射，增删同步，保留原有低候选量时的扩大搜索规则。 | 用真实脱敏样本逐条核对候选集及分数，记录每篇实际比较数。 |
| **I06**<br>P1 · 源码 | 事实和故事候选均先完整排序再取少量结果。<br>[HotspotGroupingService:2041](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L2041) [HotspotGroupingService:2072](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L2072) | 比较候选规模，规模大时用固定容量 Top-K 堆，完全复用原比较器和稳定平局规则。 | 随机向量及同分样本返回相同 ID 顺序，报告 K 为 8、16、24 的 CPU。 |
| **I07**<br>P1 · 源码 | 变更分组后逐成员更新发布记录，判定 primary 时读取全部关系。<br>[HotspotGroupingService:1440](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L1440) [HotspotGroupingService:1449](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L1449) | 集合式条件更新，primary 判定用 EXISTS；同事务维护统计和缓存失效，验证竞态。 | 大故事合并查询次数有界，人工修正、撤稿、首发标记准确。 |
| **I08**<br>P1 · 源码 | 归组分支向支持列表的 embed 接口只传单文本。<br>[HotspotGroupingService:1585](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L1585) | 对同模型同维度待处理文章按 token 微批，按内容版本去重，限制最长等待，计费和重试按条对账。 | 突发 100 篇比较上游请求量、成本和 P95，单篇不被长批阻塞。 |
| **I09**<br>P1 · 条件 | 信号仲裁已合批，但请求线程最长等待 60 秒，低流量还承担 120 ms 窗口。<br>[HotspotGroupingService:750](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L750) [HotspotGroupingService:764](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotGroupingService.java#L764) | 记录批填充率和排队，按积压自适应收窗。若占满 worker，改为可恢复的分阶段任务，超时忽略晚到提交。 | 突发和稀疏流量分别测吞吐与单篇完成时间，无重复仲裁计费。 |
| **I10**<br>P1 · 源码 | 关联故事重建按首次出现的 ID 查故事，清空关系后逐对双向写。<br>[HotspotRelatedStoryService:112](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotRelatedStoryService.java#L112) [HotspotRelatedStoryService:130](../../../Cute-agent-case/src/main/java/org/wwz/ai/application/hotspot/events/HotspotRelatedStoryService.java#L130) | 预取候选故事，计算新旧边差集，分批写入并原子发布，保留双向一致性。 | 重复跑同一数据无多余写入，注入失败仍能读到完整一版。 |
| **I11**<br>P2 · 条件 | 热点搜索按相关度排序并 OFFSET，精确 count 另走全文匹配。<br>[HotspotSearchRepository:54](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/search/HotspotSearchRepository.java#L54) [HotspotSearchRepository:65](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/search/HotspotSearchRepository.java#L65) [HotspotSearchRepository:146](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/search/HotspotSearchRepository.java#L146) | 先看接口是否同时调用，必要时按查询和索引版本缓存精确总数；深页复用有序候选 ID 或稳定分数游标。 | 宽泛词第 1、50 页测排序、回表、计数耗时，撤稿立即失效，排名不乱。 |
| **I12**<br>P1 · 源码 | 预渲染使用一个 Page 顺序导航，每页等待 NETWORKIDLE，慢页面累加。<br>[HotspotPrerenderService:70](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/prerender/HotspotPrerenderService.java#L70) [HotspotPrerenderService:78](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/prerender/HotspotPrerenderService.java#L78) | 采用内容和元信息就绪信号，按数据版本跳过无变化页面；需要并行时按 Playwright 线程归属隔离，限制内存。 | 混合慢请求下统计页面每分钟、正文完整度、标题与 canonical 准确率。 |
| **I13**<br>P2 · 源码 | 图片代理缓存命中也读取整个文件到堆。<br>[ImageProxyService:380](../../../Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/hotspot/media/ImageProxyService.java#L380) | 命中路径使用文件流或受授权的内部文件响应，保留 TTL、签名校验和错误语义，避免清理与读竞争。 | 百并发命中测分配与吞吐，过期及撤销访问仍受限。 |
| **I14**<br>P1 · 源码 | 已读操作线性查找、复制数组并同步写完整 JSON 到 localStorage。<br>[readingStore.ts:73](../../../ui/src/pages/Hotspot/Public/readingStore.ts#L73) [readingStore.ts:303](../../../ui/src/pages/Hotspot/Public/readingStore.ts#L303) | 内存用 ID 索引，按条异步写 IndexedDB，首次迁移校验既有已读和收藏，清空和跨标签更新有明确顺序。 | 一万条历史连续标记，主线程无整表序列化，刷新及清除一致。 |
| **I15**<br>P1 · 源码 | 首页重建已读与收藏 Set，触发可见项过滤、按天分组；继续加载还会重建去重集合。<br>[Home/index.tsx:152](../../../ui/src/pages/Hotspot/Public/Home/index.tsx#L152) [Home/index.tsx:254](../../../ui/src/pages/Hotspot/Public/Home/index.tsx#L254) [Home/index.tsx:296](../../../ui/src/pages/Hotspot/Public/Home/index.tsx#L296) | 维护稳定集合和增量分页索引，按卡片订阅状态，未读筛选仅调整受影响日期组。 | 翻 30 页再收藏一条，其他日期组引用稳定，重复卡片和未读子条目正确。 |
| **I16**<br>P2 · 条件 | 展开的日期组直接遍历卡片生成列表，长时间阅读可能累积 DOM。<br>[Home/index.tsx:359](../../../ui/src/pages/Hotspot/Public/Home/index.tsx#L359) | 先量实际挂载量，按日期组采用 content-visibility 和尺寸占位；仍超预算时复用现有虚拟化库并保留页面查找与返回锚点。 | 长滚动测节点数、图片解码、帧时间和返回位置，公开首屏及预渲染仍可读。 |

## 值得立项的架构重构

以下方案按测量结果启动。建议先做第一、第二项的最小版本。其余方案各自有触发条件，立项时用清单中的对应 ID 验收，避免重复排期。

### 1. 按可见内容读取会话

**对应 A01–A13、B11、G01–G05。** 优先缩窄 MyBatis 查询，复用现有 TimelineItem 目录和行投影语义。先从已结束轮选取终答、轮头、必要状态和关联键，子 Agent 详情、思考和工具正文随展开加载。复杂轮若仍需大量重建，再设计可重建的只读轮摘要，内容事实继续由 Execution Ledger 提供。

- **数据契约**。按 sessionId、turnId、投影版本和来源修订号定位，保留 rowId、orderKey、工作段、终态原因、附件引用、工具统计和审批信息。摘要只存可从账本推导的必要数据，禁止把工作记忆当展示源。处理同一个 requestId 的晚到更新、撤回、续跑和旧数据缺少 turnId 的情况。
- **写入与恢复**。先做请求内投影，验证 A01 的裁剪收益。只有冷构建仍占切换 P95 的三成以上时，才引入可重建的物化摘要。按账本提交版本更新或失效，缺失时由同一投影器从事实重建。回填按游标限速并记录进度，旧版本不得覆盖新版本。
- **投入代价**。物化增加写放大、存储和一致性成本。若缩窄查询已达标，停在该版本。对 1000 组包含 HITL、后台唤醒、子任务和撤回的历史离线比对，抽检字段差异为零后一次切换消费者，清除重复装配逻辑。

### 2. 把实时投影和网络发送从执行线程移开

**对应 B01–B15、G10–G11。** 建议以 Java 21 的有界执行器和每个活跃会话一个串行写入者为起点，沿用现有 HTTP 与 SSE。流程为执行事件提交 → 会话有序处理 → 生成带水位的不可变输出 → 独立连接排空。它能分别控制构建慢、连接慢和单会话帧过密三类等待。

- 同会话只在一个位置决定顺序和合并边界。普通连续文本可合并，审批、停止、工具终态、轮次切换和带副作用的通知必须形成屏障。写入顺序、事件序号和展示序号保持各自定义。
- 队列同时限制帧数、字节和最老等待时间。慢消费者先丢弃可由快照完全覆盖的冗余展示增量，按水位恢复；只存在于运行内存的内容必须来自可重放缓冲或等价快照。无法可靠重建时对生产端施加背压并上报。处理初始化期间新帧、取消与重建竞态。
- **取舍**。多一层排队可能增加低负载首字等待，首片与终态立即调度。若压测表明 Servlet 慢写消耗占主导且虚拟线程仍受限，再评估独立异步流网关。多节点部署先确定会话归属和跨节点恢复，持久消息系统需有跨进程可靠投递需求和容量证据才引入。

### 3. 让模型上下文以不可变前缀加增量推进

**对应 C01–C09、C17。** 按作用域持有已确认消息段、尾段、工具描述版本及最近一次 provider 基线。工具配置变化、模型变化、压缩、编辑、撤回、分叉和恢复都形成明确版本边界。计数、观测及压缩共用同一份估算结果。重新发送给模型时保留供应商要求的完整输入和前缀顺序。

- 先将全量估算保留为离线测试判定器，对随机追加、覆盖、压缩和换工具序列做差分。再把步进落库改成小事务，事务成功才推进已确认位置。读缓存只接受相同身份、作用域和版本，重启从持久化消息恢复。
- 只有工具描述确实显著占输入 token 且存在大量未用工具时，再比较按需加载已授权工具目录与当前暴露策略。保留必备工具、既有 MCP 可发现性和同一 run 内稳定顺序。使用任务成功率、首轮选工具正确率、总轮数、缓存命中和每成功任务费用联合判断。节省输入却增加调用轮次时撤销该实验。

### 4. 给交互任务、后台工作和各外部服务统一分配容量

**对应 C12–C18、E01–E05、E23、F01–F12。** 把准入放在真实消耗资源的位置。每个根任务持有剩余时间、请求次数、可同时运行的子任务数量和可用模型预算。分别为模型供应商、MCP 服务、沙箱和数据库设置并发上限。等待远端时释放无关资源，父任务等待子任务时避免占用子任务必需的同一许可。

- 容量初值由实测到达速率乘平均占用时间估算，再以突发测试、限流反馈和容量拐点校准。交互、后台、结算、取消使用独立保留额度。监测每个队列的最老年龄、超时、拒绝和任务完成率。
- 单实例沿用本地许可和现有执行器。多实例先用网关可验证的总配额或静态分配；只有负载明显不均才评估租约式分配，设计过期、节点失联与回收。调度公平性用一个大任务和 50 个小任务混跑验收。
- 若热点生产、重型文档或向量入库对在线 P95 有可复现影响，优先将这些 worker 以独立进程和资源限额部署。对比进程间传输、内存副本、运维成本后再决定是否独立服务化。沙箱有单进程角色约束，按用户路由到明确的所有者。[server.py:165](../../../cute-tool/server.py#L165)

### 5. 让工作区围绕版本、批处理和字节流工作

**对应 E09–E20、G20、H06–H10。** Home 服务统一管理目录版本、行偏移与变更清单。Java 侧批量提交预期版本和幂等键，成功项返回可登记的文件身份。UI 与沙箱依据变更游标取受影响路径，大文件使用流式传输，避免重复中转成 JSON 字符串。

- 目录和行索引由文件版本派生，可随时丢弃重建。先实现单机索引、批量读取、可取消写入和变更合并。跨服务部分完成按每项幂等键补登记，已成功部分不能重做副作用。跨越变更保留窗口时做一致性核验。
- 若 E18 证实写锁持续饱和，先按 owner 分库或分区调度。需要多节点同时写入同一工作区时，再评估 MySQL 元数据与对象存储承载不可变文件版本，本地 SSD 保存热数据。对象存储缺少本地文件系统的重命名和随机写语义，先验证脚本、预览、同步和沙箱行为。与仓库已有[共享工作区提案](../../rfcs/0006-shared-sandbox-workspace.md)及[分层工作区提案](../../rfcs/0007-layered-workspace-and-sandbox-architecture.md)对齐。

### 6. 前端改成按轮订阅、按块渲染

**对应 G01–G16、H01–H11。** Zustand 外层保存轮顺序和连接状态，每轮独立发布行块与修订号，虚拟列表订阅顺序和高度，行组件按 ID 订阅内容。维护变化位置和稳定引用，批次提交完成后才通知 React。离线回放沿用同一纯更新算法，拥有独立实例和时间轴。

- 先交付 G01、G02、G08。再拆回放工作区与索引。主线程负责交互和 DOM，文档解包、表格转换、大型解析经实测超过帧预算后迁至 Worker。跨线程传字节缓冲或最小补丁，禁止每帧拷贝整会话。
- 成本是索引一致性和 Worker 通信。用全量离线结果对照随机快照、增量、补页、断序与续跑；测点击展开、复制、人工审批、滚动锚定、会话切换与后台恢复。保留现有成熟渲染库、动态测高和交互风格。

### 7. 热点生产改为批量取数与版本化索引

**对应 I01–I13。** 第一阶段在 MySQL 内按 ID 精确取向量、批取成员关系和元数据。第二阶段建立按版本发布的只读候选索引，刷新仅处理变化文章、事实、故事及撤稿事件，低峰用全量结果核验。将刷新工作与在线查询的资源分开核算。

- 只有精确召回在目标规模仍超预算，才对现有 Qdrant 试验近似召回加原规则精排。用历史编辑结果和精确算法比较漏召回、错误合并、撤稿可见性及总成本。领域要求严格等价时继续使用精确集合索引。保留现有人工修正优先级。
- 会话全文搜索独立评估 MySQL ngram 与外部倒排检索。索引必须支持用户过滤、删除、可见性、中文短词及工具 JSON 查询，最终权限以业务库为准。外部索引延迟超过业务容忍度时不切换。

## 实施验收与回退

1. **先复现。** 记录任务 ID、提交号、入口、运行参数、样本和指标。先补能稳定复现的基准或回归用例。依据仓库 [开发规范](../../../CLAUDE.md)、[请求链路](../../architecture/request-flow.md)、[时间线契约](../../architecture/timeline-render-contract.md) 和 [文件预览契约](../../reference/frontend-file-preview-contract.md) 复核边界。保留 trigger → case → domain 与基础设施适配方向。
2. **先守住正确性。** 账本为执行内容唯一事实源，工作记忆服务于下轮模型。终态、审批、输入领取、子任务通知、引用和权限不因优化丢失。停止通过既有取消与独立结算机制，禁止直接中断 Agent 逻辑线程。所有缓存均需有归属、容量、失效、冷启动与故障恢复验证。
3. **逐批验证。** 先跑对应模块测试，再走真实登录态下发送、看首字、并发工具、手动停止、审批后继续、刷新重连、切换、展开子会话、查看产物和复盘。补测两个用户、多个标签、故障重试与重启。对表和协议变更同步测试数据、契约、消费者及项目文档。
4. **控制变更范围。** 先用离线录制样本差分，生产切换保留一个权威写源、一条正式读取路径。按发布批次比较相同流量段。发现内容差异、权限异常、重复副作用或丢事件立即停止放量。核心指标连续两个稳定窗口恶化超过 5% 则恢复上一可部署版本，调查原因。
5. **回退可执行。** 查询或算法改动按包回退；派生缓存清空重建；涉及数据格式的先在副本演练导出、校验、恢复与增量补齐，确认旧版能读回数据再切换。新旧结果对照只在测试环境运行。验收后清除被替代的实现，修订对应 docs 和测试地图。

### 已有测试入口示例

以下是接手实施时可运行的命令，按变更范围选择。Java 用例分散在多个模块，命令从仓库根目录执行。Python 测试先进入 cute-tool。前端还需验证生产打包，尤其是 Worker 和懒加载路径。

```powershell
mvn -pl Cute-agent-case -am test '-DskipTests=false' '-Dtest=SessionProjectionTest,SessionProjectionServiceTest' '-Dsurefire.failIfNoSpecifiedTests=false'
mvn -pl Cute-agent-app -am test '-DskipTests=false' '-Dtest=TokenCounterTest,WorkingMemoryCompactorTest,SessionWorkingMemoryIncrementalAppendTest,McpRegistryRefreshTest' '-Dsurefire.failIfNoSpecifiedTests=false'
pnpm --dir ui exec vitest run src/conversation/data/conversationProjectionStore.test.ts src/conversation/data/sessionConnection.test.ts src/conversation/render/buildTurnRenderUnits.test.ts src/entry-cold-load.test.ts
pnpm --dir ui run build
pnpm --dir ui run cuteui:bench
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/check-docs.ps1
```

```powershell
Set-Location cute-tool
uv run pytest tests/test_home_transfer.py tests/test_e2b_home_reconcile.py tests/test_mrag_image_retriever.py
```

核对 Surefire 与 Vitest 的实际执行数量，不能把零用例当通过。项目已有测试用于保护语义，性能结论依赖同样本前后对照。

### 每个 Agent 的交付记录

| 项目 | 应填写内容 |
|---|---|
| 范围 | 清单 ID、改动文件、基线与实施提交、是否涉及协议或迁移 |
| 复现 | 数据量、并发、硬件、模型、入口、命令、冷或热、重复次数 |
| 结果 | 修改前后 P50 / P95 / P99、成功率、资源、费用、样本数与波动 |
| 正确性 | 回归用例、真实操作路径、故障注入、数据核对与已知局限 |
| 决策 | 保留、回退或关闭的依据，剩余工作、回退步骤与同步文档 |
