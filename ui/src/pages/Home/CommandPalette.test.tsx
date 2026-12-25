import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";

import { CommandPalette, filterPaletteCommands } from "./CommandPalette";

const session = {
  sessionId: "s1",
  title: "搜索目标会话",
  status: "SUCCESS",
  latestQueryText: "q",
  runCount: 1,
  finishedRunCount: 1,
  failedRunCount: 0,
  startedAt: "2026-01-01T00:00:00",
  lastActiveAt: "2026-01-01T00:00:00",
};

describe("CommandPalette sessions 模式", () => {
  it("只搜会话：不展示命令，标题与占位都是搜索会话", () => {
    const html = renderToStaticMarkup(
      <CommandPalette
        mode="sessions"
        open
        onOpenChange={() => {}}
        commands={[
          { id: "new-chat", label: "新建任务", run: () => {} },
        ]}
        recentSessions={[session]}
        searchResults={null}
        searchLoading={false}
        onSearchSessions={() => {}}
        onSelectSession={() => {}}
      />
    );
    expect(html).toContain("搜索会话");
    expect(html).not.toContain("新建任务");
  });

  it("filterPaletteCommands 按标签与关键词过滤", () => {
    const commands = [
      { id: "a", label: "新建任务", keywords: "new", run: () => {} },
      { id: "b", label: "主题", keywords: "theme", run: () => {} },
    ];
    expect(filterPaletteCommands(commands, "theme")).toHaveLength(1);
    expect(filterPaletteCommands(commands, "")).toHaveLength(2);
  });
});

describe("CommandPalette 挂载与焦点（问题 9）", () => {
  it("未打开且未预载时不挂载列表", () => {
    const html = renderToStaticMarkup(
      <CommandPalette
        open={false}
        onOpenChange={() => {}}
        commands={[{ id: "new-chat", label: "新建任务", run: () => {} }]}
        recentSessions={[session]}
        searchResults={null}
        searchLoading={false}
        onSearchSessions={() => {}}
        onSelectSession={() => {}}
      />
    );
    expect(html).toBe("");
  });

  it("禁止 forceMount 保活：Radix modal Content 常驻会锁 body pointer-events 整页点不了", () => {
    const read = (rel: string) =>
      readFileSync(resolve(import.meta.dirname, rel), "utf8");
    // 只查 JSX/props 用法，注释里提及 forceMount 警告不算。
    for (const source of [
      read("./CommandPalette.tsx"),
      read("../../components/ui/command.tsx"),
      read("../../components/ui/dialog.tsx"),
    ]) {
      expect(source).not.toMatch(/forceMount\s*[=}]|forceMount\?:/);
    }
  });
});
