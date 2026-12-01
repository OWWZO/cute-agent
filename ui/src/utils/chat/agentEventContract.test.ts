import { describe, expect, it } from "vitest";
import {
  applyAgentIdentityToEventData,
  normalizeAgentUiEvent,
} from "./agentEventContract";
import { resolveSubAgentDisplay } from "./subagent";
import { canBecomeConclusion } from "./conclusionEligibility";

const identity = {
  messageType: "tool_call",
  messageId: "msg-1",
  requestId: "req-1",
  toolCallId: "tool-1",
  childSessionId: "child-session-1",
  childRequestId: "child-req-1",
  parentToolUseId: "parent-tool-1",
  subAgentId: "sub-agent-1",
  subAgentType: "general-purpose",
  status: "success",
};

describe("normalizeAgentUiEvent", () => {
  it("live 与 replay 输入归一化后身份字段一致", () => {
    const live = normalizeAgentUiEvent({
      eventData: { ...identity } as unknown as MESSAGE.EventData,
    });
    const replay = normalizeAgentUiEvent({
      eventData: {
        messageType: "task",
        messageId: "msg-1",
        resultMap: { ...identity },
      } as unknown as MESSAGE.EventData,
    });

    expect(live.childSessionId).toBe("child-session-1");
    expect(live.childRequestId).toBe("child-req-1");
    expect(live.parentToolUseId).toBe("parent-tool-1");
    expect(replay).toMatchObject({
      messageType: "tool_call",
      messageId: "msg-1",
      requestId: "req-1",
      toolCallId: "tool-1",
      childSessionId: "child-session-1",
      childRequestId: "child-req-1",
      parentToolUseId: "parent-tool-1",
      subAgentId: "sub-agent-1",
      subAgentType: "general-purpose",
    });
  });

  it("身份缺失时不会被猜测或补齐", () => {
    const envelope = normalizeAgentUiEvent({
      eventData: {
        messageType: "tool_call",
        toolCallId: "tool-1",
        requestId: "req-1",
      } as unknown as MESSAGE.EventData,
    });

    expect(envelope.childSessionId).toBeUndefined();
    expect(envelope.childRequestId).toBeUndefined();
    expect(envelope.parentToolUseId).toBeUndefined();
  });

  it("身份写回不改变原对象，并让渲染卡按统一规则读到身份", () => {
    const original = {
      messageType: "tool_call",
      messageId: "msg-1",
      resultMap: {
        toolName: "Agent",
        toolCallId: "tool-1",
        resultMap: {},
      },
      childSessionId: "child-session-1",
      childRequestId: "child-req-1",
    } as unknown as MESSAGE.EventData;
    const envelope = normalizeAgentUiEvent({ eventData: original });

    const next = applyAgentIdentityToEventData(original, envelope);
    const task = {
      ...next.resultMap,
      resultMap: (next.resultMap as unknown as Record<string, unknown>).resultMap,
    } as unknown as CHAT.Task;
    const taskRecord = task as unknown as Record<string, unknown>;

    expect(next).not.toBe(original);
    expect(original.resultMap.resultMap).toEqual({});
    expect(taskRecord.childSessionId).toBe("child-session-1");
    expect(task.resultMap).toMatchObject({
      childSessionId: "child-session-1",
      childRequestId: "child-req-1",
    });
    expect(resolveSubAgentDisplay(task)).toMatchObject({
      childSessionId: "child-session-1",
      childRequestId: "child-req-1",
    });
  });

  it("没有身份时写回保持原样", () => {
    const eventData = {
      messageType: "tool_call",
      resultMap: { toolName: "Agent", resultMap: {} },
    } as unknown as MESSAGE.EventData;
    const envelope = normalizeAgentUiEvent({ eventData });

    expect(applyAgentIdentityToEventData(eventData, envelope)).toBe(eventData);
  });

  it("统一 status 与 itemStatus", () => {
    const envelope = normalizeAgentUiEvent({
      item: { itemStatus: "FAILED" } as never,
      frame: { status: "failed" } as never,
      eventData: { ...identity, status: "success" } as unknown as MESSAGE.EventData,
    });

    expect(envelope.itemStatus).toBe("FAILED");
    expect(envelope.status).toBe("success");
  });

  it("live 与 replay 的事件语义字段一致", () => {
    const semantic = {
      semanticRole: "TOOL_INTERNAL_LLM",
      visibility: "INTERNAL",
      producerToolCallId: "fetch-call-1",
      conclusionEligible: false,
    };
    const live = normalizeAgentUiEvent({
      eventData: { ...semantic } as unknown as MESSAGE.EventData,
    });
    const replay = normalizeAgentUiEvent({
      eventData: {
        messageType: "task",
        resultMap: { ...semantic },
      } as unknown as MESSAGE.EventData,
    });

    expect(live).toMatchObject(semantic);
    expect(replay).toMatchObject(semantic);
  });

  it("结论资格只来自显式语义，不从父子关系猜测", () => {
    const internal = normalizeAgentUiEvent({
      eventData: {
        messageType: "result",
        semanticRole: "TOOL_INTERNAL_LLM",
        visibility: "INTERNAL",
        producerToolCallId: "fetch-call-1",
        conclusionEligible: false,
      } as unknown as MESSAGE.EventData,
    });
    const final = normalizeAgentUiEvent({
      eventData: {
        messageType: "result",
        semanticRole: "ASSISTANT_FINAL",
        visibility: "USER_VISIBLE",
        conclusionEligible: true,
      } as unknown as MESSAGE.EventData,
    });

    expect(canBecomeConclusion(internal)).toBe(false);
    expect(canBecomeConclusion(final)).toBe(true);
  });
});
