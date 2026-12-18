import { memo, type ReactNode } from "react";
import {
  FileTextIcon,
  ImageIcon,
  SparklesIcon,
} from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import type { ToolDisplayFile } from "@/conversation/protocol/rows";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { ToolCallDetails } from "./ToolCallDetails";
import { ToolFileChip } from "./ToolFileChip";
import { normalizeToolName, toolLabel } from "./toolMeta";
import { useToolCardOpen } from "./useToolCardOpen";

type ArtifactsToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
  onOpenWorkspace?: () => void;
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

function fileGlyph(file: ToolDisplayFile): ReactNode {
  if (file.mime?.startsWith("image/")) {
    return <ImageIcon className="size-4 shrink-0" />;
  }
  return <FileTextIcon className="size-4 shrink-0" />;
}

export const ArtifactsToolCall = memo(function ArtifactsToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
  onOpenWorkspace,
}: ArtifactsToolCallProps) {
  const display = model.display.kind === "artifacts" ? model.display : null;
  const files = display?.files ?? [];
  const text = display?.text?.trim() ?? "";
  const expandable = files.length > 0 || Boolean(text);
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );

  if (!display) {
    return null;
  }

  return (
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
        {files.length > 0 ? (
          <div
            className="flex flex-wrap gap-x-4 gap-y-1.5 rounded-xl border border-border bg-panel px-3 py-2"
            data-testid="artifacts-file-list"
          >
            {files.map((file, index) => {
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
        {text ? (
          <pre
            className="max-h-64 overflow-auto whitespace-pre-wrap break-words rounded-xl border border-border bg-panel px-3 py-2 font-mono text-ui-sm leading-5 text-foreground-subtle"
            data-testid="artifacts-text"
          >
            {text}
          </pre>
        ) : null}
        <ToolCallDetails inputText={model.inputText} />
      </div>
    </ToolRow>
  );
});
