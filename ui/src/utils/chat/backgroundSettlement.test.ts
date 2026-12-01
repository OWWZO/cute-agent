import { describe, expect, it } from "vitest";

import { applyBackgroundTaskSettlement } from "./backgroundSettlement";

function chatWith(task: MESSAGE.Task): CHAT.ChatItem {
  return {
    requestId: "parent-req",
    loading: false,
    metrics: { status: "SUCCESS" },
    multiAgent: { tasks: [[task]] },
  } as unknown as CHAT.ChatItem;
}

const runningCard = {
  messageType: "tool_result",
  resultMap: {
    toolCallId: "tool-1",
    toolName: "Agent",
    status: "running",
    run_in_background: true,
    toolResult: '{"status":"running","run_in_background":true}',
    resultMap: { status: "running" },
  },
} as unknown as MESSAGE.Task;

describe("applyBackgroundTaskSettlement", () => {
  it("只改匹配的父工具卡，不改主 run 状态", () => {
    const next = applyBackgroundTaskSettlement(chatWith(runningCard), {
      parentRequestId: "parent-req",
      parentToolUseId: "tool-1",
      status: "completed",
      childSessionId: "child-session",
      childRequestId: "child-req",
      finishedAt: 123,
    });

    const task = next.multiAgent?.tasks?.[0]?.[0];
    expect(next.metrics?.status).toBe("SUCCESS");
    expect(next.loading).toBe(false);
    expect(task?.resultMap?.status).toBe("completed");
    expect(task?.resultMap?.childSessionId).toBe("child-session");
    expect(task?.resultMap?.childRequestId).toBe("child-req");
    expect(
      (task?.resultMap as Record<string, unknown> | undefined)?.toolResult
    ).toContain('"status":"completed"');
  });

  it("requestId 或 toolCallId 不匹配时忽略", () => {
    const chat = chatWith(runningCard);
    expect(
      applyBackgroundTaskSettlement(chat, {
        parentRequestId: "other-req",
        parentToolUseId: "tool-1",
        status: "completed",
      })
    ).toBe(chat);
    expect(
      applyBackgroundTaskSettlement(chat, {
        parentRequestId: "parent-req",
        parentToolUseId: "other-tool",
        status: "completed",
      })
    ).toBe(chat);
  });

  it("已终态卡片不会被 running 帧回退", () => {
    const settled = {
      ...runningCard,
      resultMap: { ...runningCard.resultMap, status: "completed" },
    } as MESSAGE.Task;
    const chat = chatWith(settled);
    expect(
      applyBackgroundTaskSettlement(chat, {
        parentRequestId: "parent-req",
        parentToolUseId: "tool-1",
        status: "running",
      })
    ).toBe(chat);
  });

  it("结算帧不是终态时不能把运行中的卡片提前封口", () => {
    const chat = chatWith(runningCard);

    expect(
      applyBackgroundTaskSettlement(chat, {
        parentRequestId: "parent-req",
        parentToolUseId: "tool-1",
        status: "running",
      })
    ).toBe(chat);
    expect(
      applyBackgroundTaskSettlement(chat, {
        parentRequestId: "parent-req",
        parentToolUseId: "tool-1",
        status: "",
      })
    ).toBe(chat);
  });

  it("同时结算顶层和嵌套 toolResult", () => {
    const task = {
      ...runningCard,
      toolResult: { toolName: "Agent", toolResult: '{"status":"running"}', status: "running" },
    } as unknown as MESSAGE.Task;
    const next = applyBackgroundTaskSettlement(chatWith(task), {
      parentRequestId: "parent-req",
      parentToolUseId: "tool-1",
      status: "lost",
    });
    const settled = next.multiAgent?.tasks?.[0]?.[0] as unknown as Record<string, unknown>;
    expect((settled.toolResult as Record<string, unknown>).status).toBe("lost");
    expect((settled.resultMap as Record<string, unknown>).status).toBe("lost");
    expect((settled.resultMap as Record<string, unknown>).toolResult).toContain('"status":"lost"');
  });
});
