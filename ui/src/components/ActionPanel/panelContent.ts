import type { PanelItemModel } from "./panelItemModel";

/** 面板主 Markdown：只取 canonical `display` 里已声明的正文。 */
export const resolveMarkdownContent = (model?: PanelItemModel) => {
  const display = model?.display;
  if (!display) {
    return "";
  }
  switch (display.kind) {
    case "text":
      return display.text || display.summary || "";
    case "deep_search":
      return display.answer || "";
    case "exec_command":
    case "write_stdin":
      return display.output || "";
    case "code_execution":
      return display.stdout || display.stderr || display.result || "";
    case "code_mode":
      return display.logs || display.result || "";
    case "host_cli":
      return display.stdout || display.stderr || "";
    case "file_diff":
      return display.patch || "";
    case "read":
      return display.snippet || display.notice || "";
    case "browser":
      return display.summary && !/^\s*[{[]/.test(display.summary)
        ? display.summary
        : "";
    case "plan":
      return display.markdown || "";
    case "plan_guidance":
      return display.markdown || "";
    case "agent":
      return display.summary || "";
    case "artifacts":
      return display.summary || "";
    case "table":
      return display.summary || "";
    default:
      return "";
  }
};

const resolvePanelContent = (model?: PanelItemModel) => ({
  markDownContent: resolveMarkdownContent(model),
});

export default resolvePanelContent;
