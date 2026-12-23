import { memo } from "react";
import { WandSparkles } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";
import {
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";

type SkillToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const SkillToolCall = memo(function SkillToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: SkillToolCallProps) {
  const display = model.display.kind === "skill" ? model.display : null;
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  const skillName = display?.name?.trim() || model.toolName || "技能";
  const skillArgs = display?.args?.trim() ?? "";
  const detailText = isError
    ? model.errorMessage || display?.output || ""
    : display?.output ?? "";
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded)
  );

  if (!display) {
    return null;
  }

  return (
    <ToolRow
      status={model.status}
      icon={<WandSparkles className="size-4 shrink-0" />}
      name={isRunning ? "正在运行技能" : "技能"}
      argNode={
        <span className="truncate font-mono text-foreground-subtlest">
          {skillName}
        </span>
      }
      secondary={
        skillArgs ? (
          <code className="truncate font-mono">{skillArgs}</code>
        ) : undefined
      }
      animateSummary={isRunning}
      statusTitle={isError ? detailText : undefined}
      open={open}
      expandable
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => setOpen((value) => !value)}
    >
      <div className="mb-2 space-y-3 cute-tool-detail px-3 py-3">
        <div className="space-y-1">
          <div className="flex flex-wrap items-center gap-2 text-ui-base text-foreground">
            <span className="text-foreground-subtle">技能</span>
            <code className="cute-skill-unfold rounded-md bg-surface px-2 py-1 font-mono text-ui-base text-foreground">
              {skillName}
            </code>
          </div>
          {skillArgs ? (
            <div
              className={`flex items-start gap-2 font-mono text-ui-base text-foreground ${TOOL_CONTENT_IN_CLASS}`}
              style={toolStaggerStyle(1)}
            >
              <span className="shrink-0 text-foreground-subtle">参数</span>
              <pre className="min-w-0 flex-1 whitespace-pre-wrap break-words text-foreground-subtle">
                {skillArgs}
              </pre>
            </div>
          ) : null}
        </div>

        {detailText ? (
          <pre
            className={`max-h-[6.25rem] overflow-auto whitespace-pre-wrap break-words font-mono text-ui-base text-foreground-subtle ${TOOL_CONTENT_IN_CLASS}`}
            style={toolStaggerStyle(2)}
          >
            {detailText}
          </pre>
        ) : !isRunning ? (
          <p className="font-mono text-ui-base text-foreground-subtle">
            没有输出。
          </p>
        ) : null}
      </div>
    </ToolRow>
  );
});
