import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import {
  ThinkingBlock,
  isThinkingAtBottom,
  resolveThinkingScrollState,
  resolveStreamingSummary,
} from "./ThinkingBlock";

describe("ThinkingBlock", () => {
  it("流式展示时展开正文并显示可点击标题", () => {
    const html = renderToStaticMarkup(
      <ThinkingBlock text="正在分析问题" streaming durationLabel="0.8s" />
    );

    expect(html).toContain('data-open="true"');
    expect(html).toContain('aria-expanded="true"');
    expect(html).toContain(">思考中<");
    expect(html).toContain("cute-thinking-live");
    expect(html).not.toContain("cute-thinking-teaser");
  });

  it("流式结束后默认只留标题，正文收起", () => {
    const html = renderToStaticMarkup(
      <ThinkingBlock text="完整思考内容" durationLabel="1.2s" />
    );

    expect(html).toContain('data-open="false"');
    expect(html).toContain('aria-expanded="false"');
    expect(html).toContain(">思考了<");
    expect(html).not.toContain("cute-thinking-live");
    expect(html).not.toContain("cute-thinking-teaser");
    expect(html).not.toContain("完整思考内容");
  });

  it("整轮仍运行时，流式短暂结束也不自动收起", () => {
    const html = renderToStaticMarkup(
      <ThinkingBlock
        text="多轮规划之间的短暂停顿"
        streaming={false}
        autoCollapseOnStreamEnd={false}
      />
    );

    expect(html).toContain('data-open="true"');
    expect(html).toContain("多轮规划之间的短暂停顿");
  });

  it("折叠态标题按钮可展开", () => {
    const html = renderToStaticMarkup(<ThinkingBlock text="完整思考内容" />);

    expect(html).toContain('aria-label="展开思考"');
  });

  it("恢复大脑图标作为思考行锚点", () => {
    const html = renderToStaticMarkup(<ThinkingBlock text="内容" />);

    expect(html).toContain("lucide-brain");
    expect(html).toContain("cute-thinking-brain");
    expect(html).toContain(">思考了<");
  });

  it("传入 durationMs 时拼成一位小数「X.X 秒」", () => {
    const html = renderToStaticMarkup(
      <ThinkingBlock text="内容" durationMs={5_400} />
    );

    expect(html).toContain("5.4 秒");
    expect(html).toContain("cute-thinking-duration");
  });

  it("无时长且已结束时不编时长", () => {
    const html = renderToStaticMarkup(<ThinkingBlock text="内容" />);

    expect(html).not.toContain("持续了几秒");
    expect(html).not.toContain("cute-thinking-duration");
  });

  it("durationMs 优先于 durationLabel", () => {
    const html = renderToStaticMarkup(
      <ThinkingBlock text="内容" durationMs={3_000} durationLabel="0.1s" />
    );

    expect(html).toContain("3.0 秒");
    expect(html).not.toContain("0.1s");
  });

  it("流式时默认展开，摘要只在收起态出现", () => {
    // streaming → 初始 open=true，所以摘要不出现；收起态需要交互，SSR 覆盖不到，
    // 由 CDP 实测（plans/030 §6）。
    const html = renderToStaticMarkup(
      <ThinkingBlock text={"第一行\n最后的摘要"} streaming />
    );

    expect(html).toContain('data-open="true"');
    expect(html).not.toContain("thinking-streaming-summary");
  });

  it("折叠摘要只使用已经换行结束的完整行", () => {
    expect(resolveStreamingSummary("第一行\n正在输出")).toBe("第一行");
    expect(resolveStreamingSummary("第一行\n第二行\n正在输出")).toBe("第二行");
    expect(resolveStreamingSummary("还没有完整行")).toBeUndefined();
  });

  it("只有靠近底部时才继续跟随思考输出", () => {
    expect(
      isThinkingAtBottom({ scrollHeight: 1000, scrollTop: 620, clientHeight: 340 })
    ).toBe(true);
    expect(
      isThinkingAtBottom({ scrollHeight: 1000, scrollTop: 500, clientHeight: 340 })
    ).toBe(false);
  });
});

describe("思考块流式跟随", () => {
  const viewport = { clientHeight: 240 };
  const base = {
    ...viewport,
    lastScrollTop: 2000,
    escaped: false,
    pendingProgrammaticTop: null as number | null,
  };

  it("组件自己吸底产生的 scroll 不会关掉跟随", () => {
    // 吸底写入 2000 后，内容在 scroll 事件派发前又长高 200px：
    // 旧实现会在这里算出“离底部 200px”，把跟随永久关掉。
    const state = resolveThinkingScrollState({
      ...base,
      scrollTop: 2000,
      scrollHeight: 2440,
      pendingProgrammaticTop: 2000,
    });

    expect(state.following).toBe(true);
    expect(state.escaped).toBe(false);
    expect(state.pendingProgrammaticTop).toBeNull();
  });

  it("用户向上滚动后停止跟随", () => {
    const state = resolveThinkingScrollState({
      ...base,
      scrollTop: 1800,
      scrollHeight: 2240,
    });

    expect(state.following).toBe(false);
    expect(state.escaped).toBe(true);
  });

  it("用户向上滚动后，即使内容继续增长也不恢复跟随", () => {
    const scrolledUp = resolveThinkingScrollState({
      ...base,
      scrollTop: 1800,
      scrollHeight: 2240,
    });
    const afterGrowth = resolveThinkingScrollState({
      scrollTop: 1800,
      scrollHeight: 2600,
      clientHeight: 240,
      lastScrollTop: scrolledUp.lastScrollTop,
      escaped: scrolledUp.escaped,
      pendingProgrammaticTop: scrolledUp.pendingProgrammaticTop,
    });

    expect(afterGrowth.following).toBe(false);
  });

  it("用户重新滚到底部后恢复跟随", () => {
    const state = resolveThinkingScrollState({
      scrollTop: 2400,
      scrollHeight: 2640,
      clientHeight: 240,
      lastScrollTop: 1800,
      escaped: true,
      pendingProgrammaticTop: null,
    });

    expect(state.following).toBe(true);
    expect(state.escaped).toBe(false);
  });

  it("向下滚动但没回到底部时不恢复跟随", () => {
    const state = resolveThinkingScrollState({
      scrollTop: 1900,
      scrollHeight: 2640,
      clientHeight: 240,
      lastScrollTop: 1800,
      escaped: true,
      pendingProgrammaticTop: null,
    });

    expect(state.following).toBe(false);
  });
});
