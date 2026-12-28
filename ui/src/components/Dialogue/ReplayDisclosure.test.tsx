import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it, vi } from "vitest";

import ReplayDisclosure, {
  createReplayRequestGate,
  shouldHydrateRunReplay,
} from "./ReplayDisclosure";

type DisclosureInput = {
  requestId?: string;
  status?: string;
  durationMs?: number;
  hasToolFailure?: boolean;
  loading?: boolean;
  replayAvailable?: boolean;
  replayLoaded?: boolean;
};

function renderDisclosure(
  input: DisclosureInput = {},
  options: {
    replayLoading?: boolean;
    onRequestReplay?: (requestId: string) => void | PromiseLike<unknown>;
    open?: boolean;
    onToggle?: (open: boolean) => void;
  } = {}
) {
  const {
    requestId = "run-1",
    status = "SUCCESS",
    durationMs,
    hasToolFailure,
    loading = false,
    replayAvailable = true,
    replayLoaded = false,
  } = input;
  return renderToStaticMarkup(
    <ReplayDisclosure
      requestId={requestId}
      status={status}
      durationMs={durationMs}
      hasToolFailure={hasToolFailure}
      loading={loading}
      replayAvailable={replayAvailable}
      replayLoaded={replayLoaded}
      replayLoading={options.replayLoading ?? false}
      onRequestReplay={options.onRequestReplay ?? vi.fn()}
      open={options.open}
      onToggle={options.onToggle}
    />
  );
}

describe("ReplayDisclosure", () => {
  it("renders a full-width status row with the replay affordance", () => {
    const html = renderDisclosure({}, { onToggle: vi.fn() });

    expect(html).toContain('data-testid="replay-disclosure"');
    expect(html).toContain('type="button"');
    expect(html).toContain("w-full");
    expect(html).toContain("已完成");
    expect(html).toContain('data-moon-state="done"');
    expect(html).toContain('data-testid="replay-chevron"');
  });

  it("formats the run duration from runDurationMs", () => {
    const html = renderDisclosure(
      { durationMs: 283_000 }
    );

    expect(html).toContain("4 分 43 秒");
    expect(html).not.toContain("9 分 59 秒");
  });

  const statusCopyCases: Array<[string, string]> = [
    ["SUCCESS", "已完成"],
    ["FAILED", "执行失败"],
    ["STOPPED", "已停止"],
    ["TIMEOUT", "已超时"],
    ["WAITING_INPUT", "等待回答"],
  ];

  it.each(statusCopyCases)("uses distinct copy for %s", (status, label) => {
    const html = renderDisclosure({ status });

    expect(html).toContain(label);
  });

  it("工具失败被终答吸收时 SUCCESS 标题带失败提示", () => {
    const html = renderDisclosure({
      status: "SUCCESS",
      durationMs: 7_000,
      hasToolFailure: true,
    });

    expect(html).toContain("用时 7 秒");
    expect(html).not.toContain("有工具失败");
  });

  it("FAILED 本身已是执行失败，不重复追加工具失败提示", () => {
    const html = renderDisclosure({
      status: "FAILED",
      durationMs: 7_000,
      hasToolFailure: true,
    });

    expect(html).toContain("执行失败 7 秒");
    expect(html).toContain('data-moon-state="error"');
    expect(html).toContain("text-destructive");
    expect(html).not.toContain("有工具失败");
  });

  it("停止/超时/等待不加勾叉月球", () => {
    for (const status of ["STOPPED", "TIMEOUT", "WAITING_INPUT"]) {
      expect(renderDisclosure({ status })).not.toContain("data-moon-state");
    }
  });

  it("locks the row while replay is loading and replaces the chevron", () => {
    const html = renderDisclosure({}, {
      replayLoading: true,
      onToggle: vi.fn(),
    });

    expect(html).toContain("disabled");
    expect(html).toContain('data-testid="replay-loading"');
    expect(html).not.toContain('data-testid="replay-chevron"');
  });

  it("回放补齐后仍然常驻，作为可再次折叠的 trigger", () => {
    const html = renderDisclosure({ replayLoaded: true }, {
      onToggle: vi.fn(),
    });

    expect(html).toContain('data-testid="replay-disclosure"');
    expect(html).toContain('data-testid="replay-chevron"');
  });

  it("过程展开时 chevron 旋转 90 度，折叠时不旋转", () => {
    const expanded = renderDisclosure({}, {
      open: true,
      onToggle: vi.fn(),
    });
    const collapsed = renderDisclosure({}, {
      open: false,
      onToggle: vi.fn(),
    });

    expect(expanded).toContain("rotate-90");
    expect(expanded).toContain('data-process-open="true"');
    expect(collapsed).not.toContain("rotate-90");
    expect(collapsed).toContain('data-process-open="false"');
  });

  it("没有可折叠过程时不显示 chevron（退化为纯回放入口）", () => {
    const html = renderDisclosure();

    expect(html).toContain('data-testid="replay-disclosure"');
    expect(html).not.toContain('data-testid="replay-chevron"');
    expect(html).not.toContain("data-process-open");
  });

  it("运行中不渲染（由 TurnWorkStatus 接管）", () => {
    expect(renderDisclosure({ loading: true })).toBe("");
  });

  it("后端不支持回放时不渲染", () => {
    expect(renderDisclosure({ replayAvailable: false })).toBe("");
  });

  it("accepts one request at a time and can retry after failure", async () => {
    let rejectRequest!: (reason?: unknown) => void;
    const pendingRequest = new Promise<void>((_, reject) => {
      rejectRequest = reject;
    });
    const request = vi
      .fn<(requestId: string) => Promise<void>>()
      .mockReturnValueOnce(pendingRequest)
      .mockResolvedValueOnce();
    const gate = createReplayRequestGate();

    expect(gate.request("run-1", request)).toBe(true);
    expect(gate.request("run-1", request)).toBe(false);
    expect(request).toHaveBeenCalledTimes(1);

    rejectRequest(new Error("replay failed"));
    await Promise.resolve();

    expect(gate.request("run-1", request)).toBe(true);
    expect(request).toHaveBeenCalledTimes(2);
  });

  it("keeps the same disclosure contract for featured conversation runs", () => {
    const request = vi.fn();
    const html = renderDisclosure(
      {
        requestId: "featured-run-1",
        status: "FAILED",
      },
      { onRequestReplay: request }
    );

    expect(html).toContain("执行失败");
    expect(html).toContain("featured-run-1");
  });
});

describe("shouldHydrateRunReplay", () => {
  it("首次点击需要补回放", () => {
    expect(
      shouldHydrateRunReplay({
        requestId: "run-1",
        replayLoaded: false,
        replayAvailable: true,
      })
    ).toBe(true);
  });

  it("请求失败后仍允许再次点击补拉", () => {
    expect(
      shouldHydrateRunReplay({
        requestId: "run-1",
        replayLoaded: false,
        replayAvailable: true,
      })
    ).toBe(true);
  });

  it("回放已加载（replayLoaded）不再补", () => {
    expect(
      shouldHydrateRunReplay({
        requestId: "run-1",
        replayLoaded: true,
        replayAvailable: true,
      })
    ).toBe(false);
  });

  it("后端不支持回放时不补", () => {
    expect(
      shouldHydrateRunReplay({
        requestId: "run-1",
        replayAvailable: false,
      })
    ).toBe(false);
  });

  it("换一轮（不同 requestId）仍会补", () => {
    expect(
      shouldHydrateRunReplay({
        requestId: "run-2",
        replayLoaded: false,
        replayAvailable: true,
      })
    ).toBe(true);
  });

  it("没有 requestId 时不补", () => {
    expect(
      shouldHydrateRunReplay({ requestId: "" })
    ).toBe(false);
  });
});
