import { memo, useEffect, useRef } from "react";
import { SendIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import { dispatchAgentMessageSent } from "@/events/sessionEvents";
import { ToolDetailField } from "./ToolDetailField";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";
import {
  MessageTrack,
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";

type SendMessageToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
  /** 工具行所属会话（发送方）；缺失时不广播消息事件。 */
  sessionId?: string;
  /** 当前对话正在流式输出；历史回放不广播，避免旧消息在树上重演。 */
  streaming?: boolean;
};

export const SendMessageToolCall = memo(function SendMessageToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
  sessionId,
  streaming,
}: SendMessageToolCallProps) {
  const display = model.display.kind === "message" ? model.display : null;
  const isRunning = model.status === "running";
  const isFailed =
    model.status === "error" || display?.status?.toLowerCase() === "failed";
  const failureText = isFailed
    ? model.errorMessage ||
      display?.error ||
      display?.resultMessage ||
      display?.message ||
      ""
    : "";
  const hasDetails = Boolean(
    display?.to || display?.summary || display?.message
  );
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && hasDetails)
  );

  // 真实发送事件：流式中首次观察到这条 send_message 且未失败，才广播给
  // 集群树画光点。只确认「已发送」，不声称对方已读/已处理；失败不广播，
  // 历史回放（非流式）不广播，同一行只广播一次。
  const broadcastRef = useRef(false);
  const toAgentId = display?.to;
  useEffect(() => {
    if (
      broadcastRef.current ||
      !streaming ||
      !sessionId ||
      !toAgentId ||
      isFailed
    ) {
      return;
    }
    broadcastRef.current = true;
    dispatchAgentMessageSent({
      fromSessionId: sessionId,
      toAgentId,
      rowId: model.rowId,
    });
  }, [streaming, sessionId, toAgentId, isFailed, model.rowId]);

  if (!display) {
    return null;
  }

  return (
    <ToolRow
      status={isFailed ? "error" : model.status}
      icon={<SendIcon className="size-4 shrink-0" />}
      name={isRunning ? "正在发送消息" : "消息"}
      arg={display.summary || model.toolName || "send_message"}
      secondary={
        display.to ? (
          <span className="inline-flex min-w-0 items-center gap-2">
            <MessageTrack
              status={
                isFailed ? "error" : isRunning ? "running" : "ok"
              }
            />
            <span className="shrink-0">给</span>
            <code className="min-w-0 truncate font-mono">{display.to}</code>
          </span>
        ) : undefined
      }
      animateSummary={isRunning}
      statusTitle={isFailed ? failureText : undefined}
      open={open}
      expandable={hasDetails}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (hasDetails) setOpen((value) => !value);
      }}
    >
      <div className="cute-tool-detail px-3 py-3">
        <dl className="space-y-3">
          {display.to ? (
            <div className={TOOL_CONTENT_IN_CLASS} style={toolStaggerStyle(0)}>
              <ToolDetailField label="目标子智能体" value={display.to} mono />
            </div>
          ) : null}
          {display.summary ? (
            <div className={TOOL_CONTENT_IN_CLASS} style={toolStaggerStyle(1)}>
              <ToolDetailField label="摘要" value={display.summary} />
            </div>
          ) : null}
          {display.message ? (
            <div className={TOOL_CONTENT_IN_CLASS} style={toolStaggerStyle(2)}>
              <ToolDetailField label="消息正文" value={display.message} />
            </div>
          ) : null}
        </dl>
      </div>
    </ToolRow>
  );
});
