import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import { AgentTreeGraph, scheduleDoubleFrame } from "./AgentTreeCanvas";
import { layoutAgentTree } from "./agentTreeLayout";
import type { SessionTreeNode } from "@/utils/sessionTree";

function node(
  sessionId: string,
  status = "RUNNING",
  children: SessionTreeNode[] = [],
  depth = 0
): SessionTreeNode {
  return {
    session: {
      sessionId,
      title: `标题-${sessionId}`,
      status,
      subAgentType: "Explore",
      latestQueryText: "",
      runCount: 0,
      finishedRunCount: 0,
      failedRunCount: 0,
      startedAt: "2026-01-01T00:00:00",
      lastActiveAt: "2026-01-01T00:00:00",
    },
    children,
    depth,
  };
}

const layout = layoutAgentTree(
  node("root", "RUNNING", [
    node("sub_a", "SUCCESS", [], 1),
    node("sub_b", "RUNNING", [], 1),
  ])
);

function render(props: Partial<Parameters<typeof AgentTreeGraph>[0]> = {}) {
  return renderToStaticMarkup(
    createElement(AgentTreeGraph, {
      layout,
      onSelectSession: () => undefined,
      ...props,
    })
  );
}

describe("AgentTreeGraph 语义缩放", () => {
  it("full 显示状态与子 Agent 类型、完成计数徽标", () => {
    const html = render({ level: "full" });
    expect(html).toContain('data-level="full"');
    expect(html).toContain("Explore");
    expect(html).toContain("agent-tree-completed-count");
    expect(html).toContain("✓ 1");
  });

  it("compact 隐藏子 Agent 类型但保留标题与状态", () => {
    const html = render({ level: "compact" });
    expect(html).toContain('data-level="compact"');
    expect(html).not.toContain("Explore");
    expect(html).toContain("标题-sub_b");
  });

  it("dot 只剩圆点拓扑，标题进无障碍名", () => {
    const html = render({ level: "dot" });
    expect(html).toContain('data-level="dot"');
    expect(html).not.toContain("Explore");
    expect(html).toContain('aria-label="标题-sub_b');
    expect(html).toContain("agent-tree-completed-count");
  });
});

describe("AgentTreeGraph 脉冲", () => {
  it("消息光点沿父→子、完成脉冲沿子→父", () => {
    const html = render({
      pulses: [
        { key: "m1", fromId: "root", toId: "sub_b", kind: "message" },
        { key: "c1", fromId: "sub_a", toId: "root", kind: "completion" },
      ],
    });
    expect(html).toContain('data-testid="agent-tree-pulse-message"');
    expect(html).toContain('data-testid="agent-tree-pulse-completion"');
    expect(html).toContain("animateMotion");
  });

  it("脉冲两端不在树里时不画", () => {
    const html = render({
      pulses: [{ key: "x", fromId: "root", toId: "sub_zzz", kind: "message" }],
    });
    expect(html).not.toContain("agent-tree-pulse-message");
  });

  it("分裂进入的节点带 entered 标记", () => {
    const html = render({ enteredStagger: new Map([["sub_b", 0]]) });
    expect(html).toContain('data-entered="true"');
  });
});

describe("scheduleDoubleFrame（5.2 双 rAF 清理）", () => {
  function fakeFrames() {
    let nextId = 1;
    const pending = new Map<number, () => void>();
    const cancelled: number[] = [];
    return {
      pending, cancelled,
      request: (cb: () => void) => { const id = nextId++; pending.set(id, cb); return id; },
      cancel: (id: number) => { cancelled.push(id); pending.delete(id); },
      runNext: () => {
        const first = pending.entries().next().value as [number, () => void];
        pending.delete(first[0]); first[1]();
      },
    };
  }
  it("正常两帧后只回调一次", () => {
    const frames = fakeFrames(); const cb = vi.fn();
    scheduleDoubleFrame(cb, frames.request, frames.cancel);
    frames.runNext(); expect(cb).not.toHaveBeenCalled();
    frames.runNext(); expect(cb).toHaveBeenCalledTimes(1);
  });
  it("外层后内层前取消：内层被真正取消且不回调", () => {
    const frames = fakeFrames(); const cb = vi.fn();
    const cancel = scheduleDoubleFrame(cb, frames.request, frames.cancel);
    frames.runNext(); cancel();
    expect(frames.pending.size).toBe(0);
    expect(frames.cancelled.length).toBeGreaterThan(0);
    expect(cb).not.toHaveBeenCalled();
  });
  it("外层帧前取消不回调", () => {
    const frames = fakeFrames(); const cb = vi.fn();
    const cancel = scheduleDoubleFrame(cb, frames.request, frames.cancel);
    cancel();
    expect(frames.pending.size).toBe(0);
    expect(cb).not.toHaveBeenCalled();
  });
});