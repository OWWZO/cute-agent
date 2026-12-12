import { memo, useEffect, useMemo } from "react";
import { HelpCircleIcon } from "lucide-react";
import type { AskUserHitlCardModel } from "@/conversation/render/hitlCardModel";
import {
  askUserCardModelFromTask,
  askUserRowStatus,
  EMPTY_ASK_USER_VIEW,
} from "@/conversation/render/askUserCardModel";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import {
  answerFor,
  askAnswerText,
} from "./askUserToolParse";
import { useToolCardOpen } from "./useToolCardOpen";

type AskUserToolCallProps = {
  tool?: CHAT.Task;
  model?: AskUserHitlCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const AskUserToolCall = memo(function AskUserToolCall({
  tool,
  model,
  stackPosition = "single",
  defaultExpanded,
}: AskUserToolCallProps) {
  const view =
    model ?? (tool ? askUserCardModelFromTask(tool) : EMPTY_ASK_USER_VIEW);
  const { questions, output, status, rawLines, hasNoAnswer, noAnswerText } = view;

  const summary = useMemo(() => {
    // 对齐 ZCode `renderers/ask-question.tsx`：摘要行不放问句 ——
    // 自动继续 → 提示文案；否则 → 「N 个问题」（原版 secondaryText）。
    if (askUserRowStatus(status) === "running") return "";
    if (hasNoAnswer) return noAnswerText;
    return `${questions.length} 个问题`;
  }, [status, hasNoAnswer, noAnswerText, questions.length]);

  const canExpand = output.recognized || rawLines.length > 0;
  const [open, setOpen] = useToolCardOpen(
    view.rowId,
    Boolean(defaultExpanded && canExpand)
  );

  useEffect(() => {
    if (defaultExpanded && canExpand) setOpen(true);
  }, [defaultExpanded, canExpand, rawLines.length, status, setOpen]);

  return (
    <ToolRow
      status={askUserRowStatus(status)}
      icon={<HelpCircleIcon className="size-4" />}
      // ZCode 的 kindLabel 随运行态切换：正在询问 / 已询问
      name={askUserRowStatus(status) === "running" ? "正在询问" : "已询问"}
      arg={!open ? summary : ""}
      animateSummary={askUserRowStatus(status) === "running"}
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
        <div className="kimi-au-list">
          {questions.length === 0 ? (
            <p className="kimi-au-answer">{noAnswerText}</p>
          ) : (
            questions.map((q, qi) => (
              <div key={`${q.question}-${qi}`} className="kimi-au-block">
                <p className="kimi-au-qtext">{q.question}</p>
                <p className="kimi-au-answer">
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
        <div className="kimi-tool-detail kimi-tool-detail-code kimi-au-raw">
          {rawLines.map((line, i) => (
            <div key={`${i}-${line.slice(0, 12)}`}>{line}</div>
          ))}
        </div>
      )}
    </ToolRow>
  );
});
