import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import TurnWorkStatus from "./TurnWorkStatus";

describe("TurnWorkStatus", () => {
  it("运行中统一显示品牌球体和工作时长", () => {
    const html = renderToStaticMarkup(
      <TurnWorkStatus startedAt="2026-11-28T00:00:00.000Z" />
    );

    expect(html).toContain("turn-work-status");
    expect(html).toContain("turn-work-status-orb");
    expect(html).toContain("工作中");
    expect(html).toContain("cute-orb-hue");
  });

  it("连接中断时停表并明示，不再假活", () => {
    const html = renderToStaticMarkup(
      <TurnWorkStatus
        startedAt="2026-11-28T00:00:00.000Z"
        connectionInterrupted
      />
    );

    expect(html).toContain("连接中断，计时暂停");
    expect(html).not.toContain("turn-work-status-orb");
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

import { resolveTurnStageLabel } from "./TurnWorkStatus";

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
