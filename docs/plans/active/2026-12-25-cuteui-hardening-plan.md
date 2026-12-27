# Cute UI JS 链路加固修复计划

> 日期：2026-12-25
> 状态：已实施（阶段 A-C、D-1/D-2、renderNode 收敛、编译 Worker 兜底；Windows 输入法真实人工确认待做）
> 关系：`2026-12-24-cuteui-js-runtime-plan.md`、`2026-12-25-cuteui-item-events-and-contract-plan.md` 的后续加固计划。只改 `cuteui` JS 链路，不动旧 OpenUI 链路。

---

## 0. 已确认结论

1. 未知 props（`className`、`style`、拼错的可选字段）应静默丢弃，不报诊断、不进入修复；`className` 编译期拦截已按推荐方案 A 移除。
2. 只有会影响界面渲染或交互的错误（编译错误、运行时异常、未知组件、必填缺失、类型/枚举不合法、children 数量不匹配）才走诊断 → Autofix。
3. 旧的“渲染后自动提交一律拒绝”是安全红线：任何没有真实用户手势触发的宿主动作都必须拒绝。
4. 修复不引入新协议字段；需要新增的内部状态与上限可以加。

---

## 1. 问题清单（已核对）

### P0-1 自动事件可绕过手势校验

| 项 | 内容 |
|---|---|
| 现象 | 模型写 `<Timer seconds={1} onChange={() => toAssistant('…')} />`，无人点击也会自动发消息 |
| 证据 | `ui/src/lib/cuteui/components/host.tsx:252` 在 `useEffect` 定时器里调用 `on('onChange', { seconds: next })`；`CuteUiBlock.tsx` 的 `runEvent` 给每个事件新生成 `gestureId`；`bridge.ts:57` 只检查 `gestureId` 非空 |
| 根因 | “宿主事件”与“真实用户手势”没有区分，`gestureId` 由宿主无条件生成，没有校验事件来源（`isTrusted`） |
| 影响 | 违反安全红线；被 prompt injection 引导时可自动刷消息、打开 URL |

### P0-2 沙箱 Worker 与快照不随块卸载回收

| 项 | 内容 |
|---|---|
| 现象 | 长会话里块被卸载后，Worker 槽位和 JSON 快照仍留在全局池 |
| 证据 | `ui/src/lib/cuteui/runtime/shared-pool.ts:8` 全页单例；`rg` 确认产品代码没有调用 `pool.drop` / `disposeAll`；`BlockRuntimePool.snapshots` 只写不删 |
| 根因 | 没有在组件卸载或消息卸载时做生命周期回收；活跃 Worker ≤6 但快照无上限 |
| 影响 | 长时间使用、滚动多轮问答后内存持续上涨，与“长会话不爆内存”的验收目标不符 |

### P1-1 `className` 策略自相矛盾

| 项 | 内容 |
|---|---|
| 现象 | 组件 props 里的 `className` 会被静默丢弃；但 JSX 上写 `className` 会整块编译失败并触发 Autofix |
| 证据 | `ui/src/lib/cuteui/completion.ts:329` 收集 `classNameAttributes`；`ui/src/lib/cuteui/banned.ts` 产出 `banned-api`；`ui/src/lib/cuteui/compile.ts` 一旦有 `banned-api` 就返回 `error`；`CuteAgent` 的 `prompt-resident.txt`、`repair-system.txt` 也写明会拦截 |
| 影响 | 与“直接丢弃、不修”的最新决定冲突；模型越习惯写 Tailwind，越容易触发不必要的修复 |

### P1-2 运行时池存在并发竞态

| 项 | 内容 |
|---|---|
| 现象 | `publish` 与 `dispatch` 几乎同时到达、或同时触发 LRU 逐出时，可能为同一块创建两个 Worker |
| 证据 | `ui/src/lib/cuteui/runtime/block-runtime.ts` 的 `BlockRuntimePool.ensure()` 在 `await snapshot / restore / load` 期间没有按块加锁或去重 |
| 影响 | Worker 泄漏、状态分叉、偶发恢复失败 |

### P1-3 修复超时后“正在自动修复…”可能卡住

| 项 | 内容 |
|---|---|
| 现象 | 45 秒总预算 abort 后，编译失败的块一直显示“界面有问题，正在自动修复…” |
| 证据 | `ui/src/components/cuteui/CuteUiMarkdown.tsx` 的 `run().finally` 只在 `!controller.signal.aborted` 时 `setRepairing(false)`；依赖数组此时不会变化 |
| 影响 | 用户看到永久“修复中”，实际已停止，属于误导状态 |

### P1-4 后端修复同步阻塞、无服务端超时与请求上限

| 项 | 内容 |
|---|---|
| 现象 | 前端 30 秒断开后，后端 `completionPort.complete` 仍在跑；`/repair`、`/repair/intents` 无请求体大小上限 |
| 证据 | `Cute-agent-domain/.../cuteui/CuteUiAutofixService.java` 同步调用模型；`Cute-agent-trigger/.../CuteUiRepairController.java` 直接解析 `Map`，`parseBlocks` / `parseDiagnostics` 不限制长度与条数 |
| 影响 | 线程与模型额度被拖住；大 payload 可造成额外开销 |

### P2-1 沙箱状态按树路径绑定，不按 `key`

| 项 | 内容 |
|---|---|
| 现象 | 列表重排或在头部插入一项后，DOM 节点由 React `key` 保住，但输入值会串到另一行 |
| 证据 | `ui/src/lib/cuteui/runtime/prelude.ts` 的 `serialize(node, path, depth)` 用 `getInstance(path)` 保存 hooks；`key` 只写入 `node.key` 给宿主 React |
| 影响 | 可排序列表、可插入列表的受控输入状态错位 |

### P2-2 常用扩展组件不在常驻提示词，复杂嵌套强依赖目录查询

| 项 | 内容 |
|---|---|
| 现象 | `Tabs`、`Form`、`Chart`、`BarChart` 等高频组件不在 15 个常驻核心组件里，模型漏调 `get_ui_components` 就会触发 `unknown-component` |
| 证据 | `ui/src/lib/cuteui/components/core.tsx` 的核心清单；`ui/src/generated/cuteui/prompt-resident.txt` 只列 15 个；`components-extended.txt` 才包含 `Tabs`/`Form`/`Chart` |
| 影响 | 嵌套排版这类演示对工具调用成功率敏感，体验不稳定 |

### P2-3 计划中的 UI 欺骗防护未实现

| 项 | 内容 |
|---|---|
| 现象 | 没有仿冒登录/支付类文案检测，没有界面来源标识；`toAssistant` 仅加“来自智能界面：”前缀 |
| 证据 | `ui/src/lib/cuteui`、`ui/src/components/cuteui` 中搜不到“支付/登录/密码/来源标识” |
| 影响 | 模型可以渲染仿冒口令/支付表单；界面文本回灌 Agent 时可能被当作指令 |

### P3 低优先与验证缺口

- `legacy-adapter.tsx` 的 `renderNode` 忽略参数、总返回全部 children；当前已适配组件多数只调 `renderNode(props.children)`，暂无实际影响，后续移植需逐组件核对。
- `useValue` 的 setter 值未变也写入 `sharedDirty`，造成多余跨块广播；被 `applyShared` 同步过的 key 会漏掉初始值冲突警告。
- 沙箱 `handlers` 表只增不减，旧 handler id 的闭包残留。
- 编译 Worker 初始化失败无主线程回退，所有块直接报“编译 Worker 异常”。
- 验收缺口：真实 Windows 输入法、`Map` 人工交互、后端启动后的 Autofix 端到端、3 轮重复模型评测、`cuteui:gallery --auto`（模型输出文件缺失）。

---

## 2. 目标与非目标

### 目标

- 自动事件不能触发宿主动作，`toAssistant` 等只响应真实用户手势。
- 块卸载、消息卸载后 Worker 与快照可回收，长会话内存有界。
- `className` 策略前后端一致；运行时池并发安全；修复超时状态正确；后端修复有超时和输入上限。
- 列表状态跟随 `key`；常用容器与图表进入常驻提示词；UI 欺骗防护落地。

### 非目标

- 不改视图树协议字段，不改旧 OpenUI 链路，不删除旧链路。
- 不做服务端编译、不引入 Node sidecar。
- 不做“完整前端沙箱安全审计”，只修本清单列出的问题。

---

## 3. 修复设计

### 3.1 手势校验（解决 P0-1）

思路：区分“用户手势”与“组件自动事件”，不能仅靠 `gestureId` 非空。

1. 在 `ViewTree` 的 `on(name, payload)` 链路里携带事件来源标记：宿主组件在 DOM 事件回调中调用 `on` 时，传入的 `event` 必须来自真实用户交互（优先读取原生事件 `isTrusted`）；组件在 `useEffect` / 定时器中调用 `on` 的事件标记为 `synthetic`。
2. `CuteUiBlock` 收到 `synthetic` 事件时仍派发到沙箱（Timer 的倒计时显示要即时更新），但把该次 dispatch 标记为“无手势”；`SandboxRender.actions` 在该次 dispatch 中不得执行：`dispatchCuteUiActions` 只接受带 `gestureId` 的调用，`synthetic` 路径不生成 `gestureId`。
3. `Timer` 组件保留倒计时显示（本地 `left` 状态），但其 `onChange` 事件不授予手势；若模型要在用户点击“开始/重置”时回灌，应在按钮点击回调里单独发事件，而不是依赖 `onChange`。
4. `bridge.dispatchCuteUiActions` 增加显式失败原因“缺少用户手势”，供界面诊断展示。

### 3.2 资源回收（解决 P0-2）

1. `MessageRuntime` 增加 `dispose()`：遍历 `controllers` 调 `pool.drop(blockId)`，清空 `listeners`、`shared`。
2. `CuteUiMarkdown` 在 `messageIdentity` 变化或组件卸载时调用 `runtime.dispose()`；`CuteUiBlock` 在卸载时确保自己的块已从池中移除（幂等）。
3. `BlockRuntimePool` 增加快照数量上限（如 32 条，LRU 淘汰），并在 `drop` 时清理快照。
4. 流式更新期间不能误回收：`dispose` 只在消息/块生命周期结束时调用，不在 `code` 变化时调用。

### 3.3 `className` 策略（解决 P1-1）

**已按推荐方案 A 实施：**

- **A. 按之前决定静默丢弃**：从 `banned.ts` / `completion.ts` 移除 `className` 拦截；`className` 作为未声明 prop 由 Zod strip 静默丢弃；同步删掉 `prompt-resident.txt`、`repair-system.txt` 里的“className 会被拦截”说法。
- **B. 保留拦截**：承认 `className` 属“会改变预期渲染但不生效”的错误，保留 `banned-api` 修复；需要接受模型写 Tailwind 时会多一轮修复，并更新此前“静默丢弃”的结论。

实施前必须选定其一，不允许半拦截半丢弃。若选 A，需补一条回归测试：写 `className` 的块正常渲染、无诊断、不触发修复。

### 3.4 池并发与修复状态（解决 P1-2、P1-3）

1. `BlockRuntimePool` 增加按 `blockId` 的 in-flight Promise 去重（`ensure` 同一块只创建一次传输）；LRU 逐出按“先移出 slots 再异步 dispose”的顺序执行，避免并发重复逐出。
2. `CuteUiMarkdown` 的修复循环统一在 `finally` 里 `setRepairing(false)`（无论是否被 abort），并用 `active` 标记防止卸载后 setState。
3. 补测试：模拟 45 秒预算 abort，断言 `repairing` 回到 false、界面显示降级而不是“正在自动修复…”；模拟并发 `publish`+`dispatch`，断言只创建一个 transport。

### 3.5 后端修复的边界（解决 P1-4）

1. `CuteUiRepairController` 限制：诊断最多 32 条；`blocks` 最多 16 块；`feedback` 不超过 1000 字符，超出直接 `400`；源码、`searchText` 和 `replaceText` 不设字符上限。
2. 模型调用加服务端超时（与前端单次 30 秒对齐，可略长）；超时返回 `status=error`，前端仍可降级。
3. `/repair/intents` 落库前做同样长度校验；`GET` 查询结果限制条数（如 32）。

### 3.6 状态与 key（解决 P2-1）

1. `prelude.ts` 的实例身份改为“路径 + 最近的祖先 `key` 链”或每层使用元素的 `key` 优先、无 `key` 才退回索引；保持现有无 `key` 列表的行为不变。
2. 补测试：列表重排后，每行 `Input` 的值跟随 `key` 不串行。
3. 这是协议内部实现变更，不改 `ViewNode` 字段。

### 3.7 常驻提示词（解决 P2-2）

1. 将 `Tabs`、`Form`、`Chart` 加入常驻核心提示词（或新增“常用扩展组件”两行清单，明确“可直接使用”），其余扩展仍走 `get_ui_components` 懒加载。
2. 更新 `core.tsx` 核心注册表、`catalog` 生成产物、相关测试（核心组件数量断言）与 `prompt-resident.txt` 体积记录。
3. 补一个真实模型用例：写 `Tabs + BarChart + Form` 的嵌套界面，验证不查目录也能生成。

### 3.8 UI 欺骗防护（解决 P2-3）

1. 容器加可区分的来源标识（`data-cute-source` + 视觉样式，形态待拍板），让智能界面和宿主原生 UI 在外观上可区分。
2. 校验层增加关键词与组件组合规则（如“输入密码/支付/确认登录”类文案 + 输入框/按钮组合），命中产出 `validate` 诊断，不渲染对应节点并进入修复。
3. `toAssistant` 内容侧保留来源标记，并转义类似系统指令的标记前缀。
4. 关键词表与误报处理方式单独评审后入库，不先上线一版“误杀正常表单”的规则。

### 3.9 低优先项（P3）

已处理：`useValue` 仅在值变化时写 `sharedDirty`；`handlers` 表每次渲染前重建；`renderNode` 参数语义已按组件逐个收敛；编译 Worker 增加主线程懒加载兜底与 `infrastructure` 诊断；补齐 10 类真实模型输出与真实浏览器验收。仍需人工在 Windows 真实输入法中确认 `Input` / `Textarea` / `EditableTable`。

---

## 4. 阶段与任务

### 阶段 A：安全与资源（约 1 天）

1. 手势来源标记 + synthetic 事件不执行宿主动作（3.1）。
2. `MessageRuntime.dispose`、`CuteUiMarkdown` 卸载回收、池快照上限（3.2）。
3. 补测试：Timer 自动 tick 时 `toAssistant` 不执行；用户点击 `toAssistant` 执行；卸载后池 slot 与快照被清理。

### 阶段 B：一致性（约 0.5 天）

1. 王拍板后落地 `className` 策略（3.3），并同步提示词、禁用清单、修复提示。
2. 修复 `repairing` 卡住（3.4-2）。
3. 池并发去重（3.4-1）。

### 阶段 C：后端边界（约 0.5 天）

1. 修复接口输入上限与服务端超时（3.5）。
2. 补 controller 测试：超大 blocks 返回 400；超时返回 error。

### 阶段 D：体验与防护（约 1 天）

1. 列表状态按 key（3.6）。
2. 常用容器与图表常驻提示词 + 重新生成目录（3.7）。
3. UI 来源标识与仿冒关键词校验（3.8，形态先评审）。
4. 低优先项（3.9）按剩余时间处理。

---

## 5. 验收标准

- 新增测试全部通过，`pnpm --dir ui exec vitest run`、`pnpm --dir ui exec tsc -b`、`pnpm --dir ui cuteui:check` 通过。
- Timer 自动事件不触发 `toAssistant`，真实点击可以触发，二者都有测试锁定。
- 30 条 UI 回答滚动后，池中 active ≤6、快照数 ≤32，且卸载消息后对应 slot 被释放。
- 45 秒修复预算 abort 后，界面回到明确的降级文案，不再显示“正在自动修复…”。
- 后端 `/repair` 收到超限请求返回 400；模型调用有服务端超时。
- 列表重排测试：每行输入值跟随 key 不串行。
- 更新后的提示词含 `Tabs`/`Form`/`Chart`，真实模型嵌套界面用例通过。
- 文档同步：`docs/architecture/cute-ui-runtime.md`、相关计划状态、`docs/reference/test-suite-map.md`。

---

## 6. 风险与回滚

- 手势标记会改动 `ViewTree` 事件签名：先保留可选参数默认值，所有现有组件不需要一次性改完；Timer 单独按合成事件处理。
- 资源回收若写得过激，可能在流式更新中误销毁正在使用的 Worker：只在消息卸载与身份变化时回收，`code` 变化不触发。
- `className` 二选一会影响“模型写 Tailwind 时的修复次数”，需在拍板后跑一次 30 题评测对比修复轮次。
- UI 欺骗关键词校验存在误报风险，先做“诊断不渲染”而不是直接拦截修复，并单独评审词表。
- 各阶段独立提交，可单独 revert；不改旧 OpenUI 链路。

---

## 7. 涉及文件

| 文件 | 改动 |
|---|---|
| `ui/src/lib/cuteui/components/host.tsx` | Timer 事件标记为合成事件 |
| `ui/src/components/cuteui/CuteUiBlock.tsx` | 区分手势与合成事件、卸载回收 |
| `ui/src/components/cuteui/ViewTree.tsx` | 事件来源透传 |
| `ui/src/lib/cuteui/bridge.ts` | 手势缺失时的拒绝原因 |
| `ui/src/lib/cuteui/runtime/block-runtime.ts` | 池并发去重、快照上限 |
| `ui/src/lib/cuteui/runtime/message-runtime.ts` | `dispose()` |
| `ui/src/components/cuteui/CuteUiMarkdown.tsx` | 卸载 dispose、修复状态 finally |
| `ui/src/lib/cuteui/banned.ts`、`completion.ts` | `className` 策略 |
| `Cute-agent-*.resources/cuteui/*.txt` | 提示词与修复提示同步 |
| `Cute-agent-trigger/.../CuteUiRepairController.java` | 输入上限与服务端超时 |
| `ui/src/lib/cuteui/runtime/prelude.ts` | hooks 身份按 key |
| `ui/src/lib/cuteui/component-registry.ts`、`prompt.ts`、`catalog.ts` | 常驻组件清单与扩展目录去重 |
| `docs/architecture/cute-ui-runtime.md` | 事件手势、资源回收、防护说明 |

---

## 8. 实施记录（2026-12-25）

- 阶段 A 完成：宿主事件来源标记、Timer 自动 tick 拒绝宿主动作、`MessageRuntime.release/dispose`、快照上限 32、块卸载回收、并发操作串行化。
- 阶段 B 完成：`className` 统一静默丢弃；修复预算超时后状态回到降级文案；同一块并发 `load/dispatch` 只创建一个 transport。
- 阶段 C 完成：后端请求上限、意图落库上限、查询结果上限与 35 秒模型超时。
- 阶段 D 完成：hooks 身份优先跟随 `key`；`Tabs`、`Form`、`Chart` 进入常驻提示词并重新生成目录；`useValue` 未变化不再广播，沙箱每轮渲染重建 handler 表。
- 2026-12-25 追加完成：`Box` / `Col` / `Svg` / `G` 直接使用 children，`Flashcard` 改为字符串 `front` / `back`；旧组件适配器不再提供 `renderNode`。编译 Worker 失败时懒加载主线程 `CompileCache`，同会话后续块直接走兜底，兜底也失败才产出 `infrastructure` 诊断并显示“界面暂时无法显示”，不进入 Autofix。
- 2026-12-25 真实验收：magpie `group/hy` 生成 10 类代表界面并保存输出；无头 Chrome 10/10 渲染、无诊断与横向溢出；截图逐张检查。Windows 微软拼音真实人工确认仍需用户在本机 Chrome/Edge 中完成，CDP 协议测试不能替代这一步。
- 2026-12-25 回放修复：`CuteUiBlock` 的沙箱发布改为“同一块单飞 + 只跑最新版本”，`SourceBlock` 在围栏出现时预热运行时；回放过程中最终答案的界面会随可渲染代码逐步出现，不再等整轮回放结束才出现。新增延迟沙箱与回放链路的确定性回归测试。
- 未实施：3.8 的 UI 来源标识与仿冒关键词校验。用户已明确不要来源标识，仿冒登录/支付关键词校验仍需先确定误报尺度。
