# 智能体配置（模型 / 能力库 / 工具 / 机器人）

侧栏「智能体」组四个配置视图合一文件：模型管理、能力库
（Skill/MCP 等能力）、工具目录、渠道机器人绑定。
源码：`ui/src/pages/ModelAdmin/`、`CapabilityLibrary/`、
`ToolCatalog/`（含 OpenCLI 目录生成物）、`ChannelAdmin/`
（QrBindDialog.tsx 扫码绑定）；路由 `/?view=models|capabilities|tools|channels`，
旧地址 `/workspace/models`、`/workspace/capabilities` 重定向。

## Sub-features

- `config-models` 模型列表、启停/默认模型、Key 配置（掩码呈现）。
- `config-capabilities` 能力库浏览与启停（MCP 卡片凭据展示是王划掉项）。
- `config-tools` 工具目录浏览、工具详情、工具任务提交
  （ToolDetail.tsx、ToolTaskDialog.tsx）。
- `config-channels` 机器人渠道绑定（扫码）、绑定状态查看。

## How to get to it (user POV)

- 侧栏「智能体」组四项，或直达对应 `?view=` 地址。

## Driving it with browser

Preconditions: 已登录（管理员权限要求待核实）；改配置前记录原值，验完恢复；
不填真实新 Key，用已有配置只读核对为主。

- **模型。** 打开视图，模型列表与当前默认一致；切换默认后
  对话页模型选择同步，改回原值。
- **能力库。** 列表渲染完整，启停一个无害能力后状态落库，恢复。
- **工具。** 目录可搜索/筛选，点开详情字段完整；
  工具任务提交走一遍最小任务（占额度则只验到弹窗）。
- **机器人。** 打开渠道页，绑定状态与实际一致；
  扫码绑定弹窗能打开（真扫码需王手机，夜间不验闭环）。
- **Proof。** 四视图各一帧 + 一次配置变更前后对照。

## Gotchas

- 模型页 Key 掩码、能力库 MCP 卡露凭据是王划掉不用管项，不报。
- 配置以 dev 为准（王既定），验收环境 profile 先确认再判配置对错。
- 渠道/QQ 绑定在云端未配是已知状态，空状态不等于坏。
- 待验（无证据）：各视图权限要求、模型字段全集、工具任务最小闭环。

- 本轮未驱动。
