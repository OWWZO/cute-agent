# Contract: 前端 HTTP / SSE 新契约

前端不保旧契约、不做兼容层，接口随后端同步更新。视觉与交互形态不变。具体路径在 tasks 阶段按现有路由表逐项落，本契约固定语义与字段口径。

## 通用口径

- 实体 ID 为 UUID 字符串；账本因果坐标为 runtime_events.event_seq 整数，SSE 续传坐标为会话投影序号（见下），两套坐标不得混用。
- owner 由登录态决定，请求不传 owner；他人资源返回 404 语义的已失效提示，不泄露存在性。
- 历史会话与旧热点链接已失效：返回明确失效状态，前端展示已失效提示，不报错、不串数据。
- 错误响应统一结构：code、message、request_id；不回内部表名与堆栈。

## 会话与消息

- 会话列表：session_id、title、status、updated_at、root_agent 状态。
- 历史回放：按 context 顺序返回条目引用加正文，含工具卡、结构化输出 payload_type 与渲染载荷、附件引用、widget 状态。
- 发送消息：提交进 mailbox 返回 submission 与 request 标识；幂等键由客户端生成，重复提交不双跑。
- 结构化输出只含 data_analysis、deep_search、image_generation、multimodal_agent 四类；canvas_publish、code_interpreter 类型不存在。

## SSE 流

- 事件帧含 event_seq、event_kind、event_name、session_id、agent_id、request_id、payload；
  其中 event_seq 为会话投影序号（SessionEventClock 发号、与快照 seq 同值），
  不是 runtime_events.event_seq——后者是账本因果坐标，只用于账本排序与追溯。
- 断线重连带 last_event_seq（投影序号），服务端从投影水位续传，不重不漏；
  水位过旧（投影日志已滚动）时返回全量回放指令。
- 子 Agent 进度、工具活动、审批等待、后台回传都走同一事件流，按 agent_id 分发到界面区域。
- 审批期间不允许插话：pending interaction 存在时发送入口禁用，规则与重构前一致。

## 子 Agent

- 派发、进度查询、唤醒追加指导、整树取消接口；唤醒返回新 run_no，沿用上一轮审批不重复弹卡。
- 指导追加排队合并，返回排队位置与合并结果。
- 报告按 run_no 版本化读取，旧报告不可变。

## 记忆

- 记忆文件浏览与编辑走 Home 文件接口，路径限记忆目录。
- 记忆搜索、溯源、遗忘计划与确认接口与 memory-tools 契约同语义。
- 核心层字符数与下沉状态可见。

## 热点与配置

- 热点抓取、精选、报告、发布、反馈接口语义与重构前一致，分域字段按 feed 命名；热点全局数据多账号一致。
- 模型与工具配置接口只回密钥引用与掩码，不回明文；主密钥不出现在任何响应。
- 数据问数、精品会话接口语义不变，字段按 data 与 feed_units 命名。
