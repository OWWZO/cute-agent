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

import {
  formatQueueWaited,
  resolveQueuePauseReason,
} from "./SessionQueueBar";

describe("SessionQueueBar fields", () => {
  it("shows pause reason in the collapsed summary", () => {
    const html = renderToStaticMarkup(
      createElement(SessionQueueBar, {
        sessionId: "session-1",
        queue: queue([item("item-1", "指导消息一")]),
      })
    );
    expect(html).toContain("已暂停，等待你继续");
  });

  it("formats waited time and pause reasons from real fields", () => {
    const created = "2026-12-23T10:00:00Z";
    expect(formatQueueWaited(created, Date.parse(created) + 5 * 60_000)).toBe(
      "已等 5 分钟"
    );
    expect(formatQueueWaited("", Date.now())).toBe("");
    expect(
      resolveQueuePauseReason({
        pauseReason: "stopped",
        autoDrain: false,
        heldCount: 1,
      })
    ).toBe("任务已停止，等待你继续");
    expect(
      resolveQueuePauseReason({
        pauseReason: null,
        autoDrain: true,
        heldCount: 0,
      })
    ).toBe("");
  });
});
