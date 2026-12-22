import { memo, type ReactNode } from "react";
import {
  FileTextIcon,
  ImageIcon,
  SparklesIcon,
} from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import type { ToolDisplayFile } from "@/conversation/protocol/rows";
import { normalizeToolDisplayFile } from "@/utils/taskArtifacts";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { ToolFileChip } from "./ToolFileChip";
import { ToolOutputBlock } from "./ToolOutputBlock";
import { normalizeToolName, toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type ArtifactsToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
  onOpenWorkspace?: () => boolean | void;
  onOpenFile?: CHAT.OpenFileHandler;
};

function artifactGlyph(toolName: string): ReactNode {
  switch (normalizeToolName(toolName)) {
    case "image_generation":
    case "image_generation_tool":
    case "image_ocr":
      return <ImageIcon className="size-4 shrink-0" />;
    default:
      return <SparklesIcon className="size-4 shrink-0" />;
  }
}

function isImageGenerationTool(toolName: string): boolean {
  const name = normalizeToolName(toolName);
  return name === "image_generation" || name === "image_generation_tool";
}

function isImageFile(file: ToolDisplayFile): boolean {
  if (file.mime?.startsWith("image/")) {
    return true;
  }
  return /\.(png|jpe?g|webp|gif|bmp|svg)$/i.test(file.name || file.path || "");
}

function fileGlyph(file: ToolDisplayFile): ReactNode {
  return isImageFile(file) ? (
    <ImageIcon className="size-4 shrink-0" />
  ) : (
    <FileTextIcon className="size-4 shrink-0" />
  );
}

export const ArtifactsToolCall = memo(function ArtifactsToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
  onOpenWorkspace,
  onOpenFile,
}: ArtifactsToolCallProps) {
  const display = model.display.kind === "artifacts" ? model.display : null;
  const files = display?.files ?? [];
  const text = display?.text?.trim() ?? "";
  const imageTool = isImageGenerationTool(model.toolName);
  const imageFiles = files.filter((file) => isImageFile(file) && file.url);
  const showText = !imageTool && Boolean(text);
  const isError = model.status === "error";
  const showDetails = Boolean(model.inputText.trim());
  const expandable = Boolean(
    files.length > 0 || showText || isError || showDetails
  );
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );

  if (!display) {
    return null;
  }

  const openFile = (file: ToolDisplayFile) => {
    const preview = normalizeToolDisplayFile(file);
    if (preview && onOpenFile) {
      onOpenFile(preview);
      return;
    }
    if (file.url) {
      window.open(file.url, "_blank", "noopener,noreferrer");
    }
  };

  const nonImageFiles = files.filter((file) => !isImageFile(file) || !file.url);
  const showImageWindow = imageTool && (imageFiles.length > 0 || model.status === "running");

  return (
    <>
      <ToolRow
        status={model.status}
        icon={artifactGlyph(model.toolName)}
        name={toolLabel(model.toolName)}
        arg={display.summary || model.toolName}
        animateSummary={model.status === "running"}
        statusTitle={
          model.status === "error"
            ? model.errorMessage || model.outputText
            : undefined
        }
        open={open}
        expandable={expandable}
        stacked={stackPosition !== "single"}
        stackPosition={stackPosition}
        onToggle={() => {
          if (expandable) setOpen((value) => !value);
        }}
        onOpenWorkspace={onOpenWorkspace}
      >
        <div className="mb-2 space-y-3">
          {isError ? (
            <ToolOutputBlock
              lines={[]}
              errorText={model.errorMessage || model.outputText}
            />
          ) : null}
          {!imageTool && nonImageFiles.length > 0 ? (
            <div
              className="flex flex-wrap gap-x-4 gap-y-1.5 rounded-xl border border-border bg-panel px-3 py-2"
              data-testid="artifacts-file-list"
            >
              {nonImageFiles.map((file, index) => {
                const path = file.path || file.name || "";
                return (
                  <ToolFileChip
                    key={`${path}-${index}`}
                    path={path}
                    label={file.name}
                    icon={fileGlyph(file)}
                  />
                );
              })}
            </div>
          ) : null}
          {showText ? (
            <div
              className="whitespace-pre-wrap break-words rounded-xl border border-border bg-panel px-3 py-2 font-sans text-ui-base leading-6 text-foreground"
              data-testid="artifacts-text"
            >
              {text}
            </div>
          ) : null}
          <ToolCallDetails
            inputText={model.inputText}
            parameters={display.parameters}
          />
        </div>
      </ToolRow>
      {showImageWindow ? (
        <div
          className="mt-2 flex flex-wrap gap-2"
          data-testid="generated-image-strip"
        >
          {imageFiles.length > 0 ? (
            imageFiles.map((file, index) => (
              <button
                key={`${file.path || file.name || "image"}-${index}`}
                type="button"
                className="group relative size-28 overflow-hidden rounded-xl border border-border bg-panel transition-shadow hover:shadow-md"
                title={file.name || file.path || "生成图片"}
                onClick={() => openFile(file)}
              >
                <img
                  src={file.url}
                  alt={file.name || "生成图片"}
                  className="size-full object-cover"
                  loading="lazy"
                  decoding="async"
                  draggable={false}
                />
              </button>
            ))
          ) : (
            <div className="flex size-28 items-center justify-center rounded-xl border border-dashed border-border bg-panel text-ui-sm text-foreground-subtle">
              生成中…
            </div>
          )}
        </div>
      ) : null}
    </>
  );
});
