import { afterAll, beforeEach, describe, expect, it, vi } from "vitest";

import {
  clearViewedSessionId,
  readInitialViewedSessionId,
  readViewedSessionId,
  writeViewedSessionId,
} from "./viewedSessionStorage";

describe("viewedSessionStorage", () => {
  const memory = new Map<string, string>();
  vi.stubGlobal("window", {
    sessionStorage: {
      getItem: (key: string) => memory.get(key) ?? null,
      setItem: (key: string, value: string) => {
        memory.set(key, value);
      },
      removeItem: (key: string) => {
        memory.delete(key);
      },
      clear: () => memory.clear(),
    },
  });

  afterAll(() => {
    vi.unstubAllGlobals();
  });

  beforeEach(() => {
    memory.clear();
  });

  it("按 scope 读写当前查看会话", () => {
    writeViewedSessionId("task", "session-1");

    expect(readViewedSessionId("task")).toBe("session-1");
    expect(readViewedSessionId("dataAgent")).toBeNull();
  });

  it("清除后不再恢复", () => {
    writeViewedSessionId("task", "session-1");
    clearViewedSessionId("task");

    expect(readViewedSessionId("task")).toBeNull();
  });

  it("空会话 ID 不写入", () => {
    writeViewedSessionId("task", "");

    expect(readViewedSessionId("task")).toBeNull();
  });

  it("只有 reload 才消费恢复指针", () => {
    writeViewedSessionId("task", "session-1");

    expect(readInitialViewedSessionId("task", "reload")).toBe("session-1");
    expect(readInitialViewedSessionId("task", "cold_start")).toBeNull();
  });
});
