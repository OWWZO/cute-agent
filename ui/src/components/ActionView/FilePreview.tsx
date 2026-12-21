import { memo } from "react";
import { cn } from "@/lib/utils";
import type { WorkspaceItem } from "@/conversation/render/workspaceItem";
import { normalizeToolDisplayFile } from "@/utils/taskArtifacts";
import { findWorkspaceFileByPath } from "./workspaceFiles";
import ActionPanel from "../ActionPanel";

export function resolveFilePreviewPrimaryFile(
  item: WorkspaceItem,
  files?: CHAT.TFile[]
): CHAT.TFile | undefined {
  const primaryPath = item.files[0]?.path || primaryPathOf(item);
  const catalogFile = primaryPath
    ? findWorkspaceFileByPath(files, primaryPath)
    : undefined;
  if (catalogFile) {
    return catalogFile;
  }
  if (item.display.kind !== "artifacts") {
    return undefined;
  }
  const displayFile = item.display.files?.find((file) => Boolean(file?.url));
  return normalizeToolDisplayFile(displayFile) ?? undefined;
}

/**
 * 任务预览 tab 的内容。
 *
 * <p>输入只有 canonical `WorkspaceItem`；主文件由宿主给出的会话文件清单按
 * `display.path` 映射，面板不再猜 URL、也不再读旧任务。</p>
 */
const FilePreview: React.FC<{
  item?: WorkspaceItem;
  /** 会话文件清单：主文件的真实 URL 从这里解析。 */
  files?: CHAT.TFile[];
  /** 同一轮工具调用记录：问数面板据此推导阶段与尝试序号。 */
  peerItems?: WorkspaceItem[];
  /** DeepSearch 章节 tab 的定位；只影响右侧面板选取哪一章。 */
  chapterId?: string;
  className?: string;
}> = memo(({ item, files, peerItems, chapterId, className }) => {
  if (!item) {
    return null;
  }

  const primaryFile = resolveFilePreviewPrimaryFile(item, files);

  return (
    <div className={cn("flex h-full flex-col", className)}>
      <div className="flex-1 overflow-hidden">
        <ActionPanel
          className="h-full"
          item={item}
          artifactFiles={files}
          peerItems={peerItems}
          primaryFile={primaryFile as CHAT.TFile | undefined}
          chapterId={chapterId}
        />
      </div>
    </div>
  );
});

function primaryPathOf(item: WorkspaceItem): string {
  const display = item.display;
  if (display.kind === "file_diff" || display.kind === "read") {
    return display.path || "";
  }
  return "";
}

FilePreview.displayName = "FilePreview";

export default FilePreview;
