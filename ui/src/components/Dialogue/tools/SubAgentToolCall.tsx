import { memo } from "react";
import { BotIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import { resolveSubagentColorFromName } from "@/lib/subagentColors";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import type { ToolPreviewRef } from "@/conversation/render/toolPreviewRef";
import type { SubAgentDisplay } from "@/utils/chat/subagent";
import { ToolRow, type ToolRowStackPosition, type ToolRowStatus } from "./ToolRow";
import { toolLabel } from "./toolMeta";

type SubAgentCardModel = Extract<
  ToolCardModel,
  { presentation: { kind: "agent" } }
>;

type SubAgentToolCallProps = {
  model: SubAgentCardModel;
  previewRef: ToolPreviewRef;
  stackPosition?: ToolRowStackPosition;
  onOpenAgent?: (
    ref: ToolPreviewRef,
    model: SubAgentCardModel
  ) => void;
};

/** 子代理状态 → ToolRow 状态。唯一映射入口，避免摘要行与状态词各写一份。 */
function resolveSubAgentRowStatus(
  sub: SubAgentDisplay,
  toolStatus: ToolCardModel["status"]
): ToolRowStatus {
  if (sub.status === "failed") return "error";
  if (sub.status === "cancelled") return "suspended";
  if (sub.status === "running") return "running";
  if (toolStatus === "running") return "running";
  if (toolStatus === "error") return "error";
  if (toolStatus === "suspended") return "suspended";
  return "ok";
}

/**
 * 子智能体卡（对齐 ZCode `ToolCallBlocks/renderers/agent.tsx`）。
 *
 * ZCode 在这里是 `canToggle={false}` + 整行可点：**卡内永远不展开**，只保留一行摘要，
 * 完整过程统一从右侧详情面板看。源码注释把这条写成了产品边界：
 * 「Agent/Task 在父对话中只保留单行摘要；完整 child timeline 统一从右侧 tab / 手机抽屉查看，
 * 因此这里既不自动展开，也不提供手动展开入口。」
 *
 * 所以这里没有入参段也没有结果段 —— 子代理的 prompt 与输出都归 `AgentDetailPanel`。
 * 同步与后台（run_in_background）共用这一张卡，后台仅多一个「后台」chip。
 */
export const SubAgentToolCall = memo(function SubAgentToolCall({
  model,
  previewRef,
  stackPosition = "single",
  onOpenAgent,
}: SubAgentToolCallProps) {
  const sub = model.presentation.view;
  const toolCallId = model.toolCallId || model.rowId;

  const status = resolveSubAgentRowStatus(sub, model.status);

  const agentName = sub.subagentType || "";
  const agentColor = agentName ? resolveSubagentColorFromName(agentName) : null;

  /**
   * 行身份标识：并行派发多个子 Agent 时，旧版主文是实时进度行，
   * 三行经常同为「Calling …」分不清谁是谁。现在主文固定为任务
   * 摘要（description，缺失时取 prompt 首行），进度/终态摘要退到
   * 次级文本，chip 带短 ID——同名同任务也能靠 #xxxx 区分。
   */
  const lastProgressLine =
    sub.progressLines.length > 0
      ? sub.progressLines[sub.progressLines.length - 1]
      : "";
  const promptFirstLine =
    sub.prompt
      .split("\n")
      .map((line) => line.trim())
      .find(Boolean) ?? "";
  // prompt 里写了分工角度时把角度提出来当身份的一部分
  // （「角度：性能」「【视角】安全」这类派发写法）。
  const angleMatch = `${sub.description}\n${sub.prompt}`.match(
    /(?:【(?:角度|视角|分工)】|(?:角度|视角|分工)[:：])\s*([^\n，。；;]{1,16})/
  );
  const angle = angleMatch?.[1]?.trim() ?? "";
  const taskSummary = sub.description || promptFirstLine || sub.summary;
  const liveDetail =
    sub.status === "running"
      ? sub.liveText || lastProgressLine
      : sub.summary;
  const secondaryText =
    liveDetail && liveDetail !== taskSummary ? liveDetail : "";
  const shortIdSource = sub.agentId || sub.childSessionId || toolCallId;
  const shortId = shortIdSource
    ? `#${shortIdSource.replace(/[^a-zA-Z0-9]/g, "").slice(-4)}`
    : "";
  /**
   * 同步 / 后台是**同一张卡**（用户口径：异步不要另起一套视觉）。
   * 后台只在摘要行尾部挂一个静态 chip 做区分，运行细节统一走右上角「智能体」面板
   * 与右侧工作区的子智能体 tab —— 不在时间线里再铺一层过程盒子。
   */
  const backgroundChip = [sub.runInBackground ? "后台" : "", shortId]
    .filter(Boolean)
    .join(" · ");

  const openDetail = () => {
    onOpenAgent?.(previewRef, model);
  };

  return (
    <ToolRow
      status={status}
      icon={<BotIcon className="size-4" />}
      name={toolLabel("task")}
      kindDetail={
        agentName && agentColor ? (
          // 分离形态：子智能体名带着分支线自父行滑出，表示已分叉出去独立跑。
          <span className="cute-subagent-branch">
            <span className={cn("cute-agent-name", `is-${agentColor}`)}>
              {agentName}
            </span>
          </span>
        ) : undefined
      }
      separator={taskSummary ? "·" : undefined}
      arg={
        angle && !taskSummary.includes(angle)
          ? `【${angle}】${taskSummary}`
          : taskSummary || ""
      }
      secondary={
        secondaryText ? (
          <span
            key={secondaryText}
            className="cute-tool-row-secondary cute-subagent-live"
          >
            {secondaryText}
          </span>
        ) : undefined
      }
      chip={backgroundChip}
      // 失败原因走 ToolRow 的富提示卡（悬停「执行失败」看原文），不再往时间线里塞错误行
      statusTitle={sub.errorMsg || undefined}
      open={false}
      // ZCode `canToggle={false}`：卡内不可展开，摘要行本身就是打开详情面板的入口。
      expandable={false}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onOpenWorkspace={openDetail}
      rootData={{
        "data-testid": "agent-dispatch-card",
        "data-agent-tool-call-id": toolCallId || undefined,
        "data-agent-child-session-id": sub.childSessionId || undefined,
      }}
    />
  );
});
