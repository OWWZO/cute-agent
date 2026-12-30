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

import {
  CONVERSATION_BOTTOM_SAFE_AREA_PX,
  classifyTailGrowth,
  resolveScrollPillCopy,
} from "./conversation";

describe("resolveScrollPillCopy（6.1 文案区分）", () => {
  it("主动上翻无新内容只说回到底部，不误报新消息", () => {
    expect(resolveScrollPillCopy(false)).toEqual({ label: "回到底部", ariaLabel: "回到底部" });
  });
  it("离底后真新增才说有新消息，可访问名同时说明动作", () => {
    expect(resolveScrollPillCopy(true)).toEqual({ label: "有新消息", ariaLabel: "有新消息，回到底部" });
    expect(resolveScrollPillCopy(true, "New messages").label).toBe("New messages");
  });
  it("底部安全区盖过浮钮高度与 bottom 偏移并留间隙", () => {
    expect(CONVERSATION_BOTTOM_SAFE_AREA_PX).toBeGreaterThanOrEqual(60);
  });
});
describe("classifyTailGrowth（6.1 真新增判定）", () => {
  const base = {
    baseline: 1000, previousScrollHeight: 1000, previousScrollTop: 200,
    scrollTop: 200, widthChanged: false, manualExpandActive: false, isAtBottom: false,
  };
  it("离底后尾部增长超过阈值判新消息，小增长不判", () => {
    expect(classifyTailGrowth({ ...base, scrollHeight: 1100 })).toBe("new");
    expect(classifyTailGrowth({ ...base, scrollHeight: 1020 })).toBe("ignore");
  });
  it("贴底、改宽、收缩、首测只重设基准；展开中忽略", () => {
    expect(classifyTailGrowth({ ...base, scrollHeight: 1100, isAtBottom: true })).toBe("rebaseline");
    expect(classifyTailGrowth({ ...base, scrollHeight: 1300, manualExpandActive: true })).toBe("ignore");
    expect(classifyTailGrowth({ ...base, scrollHeight: 1300, widthChanged: true })).toBe("rebaseline");
    expect(classifyTailGrowth({ ...base, scrollHeight: 800 })).toBe("rebaseline");
    expect(classifyTailGrowth({ ...base, baseline: null, scrollHeight: 1100 })).toBe("rebaseline");
  });
  it("历史前插补偿不判新消息", () => {
    expect(classifyTailGrowth({ ...base, scrollHeight: 1400, scrollTop: 600 })).toBe("rebaseline");
  });
});