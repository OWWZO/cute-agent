# 生图

工作空间生图视图：输入提示词生成图片，比例三选（1:1/3:4/16:9，
前端不选模型、默认后端模型——王既定口径），生成历史可回看，
结果可编辑。源码：`ui/src/pages/WorkspaceImageGeneration/`
（index.tsx、ResultImageCard.tsx、batch.ts、useImageEditor.ts、
useImageGenerationHistory.ts、useImageGenerationSession.ts）；
路由 `/?view=image-generation`，旧地址 `/workspace/image-generation` 重定向。

## Sub-features

- `image-generate` 提示词生成出图，等待态为生图点阵（设计优化行 7）。
- `image-ratio` 1:1/3:4/16:9 比例切换，产出尺寸符合所选。
- `image-history` 历史记录列表，刷新后仍在，点开看大图。
- `image-edit` 结果编辑（useImageEditor，具体能力待验（无证据））。
- `image-batch` 批量生成（batch.ts，上限与并发待核实）。
- `image-in-chat` 对话内生图工具产出嵌图正常显示（签名 URL 不漏长串）。

## How to get to it (user POV)

- 侧栏「工作空间」组生图项，或直达 `/?view=image-generation`。
- 对话里让 Agent 生图，图嵌在回复里。

## Driving it with browser

Preconditions: 已登录；生图模型渠道可用（占生图额度，验收用最小张数）。

- **生成。** 输入简单提示词、选 1:1 生成，等待点阵出现，
  终态图片渲染完整不破图。
- **比例。** 换 16:9 再生成一张，产出宽高比正确。
- **历史。** 刷新页面，刚生成的图在历史里，点开大图正常。
- **编辑。** 对结果走一遍编辑入口（能力以实测回填）。
- **对话内。** 回对话让 Agent 生一张，嵌图显示且无签名长串外露。
- **Proof。** 等待态帧 + 出图帧 + 历史帧；记录实际耗时。

## Gotchas

- 生图破图与精品对话封面空白是王划掉不用管的历史项，
  本视图出图破图仍算问题，不要混淆。
- 预览票不过期（王既定），历史图链接长期有效是预期不是 bug。
- 多图参考有自动压缩（据记忆），验参考图路径时注意原图尺寸。
- 待验（无证据）：批量上限、编辑能力清单、失败重试入口、额度不足提示。

- 实测（2027-01-02，截图 034c-image）：生图六项补验收之一，UI 真生成出图通过。
