import { describe, expect, it } from "vitest";

import {
  applyStopAcceptedToChatList,
  applyGuardError,
  claimTurnSettledRefresh,
  createConversationDraftController,
  isContentlessRunChat,
  isSessionControlPackage,
  isChatSettledByCanonical,
  readContextUsage,
  replaceChatAtIndex,
  resolveLatestContextUsage,
  settleContextUsage,
  shouldOpenSessionControlStream,
} from "./useConversationStream";
import {
  planEmptyStreamClose,
  planFollowIdleReplay,
  planObservationClose,
  planRootResultLoading,
  resolveFollowInitialEventSeq,
  resolveRunReplayState,
  shouldMarkStreamGap,
} from "./stream/plans";
import { resolveActionPanelVisibility } from "./streamState";
import { parseAgentAnswer } from "@/utils/sseParsers";

describe("useConversationStream helpers", () => {
  it("canonical 已确认同一 requestId 收口后，旧 RUNNING 壳不再阻止新轮次", () => {
    const staleShell = {
      requestId: "req-1",
      loading: true,
      metrics: { status: "RUNNING" },
    } as unknown as CHAT.ChatItem;

    expect(
      isChatSettledByCanonical({
        chat: staleShell,
        canonicalRunSettled: true,
        canonicalRequestIds: ["req-1"],
        followRequestIds: ["req-1"],
        activeRequestId: "req-1",
      })
    ).toBe(true);
    expect(
      isChatSettledByCanonical({
        chat: staleShell,
        canonicalRunSettled: false,
        canonicalRequestIds: ["req-1"],
        activeRequestId: "req-1",
      })
    ).toBe(false);
    expect(
      isChatSettledByCanonical({
        chat: staleShell,
        canonicalRunSettled: true,
        canonicalRequestIds: ["req-1"],
        activeRequestId: "req-2",
      })
    ).toBe(false);
  });

  it("停止请求被接受后立即清掉本轮 busy 态", () => {
    const running = {
      requestId: "req-stop",
      loading: true,
      tip: "正在停止…",
      metrics: { status: "RUNNING" },
    } as unknown as CHAT.ChatItem;
    const other = { requestId: "req-other", loading: true } as unknown as CHAT.ChatItem;

    const next = applyStopAcceptedToChatList([running, other], "req-stop");

    expect(next).not.toBeNull();
    expect(next?.[0].loading).toBe(false);
    expect(next?.[0].metrics?.status).toBe("STOPPED");
    expect(next?.[0].tip).toBe("正在同步停止结果…");
    // 其他轮次保持原引用，停止不能顺带清掉别的会话状态。
    expect(next?.[1]).toBe(other);
  });

  it("停止请求命中不到本轮时不做伪更新", () => {
    const other = { requestId: "req-other", loading: true } as unknown as CHAT.ChatItem;

    expect(applyStopAcceptedToChatList([other], "req-stop")).toBeNull();
    expect(other.loading).toBe(true);
  });

  it("流式更新只替换命中下标，其他轮次保持原引用", () => {
    const first = { requestId: "req-1" };
    const second = { requestId: "req-2" };
    const original = [first, second];
    const updated = { requestId: "req-2", response: "新的" };
    const next = replaceChatAtIndex(original, 1, updated);

    expect(next).not.toBe(original);
    expect(next[0]).toBe(first);
    expect(next[1]).toBe(updated);
    expect(next).toHaveLength(2);
  });

  it("同一 requestId 的 finished 只认领一次刷新", () => {
    const settled = new Set<string>();

    expect(claimTurnSettledRefresh("req-1", settled)).toBe(true);
    expect(claimTurnSettledRefresh("req-1", settled)).toBe(false);
    expect(claimTurnSettledRefresh("", settled)).toBe(false);
  });

  it("长会话的结算去重记录有容量上限", () => {
    const settled = new Set<string>();
    for (let index = 0; index < 130; index += 1) {
      expect(claimTurnSettledRefresh(`req-${index}`, settled)).toBe(true);
    }
    expect(settled.size).toBeLessThanOrEqual(128);
    expect(claimTurnSettledRefresh("req-129", settled)).toBe(false);
  });

  it("空壳 chat 判定为可全量重放，带内容的 chat 不重放", () => {
    // 历史 hydrate 的 summary 壳：全部内容字段为空。
    const shell = {
      requestId: "req-1",
      response: "",
      conclusion: undefined,
      multiAgent: { tasks: [] },
      timeline: [],
    } as unknown as CHAT.ChatItem;
    expect(isContentlessRunChat(shell)).toBe(true);
    expect(isContentlessRunChat(undefined)).toBe(true);

    // 账本回放灌过工具卡 / 有结论 / 有计划 → 不允许再全量重放（会重复挂卡）。
    const withCards = {
      ...shell,
      tasks: [[{ messageType: "tool_call" }]],
    } as unknown as CHAT.ChatItem;
    expect(isContentlessRunChat(withCards)).toBe(false);

    const withConclusion = {
      ...shell,
      conclusion: { result: "x" }
    } as unknown as CHAT.ChatItem;
    expect(isContentlessRunChat(withConclusion)).toBe(false);

    const withPlan = {
      ...shell,
      plan: { title: "p" },
    } as unknown as CHAT.ChatItem;
    expect(isContentlessRunChat(withPlan)).toBe(false);

    const withTimeline = {
      ...shell,
      timeline: [{}]
    } as unknown as CHAT.ChatItem;
    expect(isContentlessRunChat(withTimeline)).toBe(false);
  });

  it("空 conclusion 对象仍视为无内容的 summary 壳", () => {
    const shell = {
      requestId: "req-1",
      response: "",
      conclusion: { messageType: "result", result: "" },
      multiAgent: { tasks: [] },
      timeline: [],
    } as unknown as CHAT.ChatItem;

    expect(isContentlessRunChat(shell)).toBe(true);
  });

  it("全量回放期间序号跳档不按丢包处理", () => {
    expect(
      shouldMarkStreamGap({
        acceptReplayedHistory: true,
        isTargetFrame: true,
        lastEventSeq: 9,
        eventSeq: 100,
      })
    ).toBe(false);
  });

  it("实时续接仍会检测真正的序号跳档", () => {
    expect(
      shouldMarkStreamGap({
        acceptReplayedHistory: false,
        isTargetFrame: true,
        lastEventSeq: 9,
        eventSeq: 100,
      })
    ).toBe(true);
    expect(
      shouldMarkStreamGap({
        acceptReplayedHistory: false,
        isTargetFrame: false,
        lastEventSeq: 9,
        eventSeq: 100,
      })
    ).toBe(false);
  });

  it("续接使用本次实际应用到的游标，而不是刷新前的旧水位", () => {
    expect(
      resolveFollowInitialEventSeq({
        acceptReplayedHistory: false,
        appliedCursor: 9,
        storedCursor: 1200,
      })
    ).toBe(9);
    expect(
      resolveFollowInitialEventSeq({
        acceptReplayedHistory: false,
        storedCursor: 1200,
      })
    ).toBe(1200);
    expect(
      resolveFollowInitialEventSeq({
        acceptReplayedHistory: true,
        appliedCursor: 9,
        storedCursor: 1200,
      })
    ).toBe(0);
  });

  it("会话级控制帧不依赖 requestId 路由", () => {
    expect(isSessionControlPackage("heartbeat")).toBe(true);
    expect(isSessionControlPackage("follow_pending")).toBe(true);
    expect(isSessionControlPackage("follow_idle")).toBe(true);
    expect(isSessionControlPackage("run_wake")).toBe(true);
    expect(isSessionControlPackage("run_wake_failed")).toBe(true);
    expect(isSessionControlPackage("workspace_file")).toBe(true);
    expect(isSessionControlPackage("result")).toBe(false);
  });

  it("新会话首条消息落库前不建常驻控制流", () => {
    expect(
      shouldOpenSessionControlStream({
        readOnly: false,
        sessionId: "draft-session",
        hasChats: true,
        unpersisted: true,
      })
    ).toBe(false);
    expect(
      shouldOpenSessionControlStream({
        readOnly: false,
        sessionId: "persisted-session",
        hasChats: true,
        unpersisted: false,
      })
    ).toBe(true);
    expect(
      shouldOpenSessionControlStream({
        readOnly: false,
        sessionId: "persisted-session",
        hasChats: false,
        unpersisted: false,
      })
    ).toBe(false);
    expect(
      shouldOpenSessionControlStream({
        readOnly: false,
        sessionId: "persisted-session",
        hasChats: true,
        unpersisted: false,
        canonicalOnly: true,
      })
    ).toBe(false);
  });

  it("新任务沿用上一轮最近的真实上下文快照", () => {
    const usage = {
      max: 200000,
      promptTokens: 24000,
      used: 24000,
      source: "measured" as const,
    };
    const result = resolveLatestContextUsage([
      { contextUsage: usage } as CHAT.ChatItem,
      {} as CHAT.ChatItem,
      { contextUsage: { max: 200000 } } as CHAT.ChatItem,
    ]);

    expect(result).toEqual({ ...usage, carried: true });
    expect(result).not.toBe(usage);
  });

  it("没有实测 prompt_tokens 时沿用估算占用", () => {
    expect(
      resolveLatestContextUsage([
        {
          contextUsage: { max: 200000, used: 12000, source: "estimate" },
        } as CHAT.ChatItem,
      ])
    ).toEqual({
      max: 200000,
      used: 12000,
      source: "estimate",
      carried: true,
    });
  });

  it("context_usage 的实测帧刷新上下文占用", () => {
    expect(
      readContextUsage({
        messageType: "context_usage",
        max: 200000,
        promptTokens: 45678,
        sys: 1200,
        tools: 3600,
        history: 40878,
      })
    ).toEqual({
      max: 200000,
      promptTokens: 45678,
      used: 45678,
      source: "measured",
      sys: 1200,
      tools: 3600,
      history: 40878,
    });
  });

  it("context_usage 的实测帧把 completion 计入 used 并透传 breakdown", () => {
    expect(
      readContextUsage({
        messageType: "context_usage",
        max: 200000,
        promptTokens: 45678,
        completionTokens: 500,
        used: 46178,
        breakdown: [
          { source: "messages", chars: 400, tokens: 500 },
          { source: "system_prompt", chars: 600, tokens: 700 },
        ],
        method: "measured",
        confidence: "low",
        tokenizer: "zcode.estimateTokens.v1",
      })
    ).toEqual({
      max: 200000,
      promptTokens: 45678,
      completionTokens: 500,
      used: 46178,
      source: "measured",
      method: "measured",
      confidence: "low",
      tokenizer: "zcode.estimateTokens.v1",
      breakdown: [
        { source: "messages", chars: 400, tokens: 500 },
        { source: "system_prompt", chars: 600, tokens: 700 },
      ],
    });
  });

  it("context_usage 的 estimate 帧生成估算快照", () => {
    expect(
      readContextUsage({
        messageType: "context_usage",
        max: 200000,
        used: 30000,
        sys: 1200,
        tools: 3600,
        history: 25200,
      })
    ).toEqual({
      max: 200000,
      used: 30000,
      source: "estimate",
      sys: 1200,
      tools: 3600,
      history: 25200,
    });
  });

  it("同一轮实测值不被估算帧覆盖，继承的旧快照允许替换", () => {
    const measured = {
      max: 200000,
      promptTokens: 45678,
      used: 45678,
      source: "measured" as const,
    };
    const estimate = {
      max: 200000,
      used: 30000,
      source: "estimate" as const,
    };

    expect(settleContextUsage(measured, estimate)).toBe(measured);
    expect(
      settleContextUsage({ ...measured, carried: true }, estimate)
    ).toBe(estimate);
  });

  it("非 context_usage 事件不生成上下文占用", () => {
    expect(
      readContextUsage({ messageType: "agent_stream", promptTokens: 100 })
    ).toBeUndefined();
  });

  it("guard error 应把控制状态收口为 FAILED", () => {
    const currentChat = {
      requestId: "req-1",
      loading: true,
      multiAgent: { tasks: [] },
      metrics: {},
    } as unknown as CHAT.ChatItem;

    const next = applyGuardError(currentChat, "当前请求处理失败，请稍后重试");

    expect(next.loading).toBe(false);
    expect(next.metrics?.status).toBe("FAILED");
    expect(next.tip).toBe("当前请求处理失败，请稍后重试");
  });

  it("存在 plan 但没有产物 task 时不自动打开右侧工作区", () => {
    expect(resolveActionPanelVisibility({ taskList: [] })).toBe(false);
  });

  it("heartbeat 包在缺少 resultMap 时也应被正常解析", () => {
    const result = parseAgentAnswer({
      status: "success",
      packageType: "heartbeat",
      finished: false,
      response: "",
      responseAll: "",
      useTimes: 0,
      useTokens: 0,
      responseType: "text",
      encrypted: false,
      errorMsg: "",
    });

    expect(result.packageType).toBe("heartbeat");
    expect(result.resultMap).toEqual({});
  });

  it("result 包的 errorMsg 为 null 时也应被正常解析", () => {
    const result = parseAgentAnswer({
      status: "running",
      packageType: "result",
      finished: false,
      response: "",
      responseAll: "",
      useTimes: 0,
      useTokens: 0,
      responseType: "text",
      encrypted: false,
      errorMsg: null,
      resultMap: {
        eventData: {
          messageOrder: 1,
          messageType: "task",
          messageId: "msg-1",
          taskId: "task-1",
          taskOrder: 1,
          resultMap: {
            messageType: "agent_stream",
            result: "正在处理",
          },
        },
      },
    });

    expect(result.errorMsg).toBe("");
    expect(result.resultMap.eventData).toBeDefined();
  });

  it("旧 turn 的 replace 不得覆盖后追加的新消息", () => {
    let latest: CHAT.ConversationHistory = {
      id: "c1",
      sessionId: "s1",
      chatList: [
        {
          requestId: "req-old",
          query: "先跑后台"
        } as CHAT.ChatItem,
      ],
    } as unknown as CHAT.ConversationHistory;
    const controller = createConversationDraftController<CHAT.ChatItem>(
      "c1",
      latest,
      (_id, next) => {
        latest = next;
      },
      () => latest
    );

    latest = {
      ...latest,
      chatList: [
        latest.chatList[0],
        {
          requestId: "req-new",
          query: "第二句"
        } as CHAT.ChatItem,
      ],
    };

    const next = controller.replaceLastItem({
      requestId: "req-old",
      query: "先跑后台",
      conclusion: { messageType: "result" },
    } as CHAT.ChatItem);

    expect(next.chatList.map((item) => item.requestId)).toEqual([
      "req-old",
      "req-new",
    ]);
    expect(next.chatList[0].conclusion?.messageType).toBe("result");
    expect(next.chatList[1].query).toBe("第二句");
  });

  it("replace 同一 requestId 不得追加出重复 turn", () => {
    let latest: CHAT.ConversationHistory = {
      id: "c1",
      sessionId: "s1",
      chatList: [
        {
          requestId: "req-old",
          query: "先跑后台"
        } as CHAT.ChatItem,
        {
          requestId: "req-old",
          query: "重复副本"
        } as CHAT.ChatItem,
        {
          requestId: "req-new",
          query: "第二句"
        } as CHAT.ChatItem,
      ],
    } as CHAT.ConversationHistory;
    const controller = createConversationDraftController<CHAT.ChatItem>(
      "c1",
      latest,
      (_id, next) => {
        latest = next;
      },
      () => latest
    );

    const next = controller.replaceLastItem({
      requestId: "req-old",
      query: "先跑后台",
      conclusion: { messageType: "result" },
    } as CHAT.ChatItem);

    expect(next.chatList.map((item) => item.requestId)).toEqual([
      "req-old",
      "req-new",
    ]);
  });

  it("续跑首帧可按 Run A requestId 替换，并让后续事件按 Run B requestId 更新", () => {
    let latest: CHAT.ConversationHistory = {
      id: "c1",
      sessionId: "s1",
      chatList: [
        {
          requestId: "run-a",
          query: "需要确认",
          loading: false,
          metrics: { status: "WAITING_INPUT" },
        } as CHAT.ChatItem,
      ],
    } as CHAT.ConversationHistory;
    const controller = createConversationDraftController<CHAT.ChatItem>(
      "c1",
      latest,
      (_id, next) => {
        latest = next;
      },
      () => latest
    );

    const resumed = controller.replaceItem(
      {
        requestId: "resume-b",
        query: "需要确认",
        loading: true,
        tip: "正在推进任务…",
        metrics: { status: "RUNNING" },
      } as CHAT.ChatItem,
      "run-a"
    );
    controller.commit(resumed);

    expect(latest.chatList.map((item) => item.requestId)).toEqual(["resume-b"]);
    expect(latest.chatList[0].metrics?.status).toBe("RUNNING");

    const next = controller.replaceLastItem({
      requestId: "resume-b",
      query: "需要确认",
      loading: false,
      conclusion: {
        messageType: "result",
        result: "已完成",
      },
      metrics: { status: "SUCCESS" },
    } as CHAT.ChatItem);

    expect(next.chatList).toHaveLength(1);
    expect(next.chatList[0].requestId).toBe("resume-b");
    expect(next.chatList[0].conclusion?.result).toBe("已完成");
  });

  it("SUCCESS replay 会清除 HITL 等待状态", () => {
    const conversation = {
      id: "c1",
      sessionId: "s1",
      chatList: [
        {
          sessionId: "s1",
          requestId: "resume-b",
          query: "需要确认",
          loading: true,
          tip: "需要你的帮助",
          multiAgent: { tasks: [] },
          metrics: { status: "RUNNING" },
        } as unknown as CHAT.ChatItem,
      ],
    } as CHAT.ConversationHistory;

    const { chat, status } = resolveRunReplayState(conversation, {
      requestId: "resume-b",
      status: "SUCCESS",
      queryText: "需要确认",
      finalSummaryText: "完成",
      replayFrames: [],
    });

    expect(status).toBe("SUCCESS");
    expect(chat?.loading).toBe(false);
    expect(chat?.metrics?.status).toBe("SUCCESS");
    expect(chat?.tip).not.toBe("需要你的帮助");
  });

  it("released 或已经看到 follow_idle 时不写断开文案、不重连", () => {
    expect(
      planObservationClose({
        released: true,
        sawFollowIdle: false,
        chatRunning: true,
      })
    ).toEqual({
      writeDisconnectHint: false,
      reconnect: false
    });
    expect(
      planObservationClose({
        released: false,
        sawFollowIdle: true,
        chatRunning: true,
      })
    ).toEqual({
      writeDisconnectHint: false,
      reconnect: false
    });
  });

  it("没看到 follow_idle、仍在跑、且不是 released 时才写文案并重连", () => {
    expect(
      planObservationClose({
        released: false,
        sawFollowIdle: false,
        chatRunning: true,
      })
    ).toEqual({
      writeDisconnectHint: true,
      reconnect: true
    });
    expect(
      planObservationClose({
        released: false,
        sawFollowIdle: false,
        chatRunning: false,
      })
    ).toEqual({
      writeDisconnectHint: false,
      reconnect: false
    });
  });

  it("follow_idle 只有明确终态才停止，账本仍为 RUNNING 时继续重连", () => {
    expect(planFollowIdleReplay("SUCCESS")).toBe("stop");
    expect(planFollowIdleReplay("FAILED")).toBe("stop");
    expect(planFollowIdleReplay("STOPPED")).toBe("stop");
    expect(planFollowIdleReplay("TIMEOUT")).toBe("stop");
    expect(planFollowIdleReplay("WAITING_INPUT")).toBe("stop");
    expect(planFollowIdleReplay("RUNNING")).toBe("reconnect");
    expect(planFollowIdleReplay("UNKNOWN")).toBe("reconnect");
  });

  it("空流断开走账本回放收口，收到过帧才允许续绑重连", () => {
    // 回归：后端已无投影时前端曾按退避无限重挂，且永不回查账本，
    // 导致 AskUserQuestion 回答后 UI 永久停在「工作中」。
    expect(planEmptyStreamClose({ sawAnyFrame: false })).toBe("replay");
    expect(planEmptyStreamClose({ sawAnyFrame: true })).toBe("reconnect");
  });

  it("根 result 到达即收口 loading，finished 同帧也允许主路径收口", () => {
    // 主 Agent React 循环结束后本轮即结束；后台子 Agent 的状态只属于父工具卡。
    expect(
      planRootResultLoading({
        isRootResult: true,
        finished: false,
      })
    ).toBe("settle");
    expect(
      planRootResultLoading({
        isRootResult: true,
        finished: true,
      })
    ).toBe("settle");
    expect(
      planRootResultLoading({
        isRootResult: false,
        finished: false,
      })
    ).toBe("keep");
    expect(
      planRootResultLoading({
        isRootResult: false,
        finished: true,
      })
    ).toBe("keep");
  });

  it("后台任务结算帧属于会话控制帧，不参与主 run 路由", () => {
    expect(isSessionControlPackage("background_task_settled")).toBe(true);
  });

  it("空流收口后账本 SUCCESS 会把 loading 归位", () => {
    const conversation = {
      id: "c1",
      sessionId: "s1",
      chatList: [
        {
          sessionId: "s1",
          requestId: "resume-b",
          query: "需要确认",
          loading: true,
          multiAgent: { tasks: [] },
          metrics: { status: "RUNNING" },
        } as unknown as CHAT.ChatItem,
      ],
    } as CHAT.ConversationHistory;

    const { chat, status } = resolveRunReplayState(conversation, {
      requestId: "resume-b",
      status: "SUCCESS",
      queryText: "需要确认",
      finalSummaryText: "完成",
      replayFrames: [],
    });

    expect(planEmptyStreamClose({ sawAnyFrame: false })).toBe("replay");
    expect(planFollowIdleReplay(status)).toBe("stop");
    expect(chat?.loading).toBe(false);
    expect(chat?.metrics?.status).toBe("SUCCESS");
  });
});
