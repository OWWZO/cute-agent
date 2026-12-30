import { describe, expect, it } from "vitest";

import {
  PIN_TOP_OFFSET_PX,
  computePinScrollDelta,
  distanceToBottom,
  interpolatePinTarget,
  isPinCancelKey,
  pickScrollerIndex,
  resolvePinTargetTop,
  shouldCompensateBelow,
  shouldBroadcastManualExpand,
  shouldSuppressNewMessagePill,
  type ScrollerCandidate,
} from "./usePinScrollOnToggle";

describe("resolvePinTargetTop", () => {
  it("展开且标题在视口下部（>70%）时滑到容器顶留白处", () => {
    expect(
      resolvePinTargetTop({
        headTop: 720,
        scrollerTop: 100,
        scrollerHeight: 800,
        expanding: true,
      })
    ).toBe(100 + PIN_TOP_OFFSET_PX);
  });

  it("展开但标题在视口上部时钉原位，不无谓跳动", () => {
    expect(
      resolvePinTargetTop({
        headTop: 300,
        scrollerTop: 100,
        scrollerHeight: 800,
        expanding: true,
      })
    ).toBe(300);
  });

  it("恰好 70% 不触发阈值滑动", () => {
    expect(
      resolvePinTargetTop({
        headTop: 660,
        scrollerTop: 100,
        scrollerHeight: 800,
        expanding: true,
      })
    ).toBe(660);
  });

  it("折叠时无论标题多靠下都钉原位", () => {
    expect(
      resolvePinTargetTop({
        headTop: 850,
        scrollerTop: 100,
        scrollerHeight: 800,
        expanding: false,
      })
    ).toBe(850);
  });

  it("容器高度异常时钉原位", () => {
    expect(
      resolvePinTargetTop({
        headTop: 500,
        scrollerTop: 0,
        scrollerHeight: 0,
        expanding: true,
      })
    ).toBe(500);
  });
});

describe("computePinScrollDelta", () => {
  it("标题被顶上去（top 变小）时 scrollTop 反向减小补回", () => {
    expect(computePinScrollDelta(120, 300)).toBe(-180);
  });

  it("标题被推下来时 scrollTop 增加补回", () => {
    expect(computePinScrollDelta(420, 300)).toBe(120);
  });

  it("已在目标位时不补偿", () => {
    expect(computePinScrollDelta(300, 300)).toBe(0);
  });
});

describe("interpolatePinTarget", () => {
  it("起止点精确、中间 easeOut 先快后慢", () => {
    expect(interpolatePinTarget(700, 112, 0)).toBe(700);
    expect(interpolatePinTarget(700, 112, 1)).toBe(112);
    const mid = interpolatePinTarget(700, 112, 0.5);
    expect(mid).toBeLessThan((700 + 112) / 2);
    expect(mid).toBeGreaterThan(112);
  });

  it("progress 越界时钳住", () => {
    expect(interpolatePinTarget(700, 112, -1)).toBe(700);
    expect(interpolatePinTarget(700, 112, 2)).toBe(112);
  });
});

describe("distanceToBottom", () => {
  it("贴底为 0、上滑为正", () => {
    expect(
      distanceToBottom({ scrollHeight: 2000, scrollTop: 1200, clientHeight: 800 })
    ).toBe(0);
    expect(
      distanceToBottom({ scrollHeight: 2000, scrollTop: 900, clientHeight: 800 })
    ).toBe(300);
  });
});

describe("shouldCompensateBelow", () => {
  it("标题在视口上方且离底时补偿下方阅读位置", () => {
    expect(
      shouldCompensateBelow({
        headBottom: 40,
        scrollerTop: 100,
        distanceToBottomPx: 600,
      })
    ).toBe(true);
  });

  it("贴底时不补偿，交给贴底逻辑", () => {
    expect(
      shouldCompensateBelow({
        headBottom: 40,
        scrollerTop: 100,
        distanceToBottomPx: 0,
      })
    ).toBe(false);
  });

  it("标题在视口内时不补偿", () => {
    expect(
      shouldCompensateBelow({
        headBottom: 300,
        scrollerTop: 100,
        distanceToBottomPx: 600,
      })
    ).toBe(false);
  });
});

function candidate(
  overrides: Partial<ScrollerCandidate>
): ScrollerCandidate {
  return {
    isStickContainer: false,
    overflowY: "visible",
    scrollHeight: 800,
    clientHeight: 800,
    ...overrides,
  };
}

describe("pickScrollerIndex", () => {
  it("认带标识的贴底容器，即使内容还没溢出", () => {
    expect(
      pickScrollerIndex([
        candidate({}),
        candidate({ isStickContainer: true, overflowY: "auto" }),
      ])
    ).toBe(1);
  });

  it("标题在内层限高滚动容器里时钉内层，不越级钉聊天容器", () => {
    expect(
      pickScrollerIndex([
        candidate({ overflowY: "auto", scrollHeight: 900, clientHeight: 288 }),
        candidate({ isStickContainer: true, overflowY: "auto" }),
      ])
    ).toBe(0);
  });

  it("内层 overflow 祖先没溢出时跳过它认贴底容器", () => {
    expect(
      pickScrollerIndex([
        candidate({ overflowY: "auto", scrollHeight: 200, clientHeight: 288 }),
        candidate({ isStickContainer: true, overflowY: "auto" }),
      ])
    ).toBe(1);
  });

  it("没有贴底容器时认最近的溢出滚动祖先", () => {
    expect(
      pickScrollerIndex([
        candidate({}),
        candidate({ overflowY: "scroll", scrollHeight: 1600 }),
        candidate({ overflowY: "auto", scrollHeight: 2400 }),
      ])
    ).toBe(1);
  });

  it("只有未溢出的 overflow 祖先时退到它（展开后可能才溢出）", () => {
    expect(
      pickScrollerIndex([
        candidate({ overflowY: "auto", scrollHeight: 700 }),
      ])
    ).toBe(0);
  });

  it("没有任何候选时返回 -1", () => {
    expect(pickScrollerIndex([candidate({}), candidate({})])).toBe(-1);
    expect(pickScrollerIndex([])).toBe(-1);
  });
});

describe("isPinCancelKey（动效批6）", () => {
  it("滚动键取消 pin，Tab 与打字不取消", () => {
    for (const key of ["ArrowUp", "ArrowDown", "PageUp", "PageDown", "Home", "End", " "]) {
      expect(isPinCancelKey(key)).toBe(true);
    }
    for (const key of ["Tab", "Enter", "a", "Escape"]) {
      expect(isPinCancelKey(key)).toBe(false);
    }
  });
});

describe("shouldSuppressNewMessagePill（附条：有新消息误报）", () => {
  it("贴底展开抑制 pill，含 49-70px 的 isAtBottom 区间", () => {
    for (const distanceToBottomPx of [0, 48, 60, 70]) {
      expect(
        shouldSuppressNewMessagePill({
          mode: "title",
          expanding: true,
          distanceToBottomPx,
        })
      ).toBe(true);
    }
  });

  it("非贴底展开历史不抑制（pill 本已可见，真新消息信号不被吞）", () => {
    expect(
      shouldSuppressNewMessagePill({
        mode: "title",
        expanding: true,
        distanceToBottomPx: 400,
      })
    ).toBe(false);
  });

  it("收起与自动折叠（below）不抑制", () => {
    expect(
      shouldSuppressNewMessagePill({
        mode: "title",
        expanding: false,
        distanceToBottomPx: 0,
      })
    ).toBe(false);
    expect(
      shouldSuppressNewMessagePill({
        mode: "below",
        expanding: true,
        distanceToBottomPx: 0,
      })
    ).toBe(false);
  });
});

describe("shouldBroadcastManualExpand（6.1 展开广播）", () => {
  it("手动展开不论离底远近都广播", () => {
    expect(shouldBroadcastManualExpand({ mode: "title", expanding: true })).toBe(true);
  });
  it("收起与自动折叠不广播", () => {
    expect(shouldBroadcastManualExpand({ mode: "title", expanding: false })).toBe(false);
    expect(shouldBroadcastManualExpand({ mode: "below", expanding: true })).toBe(false);
  });
});