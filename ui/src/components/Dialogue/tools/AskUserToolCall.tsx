import { memo, useEffect, useMemo } from "react";
import { HelpCircleIcon } from "lucide-react";
import type { AskUserHitlCardModel } from "@/conversation/render/hitlCardModel";
import { askUserRowStatus } from "@/conversation/render/askUserCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import {
  answerFor,
  askAnswerText,
} from "./askUserToolParse";
import { useToolCardOpen } from "./useToolCardOpen";

type AskUserToolCallProps = {
  model: AskUserHitlCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const AskUserToolCall = memo(function AskUserToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: AskUserToolCallProps) {
  const { questions, output, status, rawLines, hasNoAnswer, noAnswerText } = model;
  const rowStatus = askUserRowStatus(status);

  const summary = useMemo(() => {
    // 对齐 ZCode `renderers/ask-question.tsx`：摘要行不放问句 ——
    // 自动继续 → 提示文案；否则 → 「N 个问题」（原版 secondaryText）。
    if (rowStatus === "running") return "";
    if (hasNoAnswer) return noAnswerText;
    return `${questions.length} 个问题`;
  }, [rowStatus, hasNoAnswer, noAnswerText, questions.length]);

  const canExpand = output.recognized || rawLines.length > 0;
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && canExpand)
  );

  useEffect(() => {
    if (defaultExpanded && canExpand) setOpen(true);
  }, [defaultExpanded, canExpand, rawLines.length, status, setOpen]);

  return (
    <ToolRow
      status={rowStatus}
      icon={<HelpCircleIcon className="size-4" />}
      // ZCode 的 kindLabel 随运行态切换：正在询问 / 已询问
      name={rowStatus === "running" ? "正在询问" : "已询问"}
      arg={!open ? summary : ""}
      animateSummary={rowStatus === "running"}
      open={open}
      expandable={canExpand}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (canExpand) setOpen((v) => !v);
      }}
    >
      {output.recognized ? (
        // 对齐 ZCode `renderContent`：**只渲染题干 + 答案文本**，不铺选项列表。
        // 容器是 `ml-2 space-y-2 border-l pl-3.5` 的左侧导轨，每题 `space-y-1`。
        <div className="ml-2 flex flex-col gap-2 border-l border-border pl-3.5 text-ui-base">
          {questions.length === 0 ? (
            <p className="text-ui-base leading-5 text-foreground-subtle">
              {noAnswerText}
            </p>
          ) : (
            questions.map((q, qi) => (
              <div key={`${q.question}-${qi}`} className="flex flex-col gap-1">
                <p className="text-ui-base font-medium leading-5 text-foreground">
                  {q.question}
                </p>
                <p className="text-ui-base leading-5 text-foreground-subtle">
                  {askAnswerText(
                    q,
                    answerFor(output.answers, q.question, qi),
                    noAnswerText
                  )}
                </p>
              </div>
            ))
          )}
        </div>
      ) : (
        <div className="rounded-[10px] border border-border bg-surface px-3 py-2 font-mono text-ui-base whitespace-pre-wrap break-words">
          {rawLines.map((line, i) => (
            <div key={`${i}-${line.slice(0, 12)}`}>{line}</div>
          ))}
        </div>
      )}
    </ToolRow>
  );
});
