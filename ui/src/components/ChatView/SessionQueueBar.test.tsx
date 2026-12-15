import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import type {
  ConversationQueueItem,
  ConversationSessionState,
} from "@/conversation/protocol/rows";

import SessionQueueBar from "./SessionQueueBar";

function item(
  itemId: string,
  preview: string,
  state: ConversationQueueItem["state"] = "HELD"
): ConversationQueueItem {
  return {
    itemId,
    clientMessageId: null,
    state,
    preview,
    createdAt: "2026-12-14T09:00:00Z",
    canCancel: true,
    canResume: state === "HELD",
    canRetry: state === "FAILED",
    attemptCount: 0,
    lastErrorCode: null,
    lastErrorMsg: null,
  };
}

function queue(
  items: ConversationQueueItem[]
): ConversationSessionState["queue"] {
  return {
    items,
    autoDrain: false,
    pauseReason: null,
  };
}

describe("SessionQueueBar", () => {
  it("折叠摘要展示队列里的全部消息预览", () => {
    const html = renderToStaticMarkup(
      createElement(SessionQueueBar, {
        sessionId: "session-1",
        queue: queue([
          item("item-1", "指导消息一"),
          item("item-2", "指导消息二"),
        ]),
      })
    );

    expect(html).toContain("2 条已暂停");
    expect(html).toContain("指导消息一；指导消息二");
  });
});
