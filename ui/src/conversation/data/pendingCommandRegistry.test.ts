import { beforeEach, describe, expect, it, vi } from "vitest";

import { pendingCommandRegistry } from "./pendingCommandRegistry";

function createStorage(): Storage {
  const map = new Map<string, string>();
  return {
    getItem: (key: string) => (map.has(key) ? (map.get(key) as string) : null),
    setItem: (key: string, value: string) => {
      map.set(key, value);
    },
    removeItem: (key: string) => {
      map.delete(key);
    },
    clear: () => map.clear(),
    key: (index: number) => Array.from(map.keys())[index] ?? null,
    get length() {
      return map.size;
    },
  } as unknown as Storage;
}

function command(index: number, text = `命令 ${index}`) {
  return {
    commandId: `cmd-${index}`,
    requestId: `req-${index}`,
    sessionId: "s1",
    text,
  };
}

describe("pendingCommandRegistry", () => {
  beforeEach(() => {
    vi.stubGlobal("window", { localStorage: createStorage() });
  });

  it("记录后能按会话列出并命中相同文案", () => {
    pendingCommandRegistry.add(command(1, "继续"));

    expect(pendingCommandRegistry.list("s1")).toHaveLength(1);
    expect(pendingCommandRegistry.findInflightText("s1", "  继续  ")?.commandId).toBe(
      "cmd-1"
    );
    expect(pendingCommandRegistry.hasInflightText("s1", "别的")).toBe(false);
  });

  it("超过 20 条时淘汰最旧记录，账本不再无限增长", () => {
    for (let index = 1; index <= 25; index++) {
      pendingCommandRegistry.add(command(index));
    }

    const items = pendingCommandRegistry.list("s1");
    expect(items).toHaveLength(20);
    expect(items[0].commandId).toBe("cmd-6");
    expect(items[19].commandId).toBe("cmd-25");
  });

  it("超长文本只保留前 8000 字符", () => {
    pendingCommandRegistry.add(command(1, "长".repeat(12_000)));

    const stored = pendingCommandRegistry.list("s1")[0];
    expect(stored.text).toHaveLength(8_000);
  });

  it("读取历史膨胀数据时也按容量截断", () => {
    const legacy = Array.from({ length: 30 }, (_, index) => ({
      ...command(index + 1),
      issuedAt: Date.now(),
    }));
    window.localStorage.setItem(
      "cute.pending-command.v1:s1",
      JSON.stringify(legacy)
    );

    const items = pendingCommandRegistry.list("s1");
    expect(items).toHaveLength(20);
    expect(items[0].commandId).toBe("cmd-11");
  });

  it("确认或拒绝后移除对应记录", () => {
    pendingCommandRegistry.add(command(1));
    pendingCommandRegistry.add(command(2));

    pendingCommandRegistry.resolveAccepted("s1", "cmd-1");
    pendingCommandRegistry.resolveRejected("s1", "cmd-2");

    expect(pendingCommandRegistry.list("s1")).toEqual([]);
  });
});
