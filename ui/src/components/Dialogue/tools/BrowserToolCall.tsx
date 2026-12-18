import { memo } from "react";
import { ToolIcon } from "@/lib/toolIcon";
import type { BrowserToolCardView } from "@/conversation/render/browserCardModel";
import { ToolRow, type ToolRowStatus } from "./ToolRow";

type BrowserToolCallProps = {
  view: BrowserToolCardView;
};

function stepStatus(status: string): ToolRowStatus {
  if (status === "completed" || status === "ok" || status === "done") {
    return "ok";
  }
  if (status === "failed" || status === "error") return "error";
  return "running";
}

/** 浏览器步骤与其它工具共用 ToolRow 行形态，完成步骤不消失、只变状态。 */
export const BrowserToolCall = memo(function BrowserToolCall({
  view,
}: BrowserToolCallProps) {
  if (view.steps.length === 0) return null;
  return (
    <div className="mt-2">
      {view.steps.map((step, index) => (
        <ToolRow
          key={`${step.goal}-${index}`}
          status={stepStatus(step.status)}
          icon={<ToolIcon type="browser" className="size-4" />}
          name={view.action || "浏览器"}
          arg={step.goal}
          expandable={false}
          stacked={view.steps.length > 1}
          stackPosition={
            view.steps.length <= 1
              ? "single"
              : index === 0
                ? "first"
                : index === view.steps.length - 1
                  ? "last"
                  : "middle"
          }
        />
      ))}
    </div>
  );
});
