# Cute-Agent 验收功能地图

定版 2027-01-02，基准 `feat/034-full-db-refactor` @ `57bce4529`。
每功能一文件，四节：Sub-features / How to get to it (user POV) /
Driving it with browser / Gotchas。Gotchas 只写有证据的并标来源；
标「待验（无证据）」的不要当结论。驱动总则见上级 `../SKILL.md`。

工作空间组：
- [登录与注册](./auth.md) — `/login`、`/register`（已驱动）
- [工作台对话](./workspace-chat.md) — `/?view=chat`（已驱动）
- [MRAG 问数](./mrag.md) — `/?view=mrag`（未驱动）
- [生图](./image-generation.md) — `/?view=image-generation`（六项验收过）
- [精品对话](./featured-conversations.md) — `/?view=featured`（未驱动）

智能体组：
- [子 Agent](./sub-agents.md) — `/?view=sub-agents`（唤醒验收过）
- [智能体配置](./agent-config.md) — models/capabilities/tools/channels（未驱动）
- [智能界面](./smart-ui.md) — 对话内 cuteui 卡片（未驱动）

复盘与独立页：
- [任务复盘](./task-review.md) — `/?view=task-review`（未驱动）
- [长期记忆](./memory.md) — `/memory`（写入/搜索/forget 验收过）
- [AI 热点](./ai-hotspot.md) — 基线 `/hotspot`，改名后 `/feed`（已驱动）
- [文件上传与预览](./files.md) — 附件/文件面板/预览（上传下载未验满）
- [深度调研](./deep-research.md) — 热点详情入口（未驱动）
