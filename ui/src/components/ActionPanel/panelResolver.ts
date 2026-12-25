/**
 * 右侧面板内容分派。
 *
 * <p>只读 canonical `WorkspaceItem`：展示类型由 `display.kind` 与主文件类型决定，
 * 不再解析旧任务的 `messageType` / `resultMap`。</p>
 */

import type {
  DeepSearchActivityChapter,
  DeepSearchActivityModel,
  DeepSearchChapterWorkspaceModel,
} from "@/types/deepSearch";
import { normalizeDeepSearchIterations } from "@/utils/deepSearch";
import { resolveFilePreviewKind } from "@/lib/filePreview/kinds";
import type { WorkspaceItem } from "@/conversation/render/workspaceItem";
import type { PanelItemModel } from "./panelItemModel";
import type { SearchListItem } from "./type";
import { extractDeepSearchCitations } from "@/utils/deepSearchCitations";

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

type DeepSearchProgressPanelView = {
  type: "deep-search-progress";
  stage?: "extend" | "search" | "chapter_summary" | "report";
  query?: string;
  queries?: string[];
};

type MarkdownPanelView = {
  type: "markdown";
  content: string;
  isStreaming: boolean;
  /** Deep Research 报告引用：走右侧分栏的来源页，不再堆在正文尾部。 */
  sources?: SearchListItem[];
  /** 活动时间线数据：分栏的活动页。 */
  activity?: DeepSearchActivityModel;
};

type EmptyPanelView = {
  type: "empty";
};

type AskUserQuestionPanelView = {
  type: "ask_user_question";
};

type DesktopControlPanelView = {
  type: "desktop_control";
  streamUrl: string;
  status: string;
};

type DataQueryPanelView = {
  type: "data-query";
  item: WorkspaceItem;
};

export type PanelView =
  | EmptyPanelView
  | AskUserQuestionPanelView
  | DesktopControlPanelView
  | DataQueryPanelView
  | SearchPanelView
  | DeepSearchChapterPanelView
  | DeepSearchProgressPanelView
  | HtmlPanelView
  | InlineHtmlPanelView
  | FilePanelView
  | MediaPanelView
  | DownloadOnlyPanelView
  | MarkdownPanelView;

interface ResolvePanelViewParams {
  item?: WorkspaceItem;
  model?: PanelItemModel;
  msgTypes?: PanelResolverMessageTypes;
  markDownContent: string;
  /** 已由宿主从 workspace catalog 解析出真实 URL 的主文件。 */
  primaryFile?: CHAT.TFile;
  /** DeepSearch 章节 tab 的定位。 */
  chapterId?: string;
}

function fileView(
  type: FilePanelView["type"],
  primaryFile: CHAT.TFile
): FilePanelView {
  return {
    type,
    fileUrl: primaryFile.url,
    fileName: primaryFile.name,
    downloadUrl: primaryFile.downloadUrl || primaryFile.url,
    missingReason: primaryFile.missingReason,
  };
}

/** 文件真实 URL 由宿主从 workspace catalog 解析后传入。 */
export function resolvePanelView(params: ResolvePanelViewParams): PanelView {
  const { item, model, markDownContent, primaryFile, chapterId } = params;
  if (!item || !model) {
    return { type: "empty" };
  }
  const display = model.display;
  const isFinal = model.settled;

  if (display.kind === "deep_search") {
    const answer = display.answer || markDownContent;
    const sources = (display.sources ?? []).map((source) => ({
      name: source.title || "",
      url: source.link || "",
      pageContent: source.summary || "",
    }));
    const chapters = display.chapters ?? [];
    const activityChapters: DeepSearchActivityChapter[] = chapters.map(
      (chapter, index) => ({
        title: chapter.title || `第 ${index + 1} 章`,
        order: index + 1,
        hasSummary: Boolean(chapter.summary),
        iterations: normalizeDeepSearchIterations(chapter.iterations),
        stopReason: chapter.stopReason,
        summaryVersion: chapter.summaryVersion,
      })
    );
    const activity: DeepSearchActivityModel = {
      query: display.query,
      stage: display.stage,
      queries: display.queries,
      chapters: activityChapters,
      reportState:
        display.stage === "report"
          ? answer.trim() && isFinal
            ? "done"
            : "generating"
          : undefined,
      isStreaming: !isFinal,
    };
    const chapterModel = (
      chapter: (typeof chapters)[number],
      index: number,
      isStreaming: boolean
    ): DeepSearchChapterWorkspaceModel => ({
      chapterId: chapter.chapterId || "",
      title: chapter.title || "",
      summary: chapter.summary || "",
      sources,
      order: index + 1,
      isStreaming,
      iterations: activityChapters[index]?.iterations,
      stopReason: chapter.stopReason,
      summaryVersion: chapter.summaryVersion,
      // 章节页活动时间线只含本章，不带全局规划与报告节点。
      activity: {
        stage: display.stage,
        chapters: activityChapters[index]
          ? [activityChapters[index]]
          : [],
        isStreaming,
      },
    });
    if (chapterId) {
      const chapter =
        chapters.find(
          (candidate, index) =>
            (candidate.chapterId ||
              candidate.title ||
              `chapter-${index + 1}`) === chapterId
        ) || chapters.find((candidate) => candidate.title === chapterId);
      if (chapter) {
        return {
          type: "deep-search-chapter",
          model: chapterModel(
            chapter,
            chapters.indexOf(chapter),
            Boolean(display.chapterStreaming)
          ),
        };
      }
    }
    if (display.stage === "report") {
      if (answer.trim()) {
        const citations = extractDeepSearchCitations(answer, sources);
        return {
          type: "markdown",
          content: citations.content,
          isStreaming: !isFinal,
          sources: citations.sources,
          activity,
        };
      }
      if (chapters.length > 0) {
        const chapter = chapters[chapters.length - 1];
        return {
          type: "deep-search-chapter",
          model: chapterModel(
            chapter,
            chapters.length - 1,
            Boolean(display.chapterStreaming)
          ),
        };
      }
      return {
        type: "deep-search-progress",
        stage: "report",
        query: display.query,
        queries: display.queries,
      };
    }
    if (
      display.stage !== "extend" &&
      chapters.length > 0
    ) {
      const chapter = chapters[chapters.length - 1];
      return {
        type: "deep-search-chapter",
        model: chapterModel(chapter, chapters.length - 1, !isFinal),
      };
    }
    if (sources.length) {
      return { type: "search", searchList: sources };
    }
    if (answer.trim()) {
      const citations = extractDeepSearchCitations(answer, sources);
      return {
        type: "markdown",
        content: citations.content,
        isStreaming: !isFinal,
        sources: citations.sources,
        activity,
      };
    }
    return {
      type: "deep-search-progress",
      stage: display.stage,
      query: display.query,
      queries: display.queries,
    };
  }

  if (display.kind === "browser") {
    const summary =
      display.summary && !/^\s*[{[]/.test(display.summary)
        ? display.summary
        : undefined;
    const lines = [
      display.title,
      display.url,
      summary,
      ...(display.steps ?? []).map((step) =>
        [step.status, step.goal].filter(Boolean).join(" ")
      ),
    ].filter((line): line is string => Boolean(line && line.trim()));
    return {
      type: "markdown",
      content: lines.join("\n\n"),
      isStreaming: !isFinal,
    };
  }

  if (display.kind === "plan" && display.markdown) {
    return {
      type: "markdown",
      content: display.markdown,
      isStreaming: false,
    };
  }

  if (!primaryFile) {
    if (display.kind === "text" && display.text) {
      return { type: "markdown", content: display.text, isStreaming: !isFinal };
    }
    if (markDownContent.trim()) {
      return { type: "markdown", content: markDownContent, isStreaming: !isFinal };
    }
    return { type: "empty" };
  }

  const kind = resolveFilePreviewKind({
    name: primaryFile.name,
    mimeType: primaryFile.mimeType,
    url: primaryFile.url,
  });
  switch (kind) {
    case "html":
      return {
        type: "html",
        htmlUrl: primaryFile.url,
        downloadUrl: primaryFile.downloadUrl || primaryFile.url,
        missingReason: primaryFile.missingReason,
        showToolBar: isFinal,
        isStreaming: !isFinal,
        outputCode: markDownContent,
      };
    case "xlsx":
    case "csv":
      return fileView("excel", primaryFile);
    case "pdf":
      return fileView("pdf", primaryFile);
    case "docx":
      return fileView("docx", primaryFile);
    case "doc":
      return fileView("legacy-doc", primaryFile);
    case "pptx":
      return fileView("pptx", primaryFile);
    case "image":
      return fileView("image", primaryFile);
    case "svg":
      return fileView("svg", primaryFile);
    case "video":
      return {
        type: "media",
        mediaKind: "video",
        fileUrl: primaryFile.url,
        fileName: primaryFile.name,
        downloadUrl: primaryFile.downloadUrl || primaryFile.url,
        missingReason: primaryFile.missingReason,
      };
    case "audio":
      return {
        type: "media",
        mediaKind: "audio",
        fileUrl: primaryFile.url,
        fileName: primaryFile.name,
        downloadUrl: primaryFile.downloadUrl || primaryFile.url,
        missingReason: primaryFile.missingReason,
      };
    default:
      return fileView("file", primaryFile);
  }
}
