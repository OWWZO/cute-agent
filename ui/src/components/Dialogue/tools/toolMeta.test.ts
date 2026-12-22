import { describe, expect, it } from "vitest";
import {
  extractToolFilePath,
  normalizeToolName,
  toolCallIntent,
  toolChip,
  toolLabel,
  toolSummary,
} from "./toolMeta";

describe("toolMeta", () => {
  it("normalizes aliases", () => {
    expect(normalizeToolName("shell")).toBe("bash");
    expect(normalizeToolName("web_search")).toBe("search");
    expect(normalizeToolName("Read")).toBe("read");
  });

  it("归一 ZCode 的 execute 工具名到 bash", () => {
    expect(normalizeToolName("execute")).toBe("bash");
    expect(normalizeToolName("Execute")).toBe("bash");
    expect(normalizeToolName("exec")).toBe("bash");
  });

  it("summarizes read path with range", () => {
    expect(
      toolSummary(
        "read",
        JSON.stringify({ file_path: "src/a.ts", offset: 10, limit: 20 })
      )
    ).toBe("src/a.ts:10-30");
  });

  it("hides empty object in collapsed header", () => {
    expect(toolSummary("bash", "{}")).toBe("");
    expect(toolSummary("bash", "{}", true)).toBe("{}");
  });

  it("treats missing arguments as empty instead of throwing", () => {
    expect(toolSummary("read", undefined)).toBe("");
    expect(toolSummary("read", null)).toBe("");
    expect(extractToolFilePath(undefined)).toBeUndefined();
    expect(extractToolFilePath(null)).toBeUndefined();
  });

  it("summarizes bash command", () => {
    expect(
      toolSummary("bash", JSON.stringify({ command: "ls -la" }))
    ).toBe("ls -la");
  });

  it("prefers intent for code-like tools", () => {
    const intent = "下载年报并保存到工作区";
    for (const name of [
      "bash",
      "exec_command",
      "write_stdin",
      "code_execution",
      "code_mode",
      "browser",
      "agent_browser",
      "host_cli",
    ]) {
      expect(
        toolSummary(
          name,
          JSON.stringify({
            intent,
            command: "curl -L https://example.com/report.pdf",
            source: "print('ignored')",
            args: ["browser", "click", "@e3"],
          })
        )
      ).toBe(intent);
    }
  });

  it("toolCallIntent 只读取代码型工具的 intent，并兼容流式未闭合参数", () => {
    expect(
      toolCallIntent(
        "code_mode",
        '{"intent":"检查科学绘图库是否可用","source":"import scipy'
      )
    ).toBe("检查科学绘图库是否可用");
    expect(
      toolCallIntent(
        "exec_command",
        JSON.stringify({ intent: "  查看工作目录\n和 Python 版本  " })
      )
    ).toBe("查看工作目录 和 Python 版本");
    expect(
      toolCallIntent("read", JSON.stringify({ intent: "这不是读取工具的描述" }))
    ).toBe("");
    expect(toolCallIntent("code_execution", '{"intent":"   "}')).toBe("");
  });

  it("falls back when intent is blank", () => {
    expect(
      toolSummary("bash", JSON.stringify({ intent: "  ", command: "ls -la" }))
    ).toBe("ls -la");
  });

  it("摘要与展开区共用命令字段优先级（input 也能出摘要）", () => {
    expect(
      toolSummary("bash", JSON.stringify({ input: "echo hi" }))
    ).toBe("echo hi");
  });

  it("labels and chips", () => {
    expect(toolLabel("web_search")).toBe("搜索");
    expect(toolLabel("exec_command")).toBe("执行命令");
    expect(toolLabel("write_stdin")).toBe("终端写入");
    expect(toolLabel("code_execution")).toBe("运行 Python");
    expect(toolLabel("code_mode")).toBe("运行 JS");
    expect(toolLabel("host_cli")).toBe("主机 CLI");
    expect(toolLabel("image_generation_tool")).toBe("生成图片");
    expect(
      toolChip({
        name: "read",
        arg: "{}",
        output: ["a", "b", "c"],
      })
    ).toBe("3 lines");
  });
});

describe("toolSummary glob", () => {
  it("pattern + path 拼成 'pattern in path'", () => {
    expect(
      toolSummary(
        "glob",
        JSON.stringify({
          pattern: "*.ts",
          path: "src"
        })
      )
    ).toBe("*.ts  in src");
  });

  it("只有 pattern 时退回 pattern 本身", () => {
    expect(toolSummary("glob", JSON.stringify({ pattern: "*.ts" }))).toBe("*.ts");
  });

  it("path 缺省时用 cwd 兜底，不漏成原始入参", () => {
    expect(toolSummary("glob", JSON.stringify({ cwd: "packages/ui" }))).toBe(
      "packages/ui"
    );
  });

  it("pattern 和路径都没有时只报参数规模，不露原始入参", () => {
    expect(toolSummary("glob", '{"limit":5}')).toBe("参数 1 项");
  });
});

describe("toolSummary grep/search 的回退", () => {
  it("只有 path 时显示 path，不退化成原始 JSON", () => {
    expect(toolSummary("grep", JSON.stringify({ path: "src" }))).toBe("src");
    expect(toolSummary("search", JSON.stringify({ path: "src" }))).toBe("src");
  });

  it("path 缺省时用 glob / include 兜底", () => {
    expect(toolSummary("grep", JSON.stringify({ glob: "*.ts" }))).toBe("*.ts");
    expect(toolSummary("grep", JSON.stringify({ include: "*.tsx" }))).toBe("*.tsx");
  });

  it("pattern + path 仍拼成 'pattern in path'", () => {
    expect(
      toolSummary(
        "grep",
        JSON.stringify({
          pattern: "TODO",
          path: "src"
        })
      )
    ).toBe("TODO  in src");
  });

  it("只有 pattern 时显示 pattern", () => {
    expect(toolSummary("grep", JSON.stringify({ pattern: "TODO" }))).toBe("TODO");
  });

  it("AgentList 摘要不展示原始查询参数", () => {
    expect(
      toolSummary("AgentList", '{"limit":20,"includeTerminal":true}')
    ).toBe("列出子智能体");
  });
  it("未知工具摘要不露原始 JSON 与内部 ID", () => {
    expect(
      toolSummary("some_new_tool", '{"session_id":"abc123","limit":3}')
    ).toBe("参数 2 项");
    expect(
      toolSummary("some_new_tool", '{"title":"整理周报","id":"x1"}')
    ).toBe("整理周报");
    expect(toolSummary("some_new_tool", "{broken json")).toBe("参数");
  });
});
