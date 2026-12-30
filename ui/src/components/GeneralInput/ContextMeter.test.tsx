// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const compactContextMock = vi.hoisted(() => vi.fn());
const toastMock = vi.hoisted(() => ({
  success: vi.fn(),
  info: vi.fn(),
  error: vi.fn(),
}));
// 面板默认不渲染（角标静态断言）；交互用例打开后再挂载。
const panelState = vi.hoisted(() => ({ open: false }));
const reduceState = vi.hoisted(() => ({ value: false }));

vi.mock("@/services/agentConversation", () => ({
  conversationHistoryApi: { compactContext: compactContextMock },
}));
vi.mock("sonner", () => ({ toast: toastMock }));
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
      span: (props: Record<string, unknown>) =>
        React.createElement("span", strip(props)),
    },
    useReducedMotion: () => reduceState.value,
  };
});
vi.mock("@/components/ui/tooltip", () => ({
  TooltipProvider: ({ children }: { children: React.ReactNode }) => (
    <>{children}</>
  ),
  Tooltip: ({ children }: { children: React.ReactNode }) => <>{children}</>,
  TooltipTrigger: ({ children }: { children: React.ReactNode }) => (
    <>{children}</>
  ),
  TooltipContent: () => null,
}));
vi.mock("@/components/ui/popover", () => ({
  Popover: ({
    children,
    onOpenChange,
  }: {
    children: React.ReactNode;
    onOpenChange?: (open: boolean) => void;
  }) => (
    <>
      <button
        type="button"
        data-testid="ctx-test-open"
        onClick={() => onOpenChange?.(true)}
      />
      <button
        type="button"
        data-testid="ctx-test-close"
        onClick={() => onOpenChange?.(false)}
      />
      {children}
    </>
  ),
  PopoverTrigger: ({ children }: { children: React.ReactNode }) => (
    <>{children}</>
  ),
  PopoverContent: ({ children }: { children: React.ReactNode }) =>
    panelState.open ? <div>{children}</div> : null,
}));

import ContextMeter, { hasSignificantShareChange } from "./ContextMeter";
import { TooltipProvider } from "@/components/ui/tooltip";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;

describe("ContextMeter 角标（问题 4）", () => {
  it("角标百分比 tabular-nums 瞬换，不逐字翻滚", () => {
    const html = renderToStaticMarkup(
      <TooltipProvider>
        <ContextMeter usage={{ max: 200_000, used: 4_200 }} />
      </TooltipProvider>
    );
    expect(html).toContain("2.1%");
    expect(html).toContain("tabular-nums");
    // 翻滚结构只属于点开后的大面板，角标里不出现。
    expect(html).not.toContain("ctx-roll");
    expect(html).not.toContain("ctx-wheel");
    expect(html).not.toContain("blur");
  });

  it("分段 morph 只认显著占比变化", () => {
    // 小步 token 增长（0.5 个百分点）不算显著，不重播形变。
    expect(hasSignificantShareChange([0.1, 0.05], [0.105, 0.05])).toBe(false);
    // 任一段变化达到 3 个百分点算显著。
    expect(hasSignificantShareChange([0.1, 0.05], [0.13, 0.05])).toBe(true);
    expect(hasSignificantShareChange([], [0.04])).toBe(true);
    expect(hasSignificantShareChange([0.2], [0.2])).toBe(false);
  });
});

describe("ContextMeter 手动压缩", () => {
  let container: HTMLDivElement;
  let root: Root;

  const usage = { max: 100_000, used: 50_000 };

  function render(props: { busy?: boolean; sessionId?: string | null }) {
    act(() => {
      root.render(
        <ContextMeter
          usage={usage}
          sessionId={props.sessionId === undefined ? "s1" : props.sessionId}
          busy={props.busy}
        />
      );
    });
    return container.querySelector<HTMLButtonElement>(".ctx-act")!;
  }

  beforeEach(() => {
    panelState.open = true;
    compactContextMock.mockReset();
    toastMock.success.mockReset();
    toastMock.info.mockReset();
    toastMock.error.mockReset();
    if (typeof window.matchMedia !== "function") {
      window.matchMedia = ((query: string) => ({
        matches: false,
        media: query,
        addEventListener: () => {},
        removeEventListener: () => {},
      })) as typeof window.matchMedia;
    }
    container = document.createElement("div");
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    panelState.open = false;
  });

  it("工作中禁用，点击不发请求", () => {
    const button = render({ busy: true });
    expect(button.disabled).toBe(true);
    expect(button.textContent).toContain("压缩");
    act(() => button.click());
    expect(compactContextMock).not.toHaveBeenCalled();
  });

  it("无会话时禁用", () => {
    const button = render({ sessionId: null });
    expect(button.disabled).toBe(true);
  });

  it("空闲点击真压缩：压缩中禁用转圈，成功后占用兜底更新并提示", async () => {
    let resolveCompact!: (value: unknown) => void;
    compactContextMock.mockReturnValueOnce(
      new Promise((resolve) => {
        resolveCompact = resolve;
      })
    );
    const button = render({});
    expect(button.disabled).toBe(false);
    expect(container.textContent).toContain("50.0%");

    act(() => button.click());
    expect(compactContextMock).toHaveBeenCalledWith("s1");
    expect(button.disabled).toBe(true);
    expect(button.textContent).toContain("压缩中…");

    await act(async () => {
      resolveCompact({
        compacted: true,
        strategy: "summary",
        beforeTokens: 50_000,
        afterTokens: 10_000,
        reason: null,
        contextUsage: { max: 100_000, used: 10_000 },
      });
    });
    expect(button.disabled).toBe(false);
    expect(button.textContent).toContain("压缩");
    expect(button.textContent).not.toContain("还原");
    // 响应带新占用时先兜底，投影增量到达后再接管。
    expect(container.textContent).toContain("10.0%");
    expect(toastMock.success).toHaveBeenCalledWith(
      "上下文已压缩（对话段 50.0K → 10.0K）"
    );
  });

  it("无需压缩时提示 reason，缺省提示当前无需压缩", async () => {
    compactContextMock.mockResolvedValueOnce({
      compacted: false,
      reason: "上下文还很短",
    });
    const button = render({});
    await act(async () => button.click());
    expect(toastMock.info).toHaveBeenCalledWith("上下文还很短");

    compactContextMock.mockResolvedValueOnce({ compacted: false });
    await act(async () => button.click());
    expect(toastMock.info).toHaveBeenCalledWith("当前无需压缩");
  });

  it("409 提示工作中不可压缩，其他失败提示后端文案", async () => {
    compactContextMock.mockRejectedValueOnce({
      response: { status: 409, data: { info: "busy" } },
    });
    const button = render({});
    await act(async () => button.click());
    expect(toastMock.error).toHaveBeenCalledWith(
      "任务进行中，暂不可压缩上下文"
    );
    expect(button.disabled).toBe(false);

    compactContextMock.mockRejectedValueOnce({
      response: { status: 500, data: { info: "摘要服务不可用" } },
    });
    await act(async () => button.click());
    expect(toastMock.error).toHaveBeenCalledWith("摘要服务不可用");
  });
});

describe("ContextMeter reduce 与跨会话（动效计划 4.4）", () => {
  let container: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    panelState.open = true;
    reduceState.value = false;
    if (typeof window.matchMedia !== "function") {
      window.matchMedia = ((query: string) => ({
        matches: false,
        media: query,
        addEventListener: () => {},
        removeEventListener: () => {},
      })) as typeof window.matchMedia;
    }
    container = document.createElement("div");
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    panelState.open = false;
    reduceState.value = false;
  });

  function renderMeter(sessionId: string, used: number) {
    act(() => {
      root.render(
        <ContextMeter
          usage={{ max: 100_000, used }}
          sessionId={sessionId}
        />
      );
    });
  }

  async function flushFrame() {
    await act(async () => {
      await new Promise((resolve) => requestAnimationFrame(resolve));
    });
  }

  it("reduce 打开面板直接显示真值：无等分起帧、无 morph 窗口、无逐位翻滚", async () => {
    reduceState.value = true;
    renderMeter("s1", 50_000);
    act(() => {
      container
        .querySelector<HTMLButtonElement>('[data-testid="ctx-test-open"]')!
        .click();
    });

    const panel = container.querySelector(".ctx")!;
    expect(panel.hasAttribute("data-morph")).toBe(false);
    const grows = Array.from(
      container.querySelectorAll<HTMLElement>(".ctx-seg")
    ).map((seg) => seg.style.flexGrow);
    expect(grows.length).toBeGreaterThan(0);
    expect(grows.every((grow) => grow === "1")).toBe(false);
    expect(container.querySelector(".ctx-wheel")).toBeNull();
    await flushFrame();
  });

  it("跨会话占比跳变不从上一会话插值：切会话即清 morph", async () => {
    renderMeter("s1", 50_000);
    act(() => {
      container
        .querySelector<HTMLButtonElement>('[data-testid="ctx-test-open"]')!
        .click();
    });
    await flushFrame();
    expect(container.querySelector(".ctx")!.hasAttribute("data-morph")).toBe(
      true
    );

    renderMeter("s2", 5_000);
    expect(container.querySelector(".ctx")!.hasAttribute("data-morph")).toBe(
      false
    );
    expect(container.textContent).toContain("5.0%");
  });
});
