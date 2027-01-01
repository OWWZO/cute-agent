# 预留域立项规格模板（spec 034 第 9 批 T095）

预留域功能立项时，在 `specs/` 下新建独立目录（如 `specs/035-activity-center/`），
按 speckit 流程出 spec/plan/tasks，不与 034 核心重构捆绑。本模板是立项清单，
不是已立项规格；无功能入口不建空表。

## 立项前必填

- [ ] 域与预留表清单（对照 data-model.md 预留域契约节，逐表写写入方/读取方/验收用例，无写入方不建）
- [ ] owner 规则（用户数据 owner 必填、系统数据 owner 为空，服务端注入隔离）
- [ ] 接入点：事件写 runtime_events、后台执行走 runtime_work_items、文件本体走 runtime_resources、检索走 runtime_search_documents，不自带 job/lease/retry/search/setting/audit
- [ ] 定时触发走 scheduler_jobs + mailbox，不直接开 run；终态通知走 scheduler_terminal_signals 防重复
- [ ] HTTP/SSE 契约与前端入口（无入口不建表）
- [ ] 迁移：schema.sql 与 db/migrations 同批对齐，旧表同批删除不留兼容链路
- [ ] 真实浏览器验收清单（ego lite 开标签页、扩展接管，代入用户走完整流程）与退出条件
