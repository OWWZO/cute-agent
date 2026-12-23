import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import TurnWorkStatus from "./TurnWorkStatus";

describe("TurnWorkStatus", () => {
  it("运行中统一显示三圆点品牌标识和工作时长", () => {
    const html = renderToStaticMarkup(
      <TurnWorkStatus startedAt="2026-11-28T00:00:00.000Z" />
    );

    expect(html).toContain("turn-work-status");
    expect(html).toContain("turn-work-status-mark");
    expect(html).toContain("工作中");
    expect(html).toContain("ui-tri-dot--thinking");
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
    expect(html).toContain("ui-tri-dot--connecting");
    expect(html).not.toContain("ui-tri-dot--thinking");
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
  resolveTurnPhase,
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
    ).toBe("等待输入");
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
    expect(html).toContain("cute-stage-in");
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
    ).toBe("正在运行 Bash（已完成 1 步）");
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
    ).toBe("等待确认");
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

describe("resolveTurnPhase", () => {
  it("队形只随真实事件行变形", () => {
    expect(resolveTurnPhase({ rows: [] })).toBe("connecting");
    expect(
      resolveTurnPhase({ rows: [{ kind: "reasoning", status: "RUNNING" }] })
    ).toBe("thinking");
    expect(
      resolveTurnPhase({
        rows: [{ kind: "toolCall", status: "RUNNING", toolName: "todo_write" }],
      })
    ).toBe("planning");
    expect(
      resolveTurnPhase({
        rows: [{ kind: "toolCall", status: "RUNNING", toolName: "Bash" }],
      })
    ).toBe("executing");
    expect(
      resolveTurnPhase({ rows: [{ kind: "subagent", status: "RUNNING" }] })
    ).toBe("collaborating");
    expect(
      resolveTurnPhase({ rows: [{ kind: "hitl", status: "RUNNING" }] })
    ).toBe("waiting");
    expect(resolveTurnPhase({ rows: [], status: "WAITING_INPUT" })).toBe(
      "waiting"
    );
    expect(resolveTurnPhase({ rows: [], conclusionStreaming: true })).toBe(
      "executing"
    );
  });

  it("等待优先于协作与执行", () => {
    expect(
      resolveTurnPhase({
        rows: [
          { kind: "subagent", status: "RUNNING" },
          { kind: "toolCall", status: "RUNNING", toolName: "Bash" },
          { kind: "hitl", status: "RUNNING" },
        ],
      })
    ).toBe("waiting");
  });
});
