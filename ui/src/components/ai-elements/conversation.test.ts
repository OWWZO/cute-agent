import { describe, expect, it, vi } from "vitest";

import {
  invokeConversationScrollClick,
  isNewMessagePillHidden,
  scrollToBottomAfterOwnMessage,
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

describe("scrollToBottomAfterOwnMessage", () => {
  it("scrolls instant to bottom after two frames regardless of prior position", () => {
    const scrollToBottom = vi.fn();
    const frames: Array<() => void> = [];
    scrollToBottomAfterOwnMessage(scrollToBottom, (cb) => frames.push(cb));

    expect(scrollToBottom).not.toHaveBeenCalled();
    frames.shift()!();
    expect(scrollToBottom).not.toHaveBeenCalled();
    frames.shift()!();
    expect(scrollToBottom).toHaveBeenCalledWith({ animation: "instant" });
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

import { resolveConversationResize } from "./conversation";

describe("resolveConversationResize", () => {
  it("生成期间弹簧平滑跟随，不再 instant 跳底", () => {
    const resize = resolveConversationResize(false);
    expect(resize).not.toBe("instant");
    expect(resize).toMatchObject({ damping: 0.9, stiffness: 0.12 });
  });

  it("reduced-motion 时瞬时跟随", () => {
    expect(resolveConversationResize(true)).toBe("instant");
  });
});
