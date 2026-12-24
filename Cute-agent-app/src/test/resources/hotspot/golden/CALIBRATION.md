# 校准记录（T154）

对照基线：本机 `D:\aihot\AIHOT-main` 开源版本，黄金样本版本 `golden-v1`。

## 结论

本轮无需调整 Java 配置，Java 侧与参照版本保持一致：

| 项目 | 参照版本 | Java 版本 | 差异 |
|---|---|---|---|
| 精选阈值 | T1=60 / T1_5=65 / T2=76；ecosystem=70、leaderboard=76；understandFloor=50、browseFloor=40 | `hotspot/selection.json` 同值 | 0 |
| 读者措辞规则 | `industry/wording.ts` 的 `READER_WORDING` 为空 | `hotspot/wording.json` 的 `readerWording` 为空 | 0 |
| 归组阈值 | `events/graph.ts`：factAutoCos=0.878、factGrayCos=0.790、storyGrayCos=0.754、灰区置信度 0.78/0.82 等 | `GroupingPolicy` 同值 | 0 |
| 热度参数 | 48 小时窗口、24 小时半衰期、最少 2 个独立参与者 | `HotspotHeatService` 同值 | 0 |
| 提示词 | `industry/prompts/` 共 35 个文件 | `hotspot/prompts/` 逐文件 SHA-256 一致 | 0 |
| 行业词表 | `topics.json` | 同内容，SHA-256 一致 | 0 |
| 信源清单 | `sources.json` 18 个信源 | 同内容（字段与 ID 一致） | 0 |

以上一致项由 `HotspotCalibrationParityTest` 持续守卫；提示词、词表与信源内容的比对记录见本轮对拍准备日志。

## 待完成项

- 实时 AIHOT Docker 对拍（`scripts/hotspot/compare.ps1`）需要能拉取 `postgres:17-alpine` 与 `node:24-trixie-slim`；
  当前本机网络对 Docker Hub 与镜像站拉取超时，待网络可用后在 T161 产出实测一致率、macro-F1 和 Top 20 报告。
- 任何模型、提示词、阈值版本变化后，必须重跑黄金样本并追加校准记录，不能只凭线上观感调整。
