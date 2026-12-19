import { memo } from "react";
import { MonitorIcon } from "lucide-react";
import type { DesktopHitlCardModel } from "@/conversation/render/hitlCardModel";
import { ToolDetailField } from "./ToolDetailField";
import { ToolRow, type ToolRowStackPosition, type ToolRowStatus } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";

type DesktopControlToolCallProps = {
  model: DesktopHitlCardModel;
  stackPosition?: ToolRowStackPosition;
};

function desktopRowStatus(model: DesktopHitlCardModel): ToolRowStatus {
  if (model.pending) return "running";
  if (model.done) return "ok";
  const status = model.status.toLowerCase();
  if (status.includes("cancel") || status.includes("stop")) return "suspended";
  return "error";
}

/**
 * 时间线里的只读桌面控制记录。
 *
 * 交互按钮只在底部 HITL dock 的 DesktopControlCard 出现；这里复用
 * ZCode ToolRow 风格，避免时间线与 dock 同时出现两张可操作卡片。
 */
export const DesktopControlToolCall = memo(function DesktopControlToolCall({
  model,
  stackPosition = "single",
}: DesktopControlToolCallProps) {
  const rowStatus = desktopRowStatus(model);
  const reason = model.reason.trim();
  const summary =
    reason ||
    (model.pending
      ? "等待你完成桌面操作"
      : model.done
        ? "用户已完成桌面操作"
        : "桌面操作已结束");
  const canExpand = Boolean(reason);
  const [open, setOpen] = useToolCardOpen(model.rowId, false);

  return (
    <ToolRow
      status={rowStatus}
      icon={<MonitorIcon className="size-4 shrink-0" />}
      name={model.pending ? "正在等待桌面操作" : "桌面控制"}
      arg={summary}
      animateSummary={model.pending}
      open={open}
      expandable={canExpand}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      rootData={{ "data-testid": "desktop-control-tool-row" }}
      onToggle={() => {
        if (canExpand) setOpen((value) => !value);
      }}
    >
      <div className="rounded-lg border border-border bg-panel px-4 py-3">
        <dl className="space-y-3">
          <ToolDetailField
            label="状态"
            value={
              model.pending
                ? "等待用户操作"
                : model.done
                  ? "已完成"
                  : "已结束"
            }
          />
          {reason ? <ToolDetailField label="说明" value={reason} /> : null}
        </dl>
      </div>
    </ToolRow>
  );
});
