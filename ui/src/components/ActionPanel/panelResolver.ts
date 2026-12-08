import type { DeepSearchChapterWorkspaceModel } from "@/types/deepSearch";
import {
  buildDeepSearchChapterWorkspaceModel,
  resolveDeepSearchStage,
} from "@/utils/deepSearch";
import {
  resolveTaskResultMap,
  resolveTaskToolResult,
  resolveTaskToolResultText,
  type ResolvedToolResult,
} from "@/utils/chat/toolCalls";
import type { PanelItemType, SearchListItem } from "./type";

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
  msgTypes?: PanelResolverMessageTypes;
  markDownContent: string;
  htmlUrl?: string;
  downloadHtmlUrl?: string;
  missingReason?: string;
  allowShowToolBar?: boolean;
  isFinal?: boolean;
  codeOutput?: string;
  /** 已解析的 resultMap / toolResult，供上游复用，缺失时回退解析。 */
  resultMap?: MESSAGE.ResultMap;
  toolResult?: ResolvedToolResult;
  toolResultText?: string;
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
    msgTypes,
    markDownContent,
    htmlUrl,
    downloadHtmlUrl,
    missingReason,
    allowShowToolBar,
    isFinal,
    codeOutput,
    resultMap,
    toolResult,
    toolResultText,
    primaryFile,
  } = params;

  if (!taskItem) {
    return { type: "empty" };
  }

  const resolvedResultMap = resultMap ?? resolveTaskResultMap(taskItem);
  const resolvedToolResult = toolResult ?? resolveTaskToolResult(taskItem);
  const resolvedToolResultText =
    toolResultText ?? resolveTaskToolResultText(taskItem, resolvedToolResult);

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
    };
  }

  const resolvedToolName =
    resolvedToolResult?.toolName ||
    (typeof resolvedResultMap.toolName === "string"
      ? resolvedResultMap.toolName
      : "工具执行");
  if (
    (taskItem.messageType === "tool_call" ||
      taskItem.messageType === "tool_result") &&
    resolvedToolName.toLowerCase() === "get_data"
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

  if (taskItem.messageType === "deep_search") {
    const stage = resolveDeepSearchStage(resolvedResultMap.messageType);
    if (stage === "report") {
      // 报告是普通 Markdown 文档：有 artifact 时继续走统一文件预览，
      // 尚未产出文件时直接复用 MarkdownRenderer，不再进入深搜专属 UI。
      if (!primaryFile?.url) {
        return {
          type: "markdown",
          content: markDownContent || String(resolvedResultMap.answer || ""),
          isStreaming: !isFinal,
        };
      }
    }
    const deepSearchTask = {
      ...taskItem,
      resultMap: resolvedResultMap,
    } as unknown as Pick<CHAT.Task, "messageType" | "resultMap">;
    const chapterModel = buildDeepSearchChapterWorkspaceModel(deepSearchTask);
    if (chapterModel) {
      return {
        type: "deep-search-chapter",
        model: chapterModel,
      };
    }

    if (stage === "search" || stage === "chapter_summary") {
      return {
        type: "search",
        searchList: searchList || [],
      };
    }
  }

  if (searchList?.length) {
    return {
      type: "search",
      searchList,
    };
  }

  if (
    taskItem.messageType === "tool_result" &&
    ["internal_search", "web_search", "websearch", "search"].includes(
      resolvedToolName.toLowerCase()
    ) &&
    (!resolvedToolResultText.trim() || useJSON)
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
      outputCode: codeOutput,
      showToolBar: Boolean(allowShowToolBar && isFinal),
      isStreaming: !isFinal,
    };
  }

  if (useCode && isHtml) {
    return {
      type: "inline-html",
      htmlUrl: `data:text/html;charset=utf-8,${encodeURIComponent(resolvedToolResultText)}`,
    };
  }

  if (useExcel) {
    return fileView("excel", primaryFile, missingReason);
  }

  if (taskItem.messageType === "browser_viewport") {
    if (primaryFile) {
      return fileView("image", primaryFile, missingReason);
    }
    const browserResultMap = resolvedResultMap as unknown as Record<string, unknown>;
    const url = typeof browserResultMap.url === "string" ? browserResultMap.url : "";
    const title = typeof browserResultMap.title === "string" ? browserResultMap.title : "";
    const tree = typeof browserResultMap.tree === "string" ? browserResultMap.tree : markDownContent;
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
    !resolvedToolResultText.trim() &&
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
