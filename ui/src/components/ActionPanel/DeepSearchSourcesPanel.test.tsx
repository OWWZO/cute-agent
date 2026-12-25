// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { DeepSearchActivityModel } from "@/types/deepSearch";
import DeepSearchSplitLayout from "./DeepSearchSourcesPanel";

const jumpUrl = vi.hoisted(() => vi.fn());
vi.mock("@/utils", () => ({
  jumpUrl: (url: string) => jumpUrl(url),
}));

// 动效在 jsdom 里没有意义：motion 退化为普通元素，退出即卸载，
// 断言只看打开/关闭与内容，不等弹簧动画。
vi.mock("motion/react", async () => {
  const React = await import("react");
  const strip = (props: Record<string, unknown>) => {
    const rest = { ...props };
    delete rest.initial;
    delete rest.animate;
    delete rest.exit;
    delete rest.transition;
    return rest;
  };
  return {
    AnimatePresence: ({ children }: { children: React.ReactNode }) => (
      <>{children}</>
    ),
    motion: {
      div: (props: Record<string, unknown>) =>
        React.createElement("div", strip(props)),
      aside: (props: Record<string, unknown>) =>
        React.createElement("aside", strip(props)),
    },
    useReducedMotion: () => false,
  };
});

vi.mock("@/components/ui/tooltip", () => ({
  SimpleTooltip: ({ children }: { children: React.ReactNode }) => <>{children}</>,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;

const SOURCES = [
  {
    name: "Dreaming: Better memory",
    pageContent: "Improving memory synthesis in ChatGPT",
    url: "https://openai.com/dreaming",
  },
  {
    name: "The components of agent memory",
    pageContent: "Designing memory for AI agents",
    url: "https://anthropic.com/memory",
  },
  {
    name: "Scaling Managed Agents",
    pageContent: "Compaction lets Claude save a summary",
    url: "https://www.anthropic.com/scaling",
  },
];

const ACTIVITY: DeepSearchActivityModel = {
  query: "Agent 长期记忆工业界方案",
  stage: "report",
  queries: ["OpenAI memory dreaming", "Anthropic agent memory"],
  reportState: "done",
  isStreaming: false,
  chapters: [
    {
      title: "记忆架构",
      order: 1,
      hasSummary: true,
      stopReason: "MAX_ROUNDS",
      iterations: [
        {
          round: 1,
          sufficient: false,
          gaps: ["缺少 2025 年数据"],
          queries: ["2025 年产量"],
          addedSources: [
            { title: "A", url: "https://a.example.com/1" },
            { title: "B", url: "https://b.example.com/1" },
            { title: "C", url: "https://c.example.com/1" },
            { title: "D", url: "https://d.example.com/1" },
            { title: "E", url: "https://e.example.com/1" },
            { title: "F", url: "https://f.example.com/1" },
            { title: "G", url: "https://g.example.com/1" },
            { title: "A2", url: "https://a.example.com/2" },
          ],
          droppedSourceIds: ["R1-S9"],
          editApplied: true,
          summaryVersion: 2,
          ops: [
            {
              action: "replace",
              reason: "补充数据",
              before: "旧句",
              after: "新句",
            },
          ],
        },
      ],
    },
  ],
};

let container: HTMLDivElement;
let root: Root;

function render(
  sources = SOURCES,
  activity: DeepSearchActivityModel | null = ACTIVITY
) {
  act(() => {
    root.render(
      <DeepSearchSplitLayout sources={sources} activity={activity ?? undefined}>
        <p>报告正文</p>
      </DeepSearchSplitLayout>
    );
  });
}

function entryButton() {
  return container.querySelector<HTMLButtonElement>(
    '[data-testid="deep-search-sources-button"]'
  );
}

function panel() {
  return container.querySelector('[data-testid="deep-search-sources-panel"]');
}

function clickTab(testId: string) {
  const tab = container.querySelector<HTMLButtonElement>(
    `[data-testid="${testId}"]`
  );
  act(() => tab?.click());
}

beforeEach(() => {
  jumpUrl.mockClear();
  container = document.createElement("div");
  document.body.appendChild(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
});

describe("DeepSearchSplitLayout", () => {
  it("无来源且无活动数据时只渲染正文，不渲染入口", () => {
    render([], null);
    expect(entryButton()).toBeNull();
    expect(container.textContent).toContain("报告正文");
  });

  it("入口按钮显示来源数量，点击在预览区内展开分栏（非 portal）", () => {
    render();
    const button = entryButton();
    expect(button).not.toBeNull();
    expect(button?.textContent).toContain("来源 · 3");
    expect(button?.getAttribute("aria-label")).toBe("来源与活动");
    expect(button?.getAttribute("aria-expanded")).toBe("false");
    expect(panel()).toBeNull();

    act(() => button?.click());

    const rail = panel();
    expect(rail).not.toBeNull();
    // 分栏在组件树内展开，不挂到 body 末尾做 overlay。
    expect(container.contains(rail)).toBe(true);
    expect(
      document.querySelector('[data-testid="deep-search-sources-backdrop"]')
    ).toBeNull();
    expect(entryButton()?.getAttribute("aria-expanded")).toBe("true");
    expect(rail?.textContent).toContain("引用 · 3");
    const text = rail?.textContent ?? "";
    expect(text.indexOf("openai.com")).toBeLessThan(
      text.indexOf("anthropic.com")
    );
    expect(text).toContain("Dreaming: Better memory");
    // 条目保留全局编号：第三条在 anthropic 组里仍是 3。
    const items = [...(rail?.querySelectorAll("button") ?? [])].filter(
      (el) =>
        el.getAttribute("role") !== "tab" &&
        el.getAttribute("aria-label") !== "关闭来源与活动"
    );
    expect(items).toHaveLength(3);
    expect(items[2].textContent).toContain("3");
    expect(items[2].textContent).toContain("Scaling Managed Agents");
    // 正文仍在分栏左侧。
    expect(container.textContent).toContain("报告正文");
  });

  it("入口按钮 toggle、Esc 与关闭按钮都能收起分栏", () => {
    render();
    act(() => entryButton()?.click());
    expect(panel()).not.toBeNull();
    act(() => entryButton()?.click());
    expect(panel()).toBeNull();

    act(() => entryButton()?.click());
    act(() => {
      document.dispatchEvent(
        new KeyboardEvent("keydown", { key: "Escape", bubbles: true })
      );
    });
    expect(panel()).toBeNull();

    act(() => entryButton()?.click());
    const close = panel()?.querySelector<HTMLButtonElement>(
      '[aria-label="关闭来源与活动"]'
    );
    act(() => close?.click());
    expect(panel()).toBeNull();
  });

  it("点击来源条目用 jumpUrl 打开链接，不安全 URL 不可点", () => {
    render();
    act(() => entryButton()?.click());
    const items = [...(panel()?.querySelectorAll("button") ?? [])].filter(
      (el) =>
        el.getAttribute("role") !== "tab" &&
        el.getAttribute("aria-label") !== "关闭来源与活动"
    );
    act(() => items[1].click());
    expect(jumpUrl).toHaveBeenCalledWith("https://anthropic.com/memory");

    render([{ name: "evil", pageContent: "", url: "javascript:alert(1)" }]);
    const evilItems = [...(panel()?.querySelectorAll("button") ?? [])].filter(
      (el) =>
        el.getAttribute("role") !== "tab" &&
        el.getAttribute("aria-label") !== "关闭来源与活动"
    );
    expect(panel()?.textContent).toContain("evil");
    expect(evilItems).toHaveLength(0);
  });

  it("活动页签渲染研究时间线：规划、章节迭代三段与报告节点", () => {
    render();
    act(() => entryButton()?.click());
    clickTab("deep-search-tab-activity");

    const text = panel()?.textContent ?? "";
    expect(text).toContain("研究活动");
    expect(text).toContain("拆解问题");
    expect(text).toContain("Agent 长期记忆工业界方案");
    expect(text).toContain("OpenAI memory dreaming");
    expect(text).toContain("第 1 章 · 记忆架构");
    expect(text).toContain("第 1 轮 · 按建议补搜");
    expect(text).toContain("2025 年产量");
    expect(text).toContain("第 1 轮 · 证据审查");
    expect(text).toContain("发现 1 个缺口");
    expect(text).toContain("缺少 2025 年数据");
    expect(text).toContain("筛除 1 条来源");
    expect(text).toContain("第 1 轮 · 编辑总结");
    expect(text).toContain("已改写为 v2");
    expect(text).toContain("补充数据");
    expect(text).toContain("报告已生成");
    // 节点顺序与后端真实流程一致：Review → Search → Edit。
    expect(text.indexOf("第 1 轮 · 证据审查")).toBeLessThan(
      text.indexOf("第 1 轮 · 按建议补搜")
    );
    expect(text.indexOf("第 1 轮 · 按建议补搜")).toBeLessThan(
      text.indexOf("第 1 轮 · 编辑总结")
    );
    // 无真实耗时字段，活动页签不编造时长。
    expect(text).not.toMatch(/活动\s*·\s*\d+m/);
  });

  it("活动页域名 chips 去重折叠，可展开并点击打开", () => {
    render();
    act(() => entryButton()?.click());
    clickTab("deep-search-tab-activity");

    const rail = panel();
    expect(rail?.textContent).toContain("a.example.com");
    expect(rail?.textContent).toContain("×2");
    // 7 个域名默认只露 6 个，剩 1 个折叠。
    expect(rail?.textContent).not.toContain("g.example.com");
    const expand = [...(rail?.querySelectorAll("button") ?? [])].find((el) =>
      el.textContent?.includes("再显示 1 个")
    );
    expect(expand).toBeDefined();
    act(() => expand?.click());
    expect(panel()?.textContent).toContain("g.example.com");

    const chip = [...(panel()?.querySelectorAll("button") ?? [])].find((el) =>
      el.textContent?.includes("b.example.com")
    );
    act(() => chip?.click());
    expect(jumpUrl).toHaveBeenCalledWith("https://b.example.com/1");
  });

  it("无活动数据时活动页给空状态，不空白", () => {
    render(SOURCES, null);
    act(() => entryButton()?.click());
    clickTab("deep-search-tab-activity");
    expect(panel()?.textContent).toContain("暂无研究活动");
  });

  it("只有活动数据没有来源时入口显示活动，默认停在活动页", () => {
    render([], ACTIVITY);
    expect(entryButton()?.textContent).toContain("活动");
    act(() => entryButton()?.click());
    expect(panel()?.textContent).toContain("研究活动");
    clickTab("deep-search-tab-sources");
    expect(panel()?.textContent).toContain("暂无引用来源");
  });
});
