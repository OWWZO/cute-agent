// @vitest-environment jsdom
import { act } from "react";
import { createRoot } from "react-dom/client";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";
import TurnWorkStatus from "./TurnWorkStatus";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT =
  true;

describe("TurnWorkStatus", () => {
  it("运行中显示黑白 MoonLoader 和工作时长，不带彩球胶囊与三圆点", () => {
    const html = renderToStaticMarkup(
      <TurnWorkStatus startedAt="2026-11-28T00:00:00.000Z" />
    );

    expect(html).toContain("turn-work-status");
    expect(html).toContain("data-moon-state=\"thinking\"");
    expect(html).toContain("<canvas");
    expect(html).not.toContain("shadow-xs");
    expect(html).not.toContain("backdrop-blur");
    expect(html).not.toContain("ui-tri-dot");
    expect(html).toContain("工作中");
  });

  it("连接中断时停表并明示，不再假活", () => {
    const html = renderToStaticMarkup(
      <TurnWorkStatus
        startedAt="2026-11-28T00:00:00.000Z"
        connectionInterrupted
      />
    );

    expect(html).toContain("连接中断，计时暂停");
    // 断连时三点收拢为连接队形，不再用运行队形假活。
    expect(html).not.toContain("data-moon-state");
    expect(html).not.toContain("工作中");
  });

  it("没有开始时间时不渲染运行态", () => {
    expect(renderToStaticMarkup(<TurnWorkStatus />)).toBe("");
  });

  it("接受外部 className，便于上层区分非运行态外观", () => {
    const html = renderToStaticMarkup(
      <TurnWorkStatus
        startedAt="2026-11-28T00:00:00.000Z"
        className="turn-work-status--custom"
      />
    );
    expect(html).toContain("turn-work-status--custom");
    expect(html).toContain("工作中");
  });
});

import {
  formatIdleEventHint,
  isStaleIdle,
  resolveLastActivityMs,
  resolveTurnStageLabel,
} from "./TurnWorkStatus";

describe("resolveTurnStageLabel", () => {
  it("从真实行状态推导阶段文案", () => {
    expect(
      resolveTurnStageLabel({
        rows: [{ kind: "toolCall", status: "RUNNING" }],
      })
    ).toBe("调用工具中");
    expect(
      resolveTurnStageLabel({
        rows: [{ kind: "reasoning", status: "RUNNING" }],
      })
    ).toBe("思考中");
    expect(
      resolveTurnStageLabel({ rows: [], conclusionStreaming: true })
    ).toBe("生成回复中");
    expect(
      resolveTurnStageLabel({ rows: [], status: "WAITING_INPUT" })
    ).toBe("等待批准");
    expect(resolveTurnStageLabel({ rows: [] })).toBe("工作中");
  });

  it("stage 文案渲染在时长前", () => {
    const html = renderToStaticMarkup(
      <TurnWorkStatus
        stage="调用工具中"
        startedAt="2026-11-28T00:00:00.000Z"
      />
    );
    expect(html).toContain("调用工具中");
    expect(html).toContain("cute-stage-fade");
  });
});

describe("dynamic timeline stage", () => {
  it("names the real running tool and counts finished steps", () => {
    expect(
      resolveTurnStageLabel({
        rows: [
          { kind: "toolCall", status: "SUCCESS", toolName: "Read" },
          { kind: "toolCall", status: "RUNNING", toolName: "Bash" },
        ],
      })
    ).toBe("正在运行 命令（已完成 1 步）");
    expect(
      resolveTurnStageLabel({
        rows: [
          { kind: "toolCall", status: "RUNNING", toolName: "Read" },
          { kind: "toolCall", status: "RUNNING", toolName: "Grep" },
        ],
      })
    ).toBe("2 个工具并行中");
  });

  it("surfaces waiting confirmation and sub agents first", () => {
    expect(
      resolveTurnStageLabel({
        rows: [
          { kind: "toolCall", status: "RUNNING", toolName: "Bash" },
          { kind: "hitl", status: "RUNNING" },
        ],
      })
    ).toBe("等待批准");
    expect(
      resolveTurnStageLabel({
        rows: [
          { kind: "subagent", status: "RUNNING", agentLabel: "扫描仓库" },
        ],
      })
    ).toBe("子 Agent 运行中 · 扫描仓库");
  });

  it("idle hint only after 30s without a real event", () => {
    const rows = [
      { kind: "toolCall", status: "RUNNING", updatedAt: "2026-12-23T12:00:00.000Z" },
      { kind: "reasoning", status: "SUCCESS", updatedAt: "2026-12-23T12:00:10.000Z" },
    ];
    const last = resolveLastActivityMs(rows);
    expect(last).toBe(Date.parse("2026-12-23T12:00:10.000Z"));
    expect(formatIdleEventHint(last, last! + 29_000)).toBe("");
    expect(formatIdleEventHint(last, last! + 45_000)).toBe("已 45 秒无新事件");
    expect(formatIdleEventHint(undefined, Date.now())).toBe("");
  });
});

describe("stale idle upgrade", () => {
  it("30s hints no new event, 60s upgrades to no progress", () => {
    const last = Date.parse("2026-12-23T12:00:00.000Z");
    expect(formatIdleEventHint(last, last + 45_000)).toBe("已 45 秒无新事件");
    expect(formatIdleEventHint(last, last + 65_000)).toBe("已 65 秒无新进展");
    expect(isStaleIdle(last, last + 59_000)).toBe(false);
    expect(isStaleIdle(last, last + 60_000)).toBe(true);
    expect(isStaleIdle(undefined, last)).toBe(false);
  });
});

import {
  advanceStageDwell,
  flushStageDwell,
  resolveTurnStage,
  STAGE_DETAIL_DWELL_MS,
  type TurnStage,
} from "./TurnWorkStatus";

describe("阶段文案驻留（问题 3）", () => {
  const tool = (name: string): TurnStage => ({
    phase: "tools",
    headline: `正在运行 ${name}`,
    doneTools: 0,
    toolName: name,
  });

  it("结构化阶段：四档 + 计数分离", () => {
    const stage = resolveTurnStage({
      rows: [
        { kind: "toolCall", status: "SUCCESS", toolName: "Read" },
        { kind: "toolCall", status: "RUNNING", toolName: "Bash" },
      ],
    });
    expect(stage).toEqual({
      phase: "tools",
      headline: "正在运行 命令",
      doneTools: 1,
      failedTools: 0,
      toolName: "Bash",
    });
    expect(
      resolveTurnStage({ rows: [{ kind: "reasoning", status: "RUNNING" }] })
        .phase
    ).toBe("thinking");
    expect(resolveTurnStage({ rows: [], conclusionStreaming: true }).phase).toBe(
      "reply"
    );
  });

  it("600ms 内连续切换工具名合并计数，不逐个点名", () => {
    let { state, flushAt } = advanceStageDwell(null, tool("Read"), 0);
    expect(state.displayed).toBe("正在运行 Read");
    ({ state, flushAt } = advanceStageDwell(state, tool("Grep"), 200));
    expect(state.displayed).toBe("正在执行 2 个步骤");
    expect(flushAt).toBe(200 + STAGE_DETAIL_DWELL_MS);
    ({ state, flushAt } = advanceStageDwell(state, tool("Bash"), 400));
    expect(state.displayed).toBe("正在执行 3 个步骤");
    // 驻留未到期不落字，到期落到最新真实工具名。
    expect(flushStageDwell(state, 700).displayed).toBe("正在执行 3 个步骤");
    expect(flushStageDwell(state, 800).displayed).toBe("正在运行 Bash");
  });

  it("驻留期满后的切换直接显示新工具名", () => {
    const { state } = advanceStageDwell(null, tool("Read"), 0);
    const next = advanceStageDwell(state, tool("Grep"), STAGE_DETAIL_DWELL_MS);
    expect(next.state.displayed).toBe("正在运行 Grep");
    expect(next.flushAt).toBeNull();
  });

  it("档位切换立即落定，不被驻留拖住", () => {
    let { state } = advanceStageDwell(null, tool("Read"), 0);
    ({ state } = advanceStageDwell(state, tool("Grep"), 100));
    expect(state.displayed).toBe("正在执行 2 个步骤");
    const reply = advanceStageDwell(
      state,
      { phase: "reply", headline: "生成回复中", doneTools: 2 },
      200
    );
    expect(reply.state.displayed).toBe("生成回复中");
    expect(reply.flushAt).toBeNull();
  });

  it("并行计数类文案只驻留不合并成步骤数", () => {
    const parallel = (count: number): TurnStage => ({
      phase: "tools",
      headline: `${count} 个工具并行中`,
      doneTools: 0,
    });
    let { state } = advanceStageDwell(null, parallel(2), 0);
    const held = advanceStageDwell(state, parallel(3), 200);
    state = held.state;
    expect(state.displayed).toBe("2 个工具并行中");
    expect(held.flushAt).toBe(STAGE_DETAIL_DWELL_MS);
    expect(flushStageDwell(state, STAGE_DETAIL_DWELL_MS).displayed).toBe(
      "3 个工具并行中"
    );
  });
});

describe("工具名闪现驻留", () => {
  it("工具档未满 600ms 切回工作档先驻留，到期再切", () => {
    const toolStage: TurnStage = {
      phase: "tools",
      headline: "正在运行 workspace_list",
      doneTools: 0,
      toolName: "workspace_list",
    };
    const { state } = advanceStageDwell(null, toolStage, 0);
    const held = advanceStageDwell(
      state,
      { phase: "working", headline: "工作中", doneTools: 1 },
      97
    );
    expect(held.state.displayed).toBe("正在运行 workspace_list");
    expect(held.state.phase).toBe("tools");
    expect(held.flushAt).toBe(STAGE_DETAIL_DWELL_MS);
    const flushed = flushStageDwell(held.state, STAGE_DETAIL_DWELL_MS);
    expect(flushed.displayed).toBe("工作中");
    expect(flushed.phase).toBe("working");
  });

  it("生成回复不被工具驻留拖住", () => {
    const { state } = advanceStageDwell(
      null,
      {
        phase: "tools",
        headline: "正在运行 命令",
        doneTools: 0,
        toolName: "Bash",
      },
      0
    );
    const reply = advanceStageDwell(
      state,
      { phase: "reply", headline: "生成回复中", doneTools: 1 },
      100
    );
    expect(reply.state.displayed).toBe("生成回复中");
    expect(reply.flushAt).toBeNull();
  });
});

describe("步骤失败闪 Error", () => {
  it("resolveTurnStage 单独数 FAILED/ERROR 步数", () => {
    const stage = resolveTurnStage({
      rows: [
        { kind: "toolCall", status: "SUCCESS", toolName: "Read" },
        { kind: "toolCall", status: "FAILED", toolName: "Bash" },
        { kind: "toolCall", status: "ERROR", toolName: "Grep" },
        { kind: "reasoning", status: "RUNNING" },
      ],
    });
    expect(stage.doneTools).toBe(3);
    expect(stage.failedTools).toBe(2);
    expect(stage.phase).toBe("thinking");
  });

  it("新增失败短暂切 error，900ms 后回当前阶段；首挂载已有失败不闪", () => {
    // jsdom 无 IntersectionObserver/matchMedia，MoonLoader 挂载需要桩。
    vi.stubGlobal(
      "IntersectionObserver",
      class {
        observe() {}
        disconnect() {}
        unobserve() {}
      }
    );
    if (typeof window.matchMedia !== "function") {
      window.matchMedia = ((query: string) => ({
        matches: false,
        media: query,
        addEventListener() {},
        removeEventListener() {},
      })) as typeof window.matchMedia;
    }
    vi.useFakeTimers();
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);
    const stage = (failedTools: number): TurnStage => ({
      phase: "thinking",
      headline: "思考中",
      doneTools: failedTools,
      failedTools,
    });
    const moonState = () =>
      container
        .querySelector("[data-moon-state]")
        ?.getAttribute("data-moon-state");
    try {
      // 首挂载已有 1 步失败：不重播闪烁
      act(() => {
        root.render(
          <TurnWorkStatus
            stageInfo={stage(1)}
            startedAt="2026-11-28T00:00:00.000Z"
          />
        );
      });
      expect(moonState()).toBe("thinking");

      // 新增一步失败：切 error
      act(() => {
        root.render(
          <TurnWorkStatus
            stageInfo={stage(2)}
            startedAt="2026-11-28T00:00:00.000Z"
          />
        );
      });
      expect(moonState()).toBe("error");

      act(() => {
        vi.advanceTimersByTime(899);
      });
      expect(moonState()).toBe("error");

      act(() => {
        vi.advanceTimersByTime(1);
      });
      expect(moonState()).toBe("thinking");
    } finally {
      act(() => root.unmount());
      container.remove();
      vi.useRealTimers();
      vi.unstubAllGlobals();
    }
  });
});
