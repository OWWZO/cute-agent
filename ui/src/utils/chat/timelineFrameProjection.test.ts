import { describe, expect, it } from "vitest";

import type { ConversationReplayFrame } from "@/services/agentConversation";
import { resolveTaskToolStatus } from "@/components/Dialogue/tools/toolTaskAdapter";
import { applyTimelineFrameToChat } from "./timelineFrameProjection";

function createChat(overrides: Partial<CHAT.ChatItem> = {}): CHAT.ChatItem {
  return {
    sessionId: "s1",
    requestId: "r1",
    query: "q",
    files: [],
    loading: false,
    tasks: [],
    timeline: [],
    multiAgent: { tasks: [] },
    ...overrides,
  } as CHAT.ChatItem;
}

function frame(overrides: Partial<ConversationReplayFrame> = {}): ConversationReplayFrame {
  return {
    reqId: "r1",
    status: "success",
    finished: true,
    itemId: "tool:call-1",
    resultMap: {},
    ...overrides,
  } as ConversationReplayFrame;
}

/** 修复前的回放信封：有 toolName、没有 status，也没有 errorMsg。 */
function legacyToolEventData(overrides: Record<string, unknown> = {}): MESSAGE.EventData {
  return {
    taskId: "t1",
    messageType: "task",
    messageId: "m1",
    resultMap: {
      messageType: "tool_call",
      toolName: "workspace_write",
      toolCallId: "call-1",
      isFinal: true,
      ...overrides,
    },
  } as unknown as MESSAGE.EventData;
}

function latestTool(chat: CHAT.ChatItem): CHAT.Task {
  const groups = chat.multiAgent?.tasks || [];
  const flat = groups.flat();
  expect(flat.length).toBeGreaterThan(0);
  return flat[flat.length - 1] as CHAT.Task;
}

/** buildTaskFromEventData 会把 resultMap 平铺到 task 顶层，status 不在 resultMap 里。 */
function taskStatus(task: CHAT.Task): string | undefined {
  return (task as unknown as { status?: string }).status;
}

const options = {
  allowLegacyResult: false,
  settleResultMetadata: false,
  clearCanonicalProcessConclusion: false,
};

describe("旧历史帧的失败态兜底", () => {
  it("itemStatus=FAILED 且 payload 无 status 时，卡片按失败渲染", () => {
    const chat = createChat();

    applyTimelineFrameToChat(
      chat,
      frame({ itemStatus: "FAILED" }),
      legacyToolEventData(),
      options
    );

    expect(resolveTaskToolStatus(latestTool(chat))).toBe("error");
  });

  it("status=failed 的旧帧同样按失败渲染", () => {
    const chat = createChat();

    applyTimelineFrameToChat(
      chat,
      frame({ status: "failed" }),
      legacyToolEventData(),
      options
    );

    expect(resolveTaskToolStatus(latestTool(chat))).toBe("error");
  });

  it("超时归入失败态", () => {
    const chat = createChat();

    applyTimelineFrameToChat(
      chat,
      frame({ status: "timeout" }),
      legacyToolEventData(),
      options
    );

    expect(resolveTaskToolStatus(latestTool(chat))).toBe("error");
  });

  it("itemStatus=CANCELLED 映射为 cancelled，不误判成失败", () => {
    const chat = createChat();

    applyTimelineFrameToChat(
      chat,
      frame({ itemStatus: "CANCELLED" }),
      legacyToolEventData(),
      options
    );

    const task = latestTool(chat);
    // buildTaskFromEventData 会把 resultMap 平铺到 task 顶层，状态以顶层为准。
    expect(taskStatus(task)).toBe("cancelled");
    expect(resolveTaskToolStatus(task)).toBe("ok");
  });
});

describe("兜底不越权", () => {
  it("payload 已有 status 时以 payload 为准，不被帧状态覆盖", () => {
    const chat = createChat();

    applyTimelineFrameToChat(
      chat,
      frame({ itemStatus: "FAILED" }),
      legacyToolEventData({ status: "success" }),
      options
    );

    const task = latestTool(chat);
    expect(taskStatus(task)).toBe("success");
    expect(resolveTaskToolStatus(task)).toBe("ok");
  });

  it("成功帧不会被强行写入 success", () => {
    const chat = createChat();

    applyTimelineFrameToChat(
      chat,
      frame({ status: "success" }),
      legacyToolEventData(),
      options
    );

    // 没有注入任何终态：顶层 status 保持缺失。
    expect(taskStatus(latestTool(chat))).toBeFalsy();
  });

  it("运行中的帧不注入任何终态", () => {
    const chat = createChat();

    applyTimelineFrameToChat(
      chat,
      frame({ status: "running", itemStatus: "RUNNING" }),
      legacyToolEventData(),
      options
    );

    expect(taskStatus(latestTool(chat))).toBeFalsy();
  });
});
