/**
 * 子 Agent 卡片的展示类型。
 *
 * <p>事实来源只有 canonical `subagent` 行（由 `toolCardModel` 投影）；
 * 旧任务树解析与 `resultMap` 猜测已删除。</p>
 */

export type SubAgentDisplay = {
  isAgent: boolean;
  description: string;
  subagentType: string;
  prompt: string;
  status: "running" | "completed" | "failed" | "cancelled" | "unknown";
  agentId: string;
  /**
   * 真实子会话 ID（`sub_{agentId}`）。
   * 非空表示该子 Agent 已落库为独立隐藏会话，右侧详情面板可据此订阅真实子会话流。
   */
  childSessionId: string;
  /** 子 Agent 本轮 run 的 requestId（父流 subagent_start 帧下发） */
  childRequestId: string;
  content: string;
  totalToolUseCount?: number;
  totalDurationMs?: number;
  totalTokens?: number;
  errorMsg: string;
  runInBackground: boolean;
  backgroundTaskId?: string;
  /** 子 Agent 直播文本（SSE subagent_progress kind=text） */
  liveText: string;
  /** Calling… / heartbeat 进度行 */
  progressLines: string[];
  elapsedMs?: number;
  /** 父流 subagent_end 帧带来的终态摘要（摘要行动态文案，不是完整结论） */
  summary: string;
};
