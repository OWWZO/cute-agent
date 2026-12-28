import type { AgentToolCardModel, ToolCardStatus } from "@/conversation/render/toolCardModel";
import type { DockTaskItem } from "@/types/agentRuntime";
import type { SubAgentDisplay } from "@/utils/chat/subagent";

type RosterAgentSource = DockTaskItem & {
  toolCallId?: string;
  childSessionId?: string;
  childRequestId?: string;
};

function cardStatus(state: DockTaskItem["state"]): ToolCardStatus {
  switch (state) {
    case "run":
      return "running";
    case "fail":
      return "error";
    case "stopped":
      return "suspended";
    default:
      return "ok";
  }
}

function displayStatus(
  state: DockTaskItem["state"]
): "running" | "failed" | "cancelled" | "completed" {
  switch (state) {
    case "run":
      return "running";
    case "fail":
      return "failed";
    case "stopped":
      return "cancelled";
    default:
      return "completed";
  }
}

/**
 * 名册条目 → Agent 卡。父卡已被历史裁剪时，名册仍可凭 childSessionId
 * 下钻真实子会话，不需要合成一张旧任务卡再转回模型。
 */
export function rosterItemToAgentCardModel(
  item: RosterAgentSource
): AgentToolCardModel {
  const status = displayStatus(item.state);
  const view: SubAgentDisplay = {
    isAgent: true,
    description: item.name,
    subagentType: item.meta || "general-purpose",
    prompt: "",
    status,
    agentId: item.backgroundTaskId || item.id,
    childSessionId: item.childSessionId || "",
    childRequestId: item.childRequestId || "",
    content: item.summary || "",
    totalTokens: item.totalTokens,
    errorMsg: "",
    runInBackground: Boolean(item.runInBackground),
    backgroundTaskId: item.backgroundTaskId,
    liveText: "",
    progressLines: [],
    elapsedMs: undefined,
    summary: item.summary || "",
  };
  return {
    rowId: `subagent:${item.id}`,
    toolCallId: item.toolCallId || item.id,
    toolName: "agent",
    status: cardStatus(item.state),
    inputText: JSON.stringify({
      description: item.name,
      subagent_type: item.meta,
      run_in_background: Boolean(item.runInBackground),
    }),
    outputText: item.summary || "",
    output: [],
    display: {
      kind: "agent",
      agentId: item.id,
      childSessionId: item.childSessionId,
      status,
      summary: item.name,
    },
    errorMessage: "",
    truncated: false,
    inputTruncated: false,
    argsStreaming: false,
    showArgStream: false,
    presentation: {
      kind: "agent",
      view,
      meta: {
        rejectedDispatch: false,
        phase: null,
        nestedCount: 0,
      },
    },
  };
}
