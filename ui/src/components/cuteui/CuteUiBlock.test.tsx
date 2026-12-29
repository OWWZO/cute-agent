// @vitest-environment jsdom

import { act } from "react";
import { createRoot } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { compileSource } from "@/lib/cuteui/compile";
import {
  BlockRuntimePool,
  createInProcessTransport,
  type BlockTransport,
} from "@/lib/cuteui/runtime/block-runtime";
import { HostQueryClient } from "@/lib/cuteui/runtime/host-query";
import { MessageRuntime } from "@/lib/cuteui/runtime/message-runtime";
import type { SandboxRender } from "@/lib/cuteui/protocol";
import { CuteUiBlock, peekCachedView, rememberCachedView } from "./CuteUiBlock";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const bridgeMocks = vi.hoisted(() => ({
  dispatch: vi.fn(async (actions: Array<{ action: string }>) =>
    actions.map((action) => ({ ok: true as const, action: action.action })),
  ),
}));

vi.mock("@/lib/cuteui/bridge", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/lib/cuteui/bridge")>();
  return {
    ...actual,
    dispatchCuteUiActions: bridgeMocks.dispatch,
  };
});

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return { promise, resolve };
}

function renderOf(code: string): SandboxRender {
  return {
    view: { tag: "Text", props: {}, children: [code] },
    actions: [],
    diagnostics: [],
    collisions: [],
  };
}

beforeEach(() => {
  bridgeMocks.dispatch.mockClear();
});

afterEach(() => {
  vi.useRealTimers();
  document.body.innerHTML = "";
});

describe("CuteUiBlock publish scheduling", () => {
  it("coalesces streaming code updates and shows a view before the stream settles", async () => {
    const pending: Array<{ code: string; resolve: (render: SandboxRender) => void }> = [];
    const transport: BlockTransport = {
      load(code) {
        const task = deferred<SandboxRender>();
        pending.push({ code, resolve: task.resolve });
        return task.promise;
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
    };
    const runtime = new MessageRuntime(new BlockRuntimePool(() => transport, 6));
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

    const render = async (version: number) => {
      await act(async () => {
        root.render(
          <CuteUiBlock
            blockId="b1"
            code={`v${version}`}
            sourceHash={`h${version}`}
            final={false}
            runtime={runtime}
          />,
        );
      });
      await flush();
    };

    await render(1);
    expect(pending).toHaveLength(1);
    expect(pending[0].code).toBe("v1");
    // 流式无可渲染节点时不放骨架占位
    expect(container.querySelector("[data-cute-ui-pending]")).toBeNull();

    for (let version = 2; version <= 10; version += 1) {
      await render(version);
    }
    expect(pending).toHaveLength(1);

    pending[0].resolve(renderOf("v1"));
    await flush();
    expect(container.querySelector(".cute-ui-block")).not.toBeNull();
    expect(container.textContent).toContain("v1");
    expect(pending).toHaveLength(2);
    expect(pending[1].code).toBe("v10");

    pending[1].resolve(renderOf("v10"));
    await flush();
    expect(container.textContent).toContain("v10");

    await act(async () => root.unmount());
    await runtime.dispose();
  });

  it("republishes the same code in strict mode when the stream settles", async () => {
    const loads: Array<{ code: string; preview?: boolean }> = [];
    const transport: BlockTransport = {
      async load(code, _sourceHash, options) {
        loads.push({ code, preview: options?.preview });
        return renderOf(code);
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
    };
    const runtime = new MessageRuntime(new BlockRuntimePool(() => transport, 6));
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);
    const flush = async () => {
      await act(async () => {
        await Promise.resolve();
        await Promise.resolve();
      });
    };

    await act(async () => {
      root.render(
        <CuteUiBlock
          blockId="b2"
          code="same"
          sourceHash="hash"
          final={false}
          runtime={runtime}
        />,
      );
    });
    await flush();
    expect(loads).toEqual([{ code: "same", preview: true }]);

    await act(async () => {
      root.render(
        <CuteUiBlock
          blockId="b2"
          code="same"
          sourceHash="hash"
          final
          runtime={runtime}
        />,
      );
    });
    await flush();
    expect(loads).toEqual([
      { code: "same", preview: true },
      { code: "same", preview: false },
    ]);

    await act(async () => root.unmount());
    await runtime.dispose();
  });

  it("clears the preview shell when the strict render is legitimately empty", async () => {
    const transport: BlockTransport = {
      async load(_code, _sourceHash, options) {
        if (options?.preview) return renderOf("shell");
        return { view: null, actions: [], diagnostics: [], collisions: [] };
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
    };
    const runtime = new MessageRuntime(new BlockRuntimePool(() => transport, 6));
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
    let validated: string | null = null;

    await act(async () => {
      root.render(
        <CuteUiBlock
          blockId="b3"
          code="same"
          sourceHash="hash"
          final={false}
          runtime={runtime}
        />,
      );
    });
    await flush();
    expect(container.querySelector(".cute-ui-block")).not.toBeNull();

    await act(async () => {
      root.render(
        <CuteUiBlock
          blockId="b3"
          code="same"
          sourceHash="hash"
          final
          runtime={runtime}
          onValidated={(hash) => {
            validated = hash;
          }}
        />,
      );
    });
    await flush();

    expect(container.querySelector(".cute-ui-block")).toBeNull();
    expect(container.querySelector("[data-cute-ui-pending]")).toBeNull();
    expect(validated).toBe("hash");

    await act(async () => root.unmount());
    await runtime.dispose();
  });

  it("waits for final code before running useQuery and feeds the result back locally", async () => {
    const compiled = compileSource(`function Block() {
  const query = useQuery('https://api.example.com/data');
  return (
    <Stack>
      <Text>{query.loading ? 'loading' : String(query.data.value)}</Text>
    </Stack>
  );
}`);
    expect(compiled.status).toBe("complete");
    const fetchImpl = vi.fn(async () =>
      new Response(JSON.stringify({ value: 42 }), {
        status: 200,
        headers: { "content-type": "application/json" },
      }),
    );
    const queryClient = new HostQueryClient({ fetchImpl, minStartGapMs: 0 });
    const runtime = new MessageRuntime(
      new BlockRuntimePool(
        () => createInProcessTransport({ tags: ["Stack", "Text"] }),
        6,
      ),
    );
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);
    const flush = async () => {
      await act(async () => {
        for (let index = 0; index < 12; index += 1) await Promise.resolve();
      });
    };
    const waitFor = async (check: () => boolean) => {
      const deadline = Date.now() + 3000;
      while (!check() && Date.now() < deadline) {
        await act(async () => {
          await new Promise<void>((resolve) => setTimeout(resolve, 0));
        });
      }
      expect(check()).toBe(true);
    };

    await act(async () => {
      root.render(
        <CuteUiBlock
          blockId="query-block"
          code={compiled.code!}
          sourceHash="query-preview"
          final={false}
          runtime={runtime}
          queryClient={queryClient}
        />,
      );
    });
    await flush();
    await waitFor(() => container.textContent?.includes("loading") === true);
    expect(fetchImpl).not.toHaveBeenCalled();

    await act(async () => {
      root.render(
        <CuteUiBlock
          blockId="query-block"
          code={compiled.code!}
          sourceHash="query-final"
          final
          runtime={runtime}
          queryClient={queryClient}
        />,
      );
    });
    await waitFor(() => fetchImpl.mock.calls.length === 1);
    await waitFor(() => container.textContent?.includes("42") === true);

    await act(async () => root.unmount());
    await runtime.dispose();
  });

  it("pauses useInterval on hidden pages and ignores host actions raised by ticks", async () => {
    vi.useFakeTimers();
    const compiled = compileSource(`function Block() {
  const [count, setCount] = useState(0);
  useInterval(() => {
    setCount(count + 1);
    toAssistant('自动发送');
  }, 250);
  return <Text>{count}</Text>;
}`);
    expect(compiled.status).toBe("complete");
    const runtime = new MessageRuntime(
      new BlockRuntimePool(
        () => createInProcessTransport({ tags: ["Text"] }),
        6,
      ),
    );
    const container = document.createElement("div");
    document.body.appendChild(container);
    const root = createRoot(container);
    const flush = async () => {
      await act(async () => {
        for (let index = 0; index < 12; index += 1) await Promise.resolve();
      });
    };
    const originalHidden = Object.getOwnPropertyDescriptor(document, "hidden");

    try {
      await act(async () => {
        root.render(
          <CuteUiBlock
            blockId="interval-block"
            code={compiled.code!}
            sourceHash="interval-final"
            final
            runtime={runtime}
          />,
        );
      });
      await flush();
      expect(container.textContent).toContain("0");

      Object.defineProperty(document, "hidden", { configurable: true, value: true });
      document.dispatchEvent(new Event("visibilitychange"));
      await act(async () => {
        await vi.advanceTimersByTimeAsync(250);
        for (let index = 0; index < 8; index += 1) await Promise.resolve();
      });
      expect(container.textContent).toContain("0");

      Object.defineProperty(document, "hidden", { configurable: true, value: false });
      document.dispatchEvent(new Event("visibilitychange"));
      await act(async () => {
        await vi.advanceTimersByTimeAsync(250);
        for (let index = 0; index < 12; index += 1) await Promise.resolve();
      });
      expect(container.textContent).toContain("1");
      expect(bridgeMocks.dispatch).not.toHaveBeenCalled();
    } finally {
      if (originalHidden) Object.defineProperty(document, "hidden", originalHidden);
      await act(async () => root.unmount());
      await runtime.dispose();
    }
  });
});

describe("CuteUiBlock cached view restore", () => {
  it("renders the cached final view on first frame after remount, no blank placeholder", async () => {
    const transport: BlockTransport = {
      async load(code) {
        return renderOf(code);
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
    };
    const container = document.createElement("div");
    document.body.appendChild(container);
    const flush = async () => {
      await act(async () => {
        await Promise.resolve();
        await Promise.resolve();
        await Promise.resolve();
      });
    };

    const runtime1 = new MessageRuntime(new BlockRuntimePool(() => transport, 6));
    const root1 = createRoot(container);
    await act(async () => {
      root1.render(
        <CuteUiBlock blockId="cache-b1" code="cached-view" sourceHash="cache-h1" final history runtime={runtime1} />,
      );
    });
    await flush();
    expect(container.textContent).toContain("cached-view");
    await act(async () => root1.unmount());
    await runtime1.dispose();

    // 切回会话：新 runtime 控制器为空、沙箱 publish 永不返回，
    // 首帧仍须直接渲染缓存视图，不出现空白占位。
    const pendingTransport: BlockTransport = {
      load: () => new Promise<SandboxRender>(() => undefined),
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
    };
    const runtime2 = new MessageRuntime(new BlockRuntimePool(() => pendingTransport, 6));
    const root2 = createRoot(container);
    await act(async () => {
      root2.render(
        <CuteUiBlock blockId="cache-b1" code="cached-view" sourceHash="cache-h1" final history runtime={runtime2} />,
      );
    });
    expect(container.textContent).toContain("cached-view");
    expect(container.querySelector("[data-cute-pending]")).toBeNull();
    expect(container.querySelector(".cute-ui-block--fill")).toBeNull();
    await act(async () => root2.unmount());
    await runtime2.dispose();
  });

  it("clears the cached view when the strict render is legitimately empty", () => {
    const view = { tag: "Text", props: {}, children: ["x"] };
    rememberCachedView("cache-b2", "cache-h2", view);
    expect(peekCachedView("cache-b2", "cache-h2")).toBe(view);
    rememberCachedView("cache-b2", "cache-h2", null);
    expect(peekCachedView("cache-b2", "cache-h2")).toBeNull();
    // 哈希不同不串视图。
    rememberCachedView("cache-b2", "cache-h3", view);
    expect(peekCachedView("cache-b2", "cache-h2")).toBeNull();
    expect(peekCachedView("cache-b2", "cache-h3")).toBe(view);
  });
});
