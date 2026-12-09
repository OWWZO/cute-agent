import { existsSync, readFileSync, readdirSync, statSync } from "node:fs";
import { join, resolve } from "node:path";
import { describe, expect, it } from "vitest";

import { TOOL_CATALOG } from "./toolCatalog";

const REPO_DOMAIN = resolve(process.cwd(), "../Cute-agent-domain/src/main/java");
const BACKEND_TOOL_DIR = join(
  REPO_DOMAIN,
  "org/wwz/ai/domain/agent/runtime/tool"
);
const TOOL_OUTPUT_NAMES = join(
  REPO_DOMAIN,
  "org/wwz/ai/domain/agent/ledger/model/tooloutput/ToolOutputNames.java"
);

function collectJavaSources(dir: string): string[] {
  const files: string[] = [];
  for (const entry of readdirSync(dir)) {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) {
      files.push(...collectJavaSources(full));
    } else if (entry.endsWith(".java")) {
      files.push(full);
    }
  }
  return files;
}

function baseToolCommands(): string[] {
  return TOOL_CATALOG
    .filter((item) => item.kind === "base-tool")
    .flatMap((item) => item.functions)
    .map((fn) => String(fn.command || "").trim())
    .filter(Boolean);
}

describe("tool catalog contract", () => {
  it("只展示当前挂载的原子取数工具，不再展示已退役的 data_analysis 与 get_data", () => {
    const commands = baseToolCommands();

    // AgentToolCollectionFactory 已明确不再挂载 data_analysis，UI 不能再展示它。
    expect(commands).not.toContain("data_analysis");
    expect(commands).not.toContain("get_data");
    expect(commands).toEqual(
      expect.arrayContaining([
        "list_data_sources",
        "recall_schema",
        "get_model_schema",
        "run_sql",
      ])
    );
  });

  it("每个 base tool 名称都能在后端运行时源码中找到注册常量", () => {
    if (!existsSync(BACKEND_TOOL_DIR)) {
      // 允许 ui-only checkout；全仓 CI 会执行下面的断言。
      return;
    }
    const sources = collectJavaSources(BACKEND_TOOL_DIR);
    if (existsSync(TOOL_OUTPUT_NAMES)) {
      sources.push(TOOL_OUTPUT_NAMES);
    }
    const backendText = sources
      .map((path) => readFileSync(path, "utf8"))
      .join("\n");

    const missing = baseToolCommands().filter(
      (name) => !backendText.includes(`"${name}"`)
    );

    expect(missing).toEqual([]);
  }, 15_000);
});
