import { describe, expect, it } from "vitest";

import {
  resolveConversationTarget,
  toConversationTarget,
  toConversationTargetFromDraft,
  type ConversationDraft,
} from "./conversation";

const draft: ConversationDraft = {
  draftId: "conversation-new",
  sessionId: "session-new",
  productType: "task",
  collaborationMode: "normal",
  mainAgentKey: "general-purpose",
  mainAgentDisplayName: "通用助手",
  createdAt: 1000,
};

describe("conversation identity", () => {
  it("草稿目标保留创建时的 sessionId 和 conversationId", () => {
    expect(toConversationTargetFromDraft(draft)).toEqual({
      conversationId: "conversation-new",
      sessionId: "session-new",
      productType: "task",
      collaborationMode: "normal",
      mainAgentKey: "general-purpose",
    });
  });

  it("集群模式不携带主 Agent", () => {
    expect(
      toConversationTarget({
        id: "conversation-1",
        sessionId: "session-1",
        productType: "task",
        collaborationMode: "cluster",
        mainAgentKey: "general-purpose",
      }).mainAgentKey
    ).toBeNull();
  });

  it("存在草稿时优先使用草稿身份，而不是当前会话", () => {
    const target = resolveConversationTarget(draft, {
      id: "conversation-old",
      sessionId: "session-old",
      productType: "task",
      collaborationMode: "normal",
      mainAgentKey: "general-purpose",
    });

    expect(target.conversationId).toBe("conversation-new");
    expect(target.sessionId).toBe("session-new");
  });

  it("没有草稿时回退到当前会话身份", () => {
    const target = resolveConversationTarget(null, {
      id: "conversation-existing",
      sessionId: "session-existing",
      productType: "dataAgent",
      collaborationMode: "normal",
      mainAgentKey: null,
    });

    expect(target).toMatchObject({
      conversationId: "conversation-existing",
      sessionId: "session-existing",
      productType: "dataAgent",
    });
  });
});
