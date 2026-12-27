// @vitest-environment jsdom

import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import type { SandboxRender } from "@/lib/cuteui/protocol";
import type { ConversationRow, ConversationSnapshot } from "../protocol/rows";
import {
  applyReplayEventToState,
  buildReplayProjectionView,
  createReplaySessionState,
} from "../replay/replayProjection";
import { buildReplayTimeline } from "../replay/replayScript";
import { normalizeTurnReplayBundle } from "../replay/types";
import { ConversationTurnView } from "./ConversationTurnView";
import { buildTurnRenderUnits } from "./buildTurnRenderUnits";

const pendingLoads: Array<{
  code: string;
  resolve: (render: SandboxRender) => void;
}> = [];
const loadCuteUiRepairIntents = vi.hoisted(() => vi.fn(async () => []));

function renderOf(code: string): SandboxRender {
  return {
    view: { tag: "Text", props: {}, children: [code] },
    actions: [],
    diagnostics: [],
    collisions: [],
  };
}

vi.mock("@/components/cuteui/AssistantMarkdown", () => ({
  AssistantMarkdown: ({ content }: { content: string }) => (
    <div data-testid="markdown">{content}</div>
  ),
}));

vi.mock("@/lib/cuteui/loadCuteUiStyles", () => ({
  loadCuteUiStyles: async () => undefined,
}));

vi.mock("@/lib/cuteui/compile-client", async () => {
  const { compileSource } = await import("@/lib/cuteui/compile");
  const scheduler = {
    request: async (_blockId: string, source: string, final: boolean) =>
      compileSource(source, { final }),
    drop: () => undefined,
  };
  return { getSharedCompileScheduler: () => scheduler };
});

vi.mock("@/lib/cuteui/runtime/shared-pool", async () => {
  const { BlockRuntimePool } = await import("@/lib/cuteui/runtime/block-runtime");
  const pool = new BlockRuntimePool(
    () => ({
      load(code: string) {
        return new Promise<SandboxRender>((resolve) => {
          pendingLoads.push({ code, resolve });
        });
      },
      async dispatch() {
        return { view: null, actions: [], diagnostics: [], collisions: [] };
      },
      async applyShared() {
        return { view: null, actions: [], diagnostics: [], collisions: [] };
      },
      async snapshot() {
        return "{}";
      },
      async restore() {},
      async dispose() {},
    }),
    6,
  );
  return { getSharedRuntimePool: () => pool };
});

vi.mock("@/services/cuteUiRepair", () => ({
  repairCuteUiSource: async () => ({ status: "disabled", blocks: [] }),
  loadCuteUiRepairIntents,
  saveCuteUiRepairIntents: async () => false,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const FINAL_TEXT = `界面如下

\`\`\`cute-ui
function Block() {
  const [n, setN] = useState(0);
  const rows = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10];
  return (
    <Stack gap={12}>
      <Heading>回放测试</Heading>
      <Text>回放界面 {n}</Text>
      <Row gap={8}>
        <Button onClick={() => setN(n + 1)}>加一</Button>
        <Button onClick={() => setN(0)}>归零</Button>
      </Row>
      {rows.map((row) => (
        <Card key={row}>
          <Text>第 {row} 行</Text>
          <Switch checked={row % 2 === 0} label={"开关 " + row} />
        </Card>
      ))}
    </Stack>
  );
}
\`\`\`
`;

function row(overrides: Record<string, unknown>): ConversationRow {
  return {
    protocolVersion: "3.0",
    rowId: "row",
    entityId: "row",
    sessionId: "session-replay",
    runId: "req-replay",
    turnId: "turn-replay",
    kind: "assistantText",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-25T10:00:00.000Z",
    updatedAt: "2026-12-25T10:00:00.000Z",
    payload: {},
    ...overrides,
  } as unknown as ConversationRow;
}

function snapshot(rows: ConversationRow[]): ConversationSnapshot {
  return {
    sessionId: "session-replay",
    logEpoch: "epoch",
    seq: 1,
    watermark: 1,
    status: "COMPLETED",
    state: null,
    rows,
    hasOlder: false,
    oldestCursor: null,
    latestRequestId: "req-replay",
  };
}

afterEach(() => {
  document.body.innerHTML = "";
  pendingLoads.length = 0;
});

beforeEach(() => {
  loadCuteUiRepairIntents.mockClear();
  loadCuteUiRepairIntents.mockResolvedValue([]);
});

async function waitFor(assertion: () => void) {
  for (let attempt = 0; attempt < 100; attempt += 1) {
    try {
      assertion();
      return;
    } catch {
      await act(async () => {
        await new Promise((resolve) => setTimeout(resolve, 10));
      });
    }
  }
  assertion();
}

describe("replay cute-ui streaming", () => {
  it("keeps the live UI mounted when the server replaces the row with its conclusion", async () => {
    const container = document.createElement("div");
    const root = createRoot(container);
    const renderTurn = async (closed: boolean) => {
      const rows = [
        row({
          kind: "turnHeader", rowId: "header", orderKey: 0,
          payload: { closed, conclusionRowId: closed ? "run:req-replay:final" : null },
        }),
        row({
          rowId: closed ? "run:req-replay:final" : "llm:42",
          assistantResponseId: "llm:42",
          status: closed ? "COMPLETED" : "RUNNING",
          payload: { text: closed ? FINAL_TEXT : FINAL_TEXT.split("</Stack>")[0], phase: closed ? "final" : "intermediate" },
        }),
      ];
      const [unit] = buildTurnRenderUnits(rows);
      await act(async () => {
        root.render(<ConversationTurnView unit={{ ...unit, status: closed ? "COMPLETED" : "RUNNING" }} sessionId="session-replay" streaming={!closed} />);
      });
    };
    await renderTurn(false);
    await act(async () => {
      for (const task of pendingLoads.splice(0)) task.resolve(renderOf(task.code));
    });
    const block = container.querySelector(".cute-ui-block");
    expect(block).not.toBeNull();
    await renderTurn(true);
    expect(container.querySelector(".cute-ui-block")).toBe(block);
    expect(container.querySelector("[data-cute-ui-pending]")).toBeNull();
    await act(async () => root.unmount());
  });

  it("shows the interface while the final answer is still replaying", async () => {
    const rows = [
      row({
        rowId: "turn:turn-replay:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: {
          state: "COMPLETED",
          status: "COMPLETED",
          runOutcome: "success",
          closed: true,
          conclusionRowId: "run:req-replay:final",
          runIds: ["req-replay"],
          hasTrajectory: true,
        },
      }),
      row({
        rowId: "turn:turn-replay",
        kind: "userInput",
        orderKey: 2,
        payload: { text: "给我一个界面" },
      }),
      row({
        rowId: "run:req-replay:final",
        orderKey: 3,
        assistantResponseId: "req-replay",
        payload: { text: FINAL_TEXT, phase: "final" },
      }),
    ];
    const bundle = normalizeTurnReplayBundle({
      protocolVersion: "3.0",
      sessionId: "session-replay",
      turnId: "turn-replay",
      requestId: "req-replay",
      root: snapshot(rows),
      subSessions: [],
      meta: { truncated: false, omittedSubSessionIds: [], missingSubSessionIds: [] },
    })!;
    const timeline = buildReplayTimeline(bundle);
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);
    const flush = async () => {
      await act(async () => {
        await Promise.resolve();
        await Promise.resolve();
        await Promise.resolve();
      });
    };
    const resolvePending = async () => {
      while (pendingLoads.length > 0) {
        const task = pendingLoads.shift()!;
        task.resolve(renderOf(task.code));
        await flush();
      }
    };
    let state = createReplaySessionState("session-replay", "inst");
    let sawBlockWhileRunning = false;
    let mountedBlock: Element | null = null;

    for (const event of timeline.events) {
      state = applyReplayEventToState(state, event);
      const view = buildReplayProjectionView("session-replay", state);
      const unit = view.turns[0];
      if (!unit) continue;
      await act(async () => {
        root.render(
          <ConversationTurnView
            unit={unit}
            sessionId="session-replay"
            replayInstanceId="inst"
          />,
        );
      });
      await flush();
      if (mountedBlock) expect(container.querySelector(".cute-ui-block")).toBe(mountedBlock);
      await resolvePending();
      const finalRow = unit.rows.find((item) => item.rowId === "run:req-replay:final");
      if (
        finalRow?.status === "RUNNING" &&
        container.querySelector(".cute-ui-block")
      ) {
        sawBlockWhileRunning = true;
        mountedBlock ??= container.querySelector(".cute-ui-block");
      }
    }

    expect(sawBlockWhileRunning).toBe(true);
    expect(container.querySelector(".cute-ui-block")).not.toBeNull();
    expect(container.textContent).toContain("function Block");
    await act(async () => root.unmount());
  });

  it("uses the stable run id when replaying saved repair intents", async () => {
    const content = `\`\`\`cute-ui
function Block() {
  useEffect(() => {}, []);
  return <Button>修复</Button>;
}
\`\`\`
`;
    const rows = [
      row({
        rowId: "turn:turn-replay:header",
        kind: "turnHeader",
        orderKey: 1,
        payload: {
          state: "COMPLETED",
          status: "COMPLETED",
          runOutcome: "success",
          closed: true,
          conclusionRowId: "run:req-replay:final",
          runIds: ["req-replay"],
          hasTrajectory: true,
        },
      }),
      row({
        rowId: "turn:turn-replay",
        kind: "userInput",
        orderKey: 2,
        payload: { text: "给我一个界面" },
      }),
      row({
        rowId: "run:req-replay:final",
        orderKey: 3,
        runId: "req-replay",
        assistantResponseId: "req-replay",
        payload: { text: content, phase: "final" },
      }),
    ];
    const [unit] = buildTurnRenderUnits(rows);
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);

    await act(async () => {
      root.render(
        <ConversationTurnView unit={unit} sessionId="session-replay" />,
      );
    });
    await waitFor(() => {
      expect(loadCuteUiRepairIntents).toHaveBeenCalledWith(
        "session-replay",
        "req-replay",
        expect.stringMatching(/^[0-9a-f]{64}$/),
        expect.any(AbortSignal),
      );
    });

    await act(async () => root.unmount());
  });
});
