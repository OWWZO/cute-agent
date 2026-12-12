import { memo } from "react";
import { ToolIcon } from "@/lib/toolIcon";
import type { BrowserToolCardView } from "@/conversation/render/browserCardModel";

type BrowserToolCallProps = {
  view: BrowserToolCardView;
};

export const BrowserToolCall = memo(function BrowserToolCall({
  view,
}: BrowserToolCallProps) {
  return (
    <div className="mt-[8px]">
      {view.steps
        .filter((step) => step.status !== "completed")
        .map((step, index) => (
          <div key={`${step.goal}-${index}`}>
            <ToolIcon type="browser" className="size-4" />
            <div>
              <div>{view.action}</div>
              <div>{step.goal}</div>
            </div>
          </div>
        ))}
    </div>
  );
});
