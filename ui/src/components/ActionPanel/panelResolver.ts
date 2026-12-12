import type { DeepSearchChapterWorkspaceModel } from "@/types/deepSearch";
import type { PanelItemType, SearchListItem } from "./type";
import { toPanelTaskModel, type PanelTaskModel } from "./panelTaskModel";

export interface PanelResolverMessageTypes {
  useCode?: boolean;
  useHtml?: boolean;
  useImage?: boolean;
  useSvg?: boolean;
  useMedia?: boolean;
  mediaKind?: "video" | "audio" | null;
  useExcel?: boolean;
  usePdf?: boolean;
  useDocx?: boolean;
  useLegacyDoc?: boolean;
  useFile?: boolean;
  useJSON?: boolean;
  isHtml?: boolean;
  searchList?: SearchListItem[];
  usePpt?: boolean;
}

type HtmlPanelView = {
  type: "html";
  htmlUrl?: string;
  downloadUrl?: string;
  missingReason?: string;
  outputCode?: string;
  showToolBar: boolean;
  isStreaming: boolean;
};

type InlineHtmlPanelView = {
  type: "inline-html";
  htmlUrl: string;
};

type FilePanelView = {
  type: "file" | "image" | "svg" | "excel" | "pdf" | "docx" | "legacy-doc" | "pptx";
  fileUrl: string;
  fileName?: string;
  downloadUrl?: string;
  missingReason?: string;
};

type MediaPanelView = {
  type: "media";
  mediaKind: "video" | "audio";
  fileUrl: string;
  fileName?: string;
  downloadUrl?: string;
  missingReason?: string;
};

type DownloadOnlyPanelView = {
  type: "download-only";
  label: string;
  title: string;
  description: string;
  fileName?: string;
  downloadUrl?: string;
  missingReason?: string;
};

type SearchPanelView = {
  type: "search";
  searchList: SearchListItem[];
};

type DeepSearchChapterPanelView = {
  type: "deep-search-chapter";
  model: DeepSearchChapterWorkspaceModel;
};

type MarkdownPanelView = {
  type: "markdown";
  content: string;
  isStreaming: boolean;
};

type EmptyPanelView = {
  type: "empty";
};

type AskUserQuestionPanelView = {
  type: "ask_user_question";
  tool: PanelItemType;
};

type DesktopControlPanelView = {
  type: "desktop_control";
  tool: PanelItemType;
  desktop: PanelTaskModel["desktop"];
};

type DataQueryPanelView = {
  type: "data-query";
  tool: PanelItemType;
};

export type PanelView =
  | EmptyPanelView
  | AskUserQuestionPanelView
  | DesktopControlPanelView
  | DataQueryPanelView
  | SearchPanelView
  | DeepSearchChapterPanelView
  | HtmlPanelView
  | InlineHtmlPanelView
  | FilePanelView
  | MediaPanelView
  | DownloadOnlyPanelView
  | MarkdownPanelView;

interface ResolvePanelViewParams {
  taskItem?: PanelItemType;
  model?: PanelTaskModel;
  msgTypes?: PanelResolverMessageTypes;
  markDownContent: string;
  htmlUrl?: string;
  downloadHtmlUrl?: string;
  missingReason?: string;
  allowShowToolBar?: boolean;
  primaryFile?: CHAT.TFile;
}

function fileView(
  type: FilePanelView["type"],
  primaryFile?: CHAT.TFile,
  missingReason?: string
): FilePanelView {
  return {
    type,
    fileUrl: primaryFile?.url || "",
    fileName: primaryFile?.name,
    downloadUrl: primaryFile?.downloadUrl || primaryFile?.url,
    missingReason,
  };
}

export function resolvePanelView(params: ResolvePanelViewParams): PanelView {
  const {
    taskItem,
    model,
    msgTypes,
    markDownContent,
    htmlUrl,
    downloadHtmlUrl,
    missingReason,
    allowShowToolBar,
    primaryFile,
  } = params;

  const resolvedModel = model ?? toPanelTaskModel(taskItem);
  if (!taskItem || !resolvedModel) {
    return { type: "empty" };
  }

  const isFinal = resolvedModel.isFinal;

  if (taskItem.messageType === "ask_user_question") {
    return {
      type: "ask_user_question",
      tool: taskItem,
    };
  }

  if (taskItem.messageType === "desktop_control") {
    return {
      type: "desktop_control",
      tool: taskItem,
      desktop: resolvedModel.desktop,
    };
  }

  const resolvedToolName = resolvedModel.toolName || "工具执行";
  if (
    (taskItem.messageType === "tool_call" ||
      taskItem.messageType === "tool_result") &&
    resolvedToolName === "run_sql"
  ) {
    return {
      type: "data-query",
      tool: taskItem,
    };
  }

  // 解析顺序就是展示优先级：搜索/GenUI 先于文件，再到 markdown 兜底，避免同一事件被多个 renderer 抢占。

  const {
    useHtml,
    useCode,
    useFile,
    useImage,
    useSvg,
    useMedia,
    mediaKind,
    isHtml,
    useExcel,
    usePdf,
    useDocx,
    useLegacyDoc,
    useJSON,
    searchList,
    usePpt,
  } = msgTypes || {};
  const resolvedSearchList = searchList ?? resolvedModel.searchList;

  if (taskItem.messageType === "deep_search") {
    if (resolvedModel.deepSearchStage === "report") {
      // 报告是普通 Markdown 文档：有 artifact 时继续走统一文件预览，
      // 尚未产出文件时直接复用 MarkdownRenderer，不再进入深搜专属 UI。
      if (!primaryFile?.url) {
        return {
          type: "markdown",
          content: markDownContent || resolvedModel.answer,
          isStreaming: !isFinal,
        };
      }
    }
    if (resolvedModel.deepSearchChapter) {
      return {
        type: "deep-search-chapter",
        model: resolvedModel.deepSearchChapter,
      };
    }

    if (
      resolvedModel.deepSearchStage === "search" ||
      resolvedModel.deepSearchStage === "chapter_summary"
    ) {
      return {
        type: "search",
        searchList: resolvedSearchList,
      };
    }
  }

  if (resolvedSearchList.length) {
    return {
      type: "search",
      searchList: resolvedSearchList,
    };
  }

  if (
    taskItem.messageType === "tool_result" &&
    resolvedToolName === "search" &&
    (!resolvedModel.toolResultText.trim() || useJSON)
  ) {
    return {
      type: "search",
      searchList: [],
    };
  }

  // PPTX 走内置渲染引擎在线预览；无可用文件时仍回落到下载引导。
  if (usePpt) {
    if (!primaryFile?.url) {
      return {
        type: "download-only",
        label: "PPT",
        title: "演示文稿暂不可预览",
        description:
          missingReason ||
          "未拿到可读取的演示文稿文件，请下载后用 PowerPoint / WPS 查看。若后端已转为 HTML 演示页，请使用 .html 产物。",
        fileName: primaryFile?.name,
        downloadUrl: primaryFile?.downloadUrl || primaryFile?.url || downloadHtmlUrl,
        missingReason,
      };
    }
    return fileView("pptx", primaryFile, missingReason);
  }

  if (useHtml) {
    // HTML 流式期间隐藏工具栏，只有最终产物具备稳定下载/交互能力。
    return {
      type: "html",
      htmlUrl,
      downloadUrl: downloadHtmlUrl,
      missingReason,
      outputCode: resolvedModel.codeOutput,
      showToolBar: Boolean(allowShowToolBar && isFinal),
      isStreaming: !isFinal,
    };
  }

  if (useCode && isHtml) {
    const inlineHtml = resolvedModel.codeOutput || resolvedModel.toolResultText;
    return {
      type: "inline-html",
      htmlUrl: `data:text/html;charset=utf-8,${encodeURIComponent(inlineHtml)}`,
    };
  }

  if (useExcel) {
    return fileView("excel", primaryFile, missingReason);
  }

  if (taskItem.messageType === "browser_viewport") {
    if (primaryFile) {
      return fileView("image", primaryFile, missingReason);
    }
    const url = resolvedModel.browserViewport?.url ?? "";
    const title = resolvedModel.browserViewport?.title ?? "";
    const tree = resolvedModel.browserViewport?.tree || markDownContent;
    return {
      type: "markdown",
      content: [title, url, tree].filter(Boolean).join("\n\n"),
      isStreaming: false,
    };
  }

  if (useImage) {
    return fileView("image", primaryFile, missingReason);
  }

  if (useSvg) {
    return fileView("svg", primaryFile, missingReason);
  }

  if (useMedia) {
    return {
      type: "media",
      mediaKind: mediaKind === "audio" ? "audio" : "video",
      fileUrl: primaryFile?.url || "",
      fileName: primaryFile?.name,
      downloadUrl: primaryFile?.downloadUrl || primaryFile?.url,
      missingReason,
    };
  }

  if (usePdf) {
    return fileView("pdf", primaryFile, missingReason);
  }

  if (useDocx) {
    return fileView("docx", primaryFile, missingReason);
  }

  if (useLegacyDoc) {
    return fileView("legacy-doc", primaryFile, missingReason);
  }

  if (useFile) {
    return fileView("file", primaryFile, missingReason);
  }

  // 无产物的纯 JSON / Structured data 不进入工作区展示。
  if (useJSON) {
    return { type: "empty" };
  }

  if (
    taskItem.messageType === "tool_result" &&
    !markDownContent.trim() &&
    !resolvedModel.toolResultText.trim() &&
    !primaryFile
  ) {
    return { type: "empty" };
  }

  return {
    type: "markdown",
    content: markDownContent,
    isStreaming: !isFinal,
  };
}
