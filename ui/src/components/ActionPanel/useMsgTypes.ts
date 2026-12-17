import { useMemo } from "react";
import { PanelItemType, SearchListItem } from "./type";
import { resolveFilePreviewKind } from "@/lib/filePreview/kinds";
import { toPanelItemModel, type PanelItemModel } from "./panelItemModel";
import { resolvePrimaryFile } from "./panelFiles";

function resolveMediaKind(kind: string | null): "video" | "audio" | null {
  if (kind === "video") return "video";
  if (kind === "audio") return "audio";
  return null;
}

/**
 * 面板渲染所需的全部只读事实：数据模型 + 文件类型判定。
 *
 * <p>这里不再下钻 `resultMap`；所有展示事实都来自 canonical `WorkspaceItem`。</p>
 */
export type PanelMessageTypes = {
  model: PanelItemModel;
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
  item?: PanelItemType
): PanelMessageTypes | undefined => {
  return useMemo(() => {
    const model = toPanelItemModel(item);
    if (!model) {
      return undefined;
    }
    const primaryFile = resolvePrimaryFile(item);
    // 类型判定统一走 resolveFilePreviewKind，不再各自维护扩展名表。
    const primaryKind = primaryFile
      ? resolveFilePreviewKind({
          name: primaryFile.name,
          mimeType: primaryFile.mime,
        })
      : null;
    const useExcel = primaryKind === "xlsx" || primaryKind === "csv";
    const usePdf = primaryKind === "pdf";
    const useDocx = primaryKind === "docx";
    const useLegacyDoc = primaryKind === "doc";
    const useWord = useDocx || useLegacyDoc;
    const useHtml = primaryKind === "html";
    const usePpt = primaryKind === "pptx";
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
    return {
      model,
      useBrowser: model.display.kind === "browser",
      useCode: false,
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
      // 结构化出参不再直接展示，只有 canonical display 声明的正文才渲染。
      useJSON: false,
      isHtml: false,
      searchList:
        model.display.kind === "deep_search"
          ? (model.display.sources ?? []).map((source) => ({
              name: source.title || "",
              url: source.link || "",
              pageContent: source.summary || "",
            }))
          : [],
      usePpt,
    };
  }, [item]);
};
