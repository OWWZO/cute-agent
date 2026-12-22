import { describe, expect, it, vi } from "vitest";

import { filterPaletteCommands, type PaletteCommand } from "./CommandPalette";

const commands: PaletteCommand[] = [
  { id: "new-chat", label: "新建任务", keywords: "new chat", run: vi.fn() },
  { id: "view-models", label: "切换到模型", keywords: "models", run: vi.fn() },
  { id: "shortcuts", label: "键盘快捷键", run: vi.fn() },
];

describe("filterPaletteCommands", () => {
  it("空查询返回全部命令", () => {
    expect(filterPaletteCommands(commands, "  ")).toHaveLength(3);
  });

  it("按标签与关键词匹配（大小写不敏感）", () => {
    expect(filterPaletteCommands(commands, "模型").map((c) => c.id)).toEqual([
      "view-models",
    ]);
    expect(filterPaletteCommands(commands, "NEW").map((c) => c.id)).toEqual([
      "new-chat",
    ]);
    expect(filterPaletteCommands(commands, "不存在")).toEqual([]);
  });
});
