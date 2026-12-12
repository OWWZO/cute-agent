import { isHTML } from "@/utils";
import { useMemo } from "react";
import { PanelItemType, SearchListItem } from "./type";
import { getPrimaryTaskFile } from "@/utils/taskArtifacts";
import { resolveFilePreviewKind } from "@/lib/filePreview/kinds";
import { toPanelTaskModel, type PanelTaskModel } from "./panelTaskModel";

function resolveMediaKind(kind: string | null): "video" | "audio" | null {
  if (kind === "video") return "video";
  if (kind === "audio") return "audio";
  return null;
}

/**
 * 面板渲染所需的全部只读事实：数据模型 + 文件类型判定。
 *
 * <p>这里不再下钻 `resultMap`；所有旧字段读取都收口在 `toPanelTaskModel`。</p>
 */
export type PanelMessageTypes = {
  model: PanelTaskModel;
  useBrowser: boolean;
  useCode: boolean;
  useHtml: boolean;
  useImage: boolean;
  useSvg: boolean;
  useMedia: boolean;
  mediaKind: "video" | "audio" | null;
  useExcel: boolean;
  usePdf: boolean;
  useDocx: boolean;
  useLegacyDoc: boolean;
  useWord: boolean;
  useFile: boolean;
  useJSON: boolean;
  isHtml: boolean;
  searchList: SearchListItem[];
  usePpt: boolean;
};

export const useMsgTypes = (
  taskItem?: PanelItemType
): PanelMessageTypes | undefined => {
  return useMemo(() => {
    const model = toPanelTaskModel(taskItem);
    if (!model) {
      return undefined;
    }
    const { messageType } = model;
    const primaryFile = getPrimaryTaskFile(taskItem);
    // 类型判定统一走 resolveFilePreviewKind，不再各自维护扩展名表。
    const primaryKind = primaryFile
      ? resolveFilePreviewKind({
          name: primaryFile.name,
          mimeType: primaryFile.mimeType,
          url: primaryFile.url,
        })
      : null;
    const useExcel = primaryKind === "xlsx" || primaryKind === "csv";
    const usePdf = primaryKind === "pdf";
    const useDocx = primaryKind === "docx";
    const useLegacyDoc = primaryKind === "doc";
    const useWord = useDocx || useLegacyDoc;
    const isHtml = messageType === "code" && isHTML(model.codeOutput);
    const useHtml = messageType === "html" || primaryKind === "html";
    const usePpt = messageType === "ppt" || primaryKind === "pptx";
    // 只要主文件是图片就走图片预览（图表/工具产物常见为 tool_result + .png）。
    // 注意 SVG 不算位图：它要「图形 / 源码」双模式，走 useSvg。
    const useImage = primaryKind === "image";
    const useSvg = primaryKind === "svg";
    const mediaKind = resolveMediaKind(primaryKind);
    const useMedia = mediaKind !== null;
    const useFile =
      !!primaryFile &&
      !useImage &&
      !useSvg &&
      !useMedia &&
      !useExcel &&
      !useHtml &&
      !usePpt &&
      !usePdf &&
      !useWord;
    const useCode = messageType === "code" && !useFile;

    return {
      model,
      useBrowser:
        messageType === "browser" || messageType === "browser_viewport",
      useCode,
      useHtml,
      useImage,
      useSvg,
      useMedia,
      mediaKind,
      useExcel,
      usePdf,
      useDocx,
      useLegacyDoc,
      useWord,
      useFile,
      // Agent 观察值可能是 JSON，但仍走 SubAgent markdown，不能当成空白 Structured data。
      useJSON:
        messageType === "tool_result" &&
        !!model.toolResultText &&
        model.isToolResultJsonValid &&
        !model.isAgentParent,
      isHtml,
      searchList: model.searchList,
      usePpt,
    };
  }, [taskItem]);
};
