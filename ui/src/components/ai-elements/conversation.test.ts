import { describe, expect, it, vi } from "vitest";

import {
  invokeConversationScrollClick,
  isNewMessagePillHidden,
} from "./conversation";

describe("ConversationScrollButton click composition", () => {
  it("runs the caller handler and still scrolls to the bottom", () => {
    const event = {} as React.MouseEvent<HTMLButtonElement>;
    const onClick = vi.fn();
    const scrollToBottom = vi.fn();

    invokeConversationScrollClick(event, onClick, scrollToBottom);

    expect(onClick).toHaveBeenCalledWith(event);
    expect(scrollToBottom).toHaveBeenCalledTimes(1);
  });
});

describe("isNewMessagePillHidden", () => {
  it("hides at the bottom and during/after a manual expand", () => {
    expect(isNewMessagePillHidden({ isAtBottom: true, suppressedBaseline: null })).toBe(true);
    expect(isNewMessagePillHidden({ isAtBottom: false, suppressedBaseline: -1 })).toBe(true);
    expect(isNewMessagePillHidden({ isAtBottom: false, suppressedBaseline: 2400 })).toBe(true);
  });

  it("shows when scrolled away with no manual-expand suppression", () => {
    expect(isNewMessagePillHidden({ isAtBottom: false, suppressedBaseline: null })).toBe(false);
  });
});
