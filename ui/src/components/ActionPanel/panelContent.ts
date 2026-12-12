import type { PanelTaskModel } from "./panelTaskModel";

/** 面板主内容：选择逻辑已经在 `toPanelTaskModel` 完成。 */
export const resolveMarkdownContent = (model?: PanelTaskModel) =>
  model?.markdown ?? "";

const resolvePanelContent = (model?: PanelTaskModel) => ({
  markDownContent: resolveMarkdownContent(model),
});

export default resolvePanelContent;
