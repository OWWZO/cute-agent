import { describe, expect, it } from "vitest";

import { resolveGlobalShortcut } from "./KeyboardShortcuts";

const base = {
  key: "",
  metaKey: false,
  ctrlKey: false,
  altKey: false,
  shiftKey: false,
  target: null,
};

describe("resolveGlobalShortcut", () => {
  it("⌘K / Ctrl+K 打开命令面板，⌘⇧O 新建，⌘/ 说明", () => {
    expect(resolveGlobalShortcut({ ...base, key: "k", metaKey: true })).toBe("palette");
    expect(resolveGlobalShortcut({ ...base, key: "K", ctrlKey: true })).toBe("palette");
    expect(
      resolveGlobalShortcut({ ...base, key: "O", metaKey: true, shiftKey: true })
    ).toBe("new-chat");
    expect(resolveGlobalShortcut({ ...base, key: "/", ctrlKey: true })).toBe("shortcuts");
  });

  it("裸 K/O 不触发，带 Alt 不触发，⌘⇧K 不冒充面板", () => {
    expect(resolveGlobalShortcut({ ...base, key: "k" })).toBeNull();
    expect(
      resolveGlobalShortcut({ ...base, key: "k", metaKey: true, altKey: true })
    ).toBeNull();
    expect(
      resolveGlobalShortcut({ ...base, key: "K", metaKey: true, shiftKey: true })
    ).toBeNull();
  });
});
