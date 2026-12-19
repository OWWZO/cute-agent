import { renderToStaticMarkup } from "react-dom/server";
import { createElement } from "react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import {
  resolveToolRendererKind,
  ToolCallView,
} from "./toolRegistry";
import type { ConversationRow, ToolCallPayload } from "@/conversation/protocol/rows";
import {
  toAgentToolCardModel,
  toReadToolCardModel,
  toToolCardModel,
  type ToolCardModel,
} from "@/conversation/render/toolCardModel";
import { toolPreviewRefFromModel } from "@/conversation/render/toolPreviewRef";
import { buildEditDiffCode, editDiffStats, formatEditDiffChip } from "./toolDiff";
import { normalizeToolName } from "./toolMeta";
import {
  resetToolCardOpenState,
  setToolCardOpen,
} from "./toolCardOpenState";
import { GenericToolCall } from "./GenericToolCall";
import { EditToolCall } from "./EditToolCall";
import { ReadToolCall } from "./ReadToolCall";
import { McpToolCall } from "./McpToolCall";
import { ToolParametersView } from "./ToolCallDetails";

type ToolRow = Extract<ConversationRow, { kind: "toolCall" }>;

function toolRow(
  payload: ToolCallPayload,
  overrides: Partial<ToolRow> = {}
): ToolRow {
  return {
    protocolVersion: "3.0",
    rowId: "row-tool",
    entityId: "row-tool",
    sessionId: "session-1",
    runId: "req-1",
    turnId: "req-1",
    kind: "toolCall",
    status: "COMPLETED",
    orderKey: 1,
    createdAt: "2026-12-17T09:00:00Z",
    updatedAt: "2026-12-17T09:00:00Z",
    payload,
    ...overrides,
  };
}

function modelOf(payload: ToolCallPayload, overrides?: Partial<ToolRow>) {
  return toToolCardModel(toolRow(payload, overrides));
}

function readModelOf(payload: ToolCallPayload) {
  const model = toReadToolCardModel(modelOf(payload));
  if (!model) {
    throw new Error("expected read tool card");
  }
  return model;
}

function viewOf(model: ToolCardModel) {
  return createElement(ToolCallView, {
    model,
    previewRef: toolPreviewRefFromModel(model),
  });
}

function expandedViewOf(
  model: ToolCardModel,
  props: Partial<Parameters<typeof ToolCallView>[0]> = {}
) {
  return createElement(ToolCallView, {
    model,
    previewRef: toolPreviewRefFromModel(model),
    defaultExpanded: true,
    ...props,
  });
}

// 折叠状态是模块级持久表（对齐 ZCode toolLayoutOpenState）。
// 用例里所有工具都复用同一个 id，必须逐条清空，否则前一条的展开态会漏进下一条。
beforeEach(() => {
  resetToolCardOpenState();
});

describe("toolRegistry", () => {
  it("只按 display.kind 分流，不再看工具名", () => {
    // 名字是 Bash，但服务端判定这次调用是文件差异 -> 走 edit 渲染器。
    expect(
      resolveToolRendererKind(
        modelOf({
          toolName: "Bash",
          status: "success",
          output: {
            text: "",
            display: { kind: "file_diff", path: "a.ts", patch: "@@\n-a\n+b" },
          },
        })
      )
    ).toBe("edit");

    expect(
      resolveToolRendererKind(
        modelOf({
          toolName: "workspace_read",
          status: "success",
          output: {
            text: "",
            display: { kind: "read", path: "a.ts", snippet: "const a = 1;" },
          },
        })
      )
    ).toBe("read");

    expect(
      resolveToolRendererKind(
        modelOf({
          toolName: "mcp__filesystem__read_file",
          status: "success",
          output: {
            text: "ok",
            display: {
              kind: "mcp",
              serverName: "filesystem",
              toolName: "read_file",
              result: "ok",
            },
          },
        })
      )
    ).toBe("mcp");

    expect(
      resolveToolRendererKind(
        modelOf({
          toolName: "Bash",
          status: "success",
          output: { text: "build ok", display: { kind: "text", text: "build ok" } },
        })
      )
    ).toBe("generic");
  });

  it("Agent 卡必须带真实派发身份，否则降级为普通工具卡", () => {
    const withIdentity = modelOf({
      toolName: "SendMessage",
      status: "success",
      output: {
        text: "",
        display: {
          kind: "agent",
          agentId: "agent-1",
          status: "completed",
          summary: "Agent agent-1 resumed in the background.",
        },
      },
    });
    expect(withIdentity.presentation.kind).toBe("agent");

    const withoutIdentity = modelOf({
      toolName: "AgentList",
      status: "success",
      inputText: "{}",
      output: {
        text: '{"count":0,"agents":[]}',
        display: {
          kind: "agent",
          status: "completed",
          summary: "只列出当前 Agent 直接派发的子 Agent",
        },
      },
    });
    expect(withoutIdentity.presentation.kind).toBe("generic");
  });

  it("keeps failed tools in the normal collapsible tool row", () => {
    const failed: ToolCallPayload[] = [
      {
        toolName: "Fetch",
        status: "error",
        inputText: '{"url":"https://example.com"}',
        output: { text: "request timed out" },
        error: { message: "request timed out" },
      },
      {
        toolName: "workspace_edit",
        status: "error",
        inputText: '{"path":"a.ts","old_string":"x","new_string":"y"}',
        output: { text: "old_string not found" },
        error: { message: "old_string not found" },
      },
      {
        toolName: "Bash",
        status: "error",
        inputText: '{"command":"exit 1"}',
        output: { text: "command failed" },
        error: { message: "command failed" },
      },
    ];

    for (const payload of failed) {
      const model = modelOf(payload, { status: "FAILED" });
      const html = renderToStaticMarkup(
        createElement(ToolCallView, {
          model,
          previewRef: toolPreviewRefFromModel(model),
          defaultExpanded: true,
        })
      );
      expect(html).toContain("执行失败");
      expect(html).toContain("is-error");
      expect(html).toContain("kimi-tool-row-head");
      expect(html).toContain("kimi-tool-row-toggle");
      expect(html).not.toContain('data-testid="tool-failure"');
    }
  });

  it("does not render a completed generic tool with no visible content", () => {
    const html = renderToStaticMarkup(
      viewOf(modelOf({ toolName: "Bash", status: "success" }))
    );

    // 外层 `div.w-full` 是 ToolCallView 的进场动画壳，不属于工具卡本身。
    expect(html).not.toContain("kimi-tool-row");
  });

  it("keeps generic tool results expandable inline instead of opening workspace", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf({
          toolName: "workspace_grep",
          status: "success",
          inputText: '{"pattern":"Controller"}',
          output: { text: "found Controller" },
        }),
        // 展开体的内容只在展开后才进 DOM（对齐 ZCode ToolLayout「未展开不渲染 children」），
        // 所以这里必须显式展开才能断言段标题与结果文本。
        defaultExpanded: true,
      })
    );

    expect(html).toContain('aria-expanded="true"');
    expect(html).toContain("调用详情");
    expect(html).toContain("kimi-tool-detail");
    expect(html).toContain("found Controller");
  });

  it("默认折叠：不传 defaultExpanded 时收起，入参/出参不进 DOM", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf({
          toolName: "workspace_grep",
          status: "success",
          inputText: '{"pattern":"Controller"}',
          output: { text: "found Controller" },
        }),
      })
    );

    // 时间线不再传 defaultExpanded（此前是 step.active），卡片一律从收起态开始。
    expect(html).toContain('aria-expanded="false"');
    expect(html).not.toContain("参数");
    expect(html).not.toContain("found Controller");
  });

  it("入参流默认折叠：参数不进 DOM，点头部才展开", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf(
          {
            toolName: "Bash",
            status: "inputStreaming",
            inputText: '{"command":"ls -la"}',
          },
          { status: "RUNNING" }
        ),
      })
    );

    expect(html).toContain('data-testid="generic-tool-arg-stream"');
    // 头部可点且默认收起 —— 入参不会自己摊开
    expect(html).toContain('aria-expanded="false"');
    expect(html).not.toContain("ls -la");
  });

  it("renders canvas_publish as a previewable tool card", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "canvas_publish",
          status: "success",
          inputText: '{"html_path":"pages/index.html"}',
          output: {
            text: "Canvas published.",
            display: {
              kind: "artifacts",
              summary: "Canvas published.",
              files: [{ name: "index.html", path: "pages/index.html" }],
            },
          },
        })
      )
    );

    expect(html).toContain("发布画布");
    expect(html).toContain("Canvas published.");
    expect(html).toContain("pages/index.html");
  });

  it("read 卡的文件名 chip 可点击打开右侧文件内容", () => {
    const onOpenToolDiff = vi.fn();
    const html = renderToStaticMarkup(
      createElement(ReadToolCall, {
        model: readModelOf({
          toolName: "Read",
          status: "success",
          inputText: '{"path":"src/app/main.ts"}',
          output: {
            text: "",
            display: {
              kind: "read",
              path: "src/app/main.ts",
              snippet: "1\tconst a = 1;",
            },
          },
        }),
        onOpenToolDiff,
      })
    );

    // 正常读取：chip 是 button（可点击打开右侧）
    expect(html).toContain("main.ts");
    expect(html).toContain("<button");
    // 正文默认折叠（body 带 inert）
    expect(html).toContain("kimi-tool-row-body");
  });

  it("read 卡出错时展开显示真实错误，而不是红色空壳", () => {
    const html = renderToStaticMarkup(
      createElement(ReadToolCall, {
        model: readModelOf({
          toolName: "Read",
          status: "error",
          inputText: '{"path":"missing.ts"}',
          output: {
            text: "ENOENT: no such file",
            display: { kind: "read", path: "missing.ts" },
          },
          error: { message: "ENOENT: no such file" },
        }),
      })
    );

    // 全局 ToolFailureCard 移除后，失败原因必须留在卡片里可展开查看。
    // 正文本身是折叠态（收起时故意卸载 children），这里只验证展开入口存在；
    // 错误文本的读取由 toolPreviewSource 的 Read 失败用例覆盖。
    expect(html).toContain("kimi-tool-row-toggle");
    expect(html).toContain("执行失败");
  });

  it("keeps edit diff inline（成功态不出 Result）", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "Edit",
          status: "success",
          inputText: JSON.stringify({
            path: "a.ts",
            old_string: "old",
            new_string: "new",
          }),
          output: { text: "updated a.ts" },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain('aria-expanded="true"');
    expect(html).toContain("a.ts");
    // 展开体里是内联 diff，不是 toolResult 的 JSON 转储
    // （ZCode `diffToolStrategy` 的 `showOutput: Boolean(errorText)`）
    expect(html).toContain("kimi-inline-diff");
    expect(html).not.toContain("updated a.ts");
  });

  it("pretty prints JSON input and output inside the tool row", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf({
          // 用非 execute 工具：Bash 已改走 `$ 命令` + 吸底输出（见 Stage 5 用例），
          // 这里的意图是验证通用卡对 JSON 入参 / 出参的美化打印。
          toolName: "WebFetch",
          status: "success",
          inputText: JSON.stringify({
            url: "https://example.test",
            options: { hidden: false },
          }),
          output: {
            text: JSON.stringify({ ok: true, files: ["a.ts", "b.ts"] }),
            display: { kind: "text", text: "a.ts" },
          },
        }),
        defaultExpanded: true,
      })
    );

    // 结果区先展示出参 JSON；入参收进默认收起的「调用详情」，不再同时铺开。
    expect(html.match(/data-testid="tool-json-block"/g)).toHaveLength(1);
    expect(html).toContain("调用详情");
    expect(html).toContain("files");
    expect(html).toContain("a.ts");
  });
});

describe("editDiffStats chip", () => {
  it("computes +A −B from old_string/new_string", () => {
    const arg = JSON.stringify({
      path: "a.ts",
      old_string: "a\nb\nc",
      new_string: "a\nx\nc\nd",
    });
    const stats = editDiffStats("Edit", arg);
    expect(stats).toEqual({ added: 2, removed: 1 });
    expect(formatEditDiffChip("Edit", arg)).toBe("+2 −1");
  });

  it("counts write content as added lines", () => {
    const arg = JSON.stringify({
      path: "new.ts",
      content: "one\ntwo\nthree",
    });
    expect(formatEditDiffChip("Write", arg)).toBe("+3 −0");
  });
});

describe("Stage 5 · 卡内展开区", () => {
  it("exec_command 卡渲染执行命令与吸底输出容器", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "exec_command",
          status: "success",
          inputText: '{"command":"npm run build"}',
          output: {
            text: "build ok",
            display: {
              kind: "exec_command",
              command: "npm run build",
              output: "build ok",
            },
          },
        })
      )
    );

    expect(html).toContain("执行命令");
    expect(html).toContain("npm run build");
    expect(html).toContain("build ok");
    expect(html).toContain('data-testid="bash-output-scroll"');
    expect(html).toContain('data-following="true"');
    expect(html).not.toContain("exit_code");
    expect(html).not.toContain("produced_files");
  });

  it("mcp 卡以「结果」为一级内容，参数收进「调用详情」二级折叠", () => {
    const html = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf({
          toolName: "mcp__filesystem__read_file",
          status: "success",
          inputText: '{"path":"src/a.ts"}',
          output: {
            text: "line one\nline two\nline three",
            display: {
              kind: "mcp",
              serverName: "filesystem",
              toolName: "read_file",
              result: "line one\nline two\nline three",
              parameters: { path: "src/a.ts" },
            },
          },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("结果");
    expect(html).toContain("自动换行");
    expect(html).toContain("复制结果");
    expect(html).toContain('data-testid="mcp-result-surface"');
    expect(html).toContain("调用详情");
    expect(html).toContain('data-testid="mcp-call-details-trigger"');
    expect(html).toContain('aria-expanded="false"');
    expect(html).toContain("Read file");
    expect(html).toContain("Filesystem");
  });

  it("mcp 短结果走 compact 分支：不套代码块、不给结果标题", () => {
    const html = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf({
          toolName: "mcp__filesystem__read_file",
          status: "success",
          inputText: '{"path":"src/a.ts"}',
          output: {
            text: "file contents",
            display: {
              kind: "mcp",
              serverName: "filesystem",
              toolName: "read_file",
              result: "file contents",
            },
          },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("file contents");
    expect(html).toContain('data-testid="mcp-result-surface"');
    expect(html).not.toContain("自动换行");
  });

  it("空卡不再回退到原始 JSON", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf({ toolName: "SomeUnknownTool", status: "success" }),
        defaultExpanded: true,
      })
    );

    expect(html).toBe("");
    expect(html).not.toContain('data-testid="tool-raw-json"');
  });

  it("mcp 运行中只展示摘要，不读取 inputText", () => {
    const html = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf(
          {
            toolName: "mcp__filesystem__read_file",
            status: "inputStreaming",
            inputText: '{"path":"src/a.ts"}',
            output: {
              display: {
                kind: "mcp",
                serverName: "filesystem",
                toolName: "read_file",
              },
            },
          },
          { status: "RUNNING" }
        ),
      })
    );

    expect(html).not.toContain('data-testid="mcp-tool-arg-stream"');
    expect(html).toContain("MCP");
    expect(html).toContain("Read file");
    expect(html).not.toContain('data-testid="mcp-expanded-content"');
  });

  it("mcp progress 显示在当前工具卡，缺失字段时保持旧布局", () => {
    const withProgress = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf(
          {
            toolName: "mcp__filesystem__read_file",
            status: "running",
            output: {
              display: {
                kind: "mcp",
                serverName: "filesystem",
                toolName: "read_file",
                progressText: "已处理 3/10",
                progressPercent: 30,
              },
            },
          },
          { status: "RUNNING" }
        ),
        defaultExpanded: true,
      })
    );
    expect(withProgress).toContain('data-testid="mcp-progress-surface"');
    expect(withProgress).toContain("已处理 3/10");
    expect(withProgress).toContain("30%");

    const withoutProgress = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf(
          {
            toolName: "mcp__filesystem__read_file",
            status: "running",
            output: {
              display: {
                kind: "mcp",
                serverName: "filesystem",
                toolName: "read_file",
              },
            },
          },
          { status: "RUNNING" }
        ),
        defaultExpanded: true,
      })
    );
    expect(withoutProgress).not.toContain('data-testid="mcp-progress-surface"');
  });

  it("完成态没有结果的 mcp 不再留下死行", () => {
    const html = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf({
          toolName: "mcp__filesystem__read_file",
          status: "success",
        }),
      })
    );

    expect(html).toBe("");
  });

  it("完成态没有路径的 read 不再留下死行", () => {
    const html = renderToStaticMarkup(
      createElement(ReadToolCall, {
        model: readModelOf({
          toolName: "Read",
          status: "success",
          output: { text: "", display: { kind: "read" } },
        }),
      })
    );

    expect(html).toBe("");
  });
});

describe("Cute-agent 真实工具名（workspace_* 前缀）", () => {
  it("workspace_* 归一化后可被 toolDiff 直接消费（patch 能构造出来）", () => {
    const arg = JSON.stringify({
      path: "src/a.ts",
      old_string: "one\ntwo",
      new_string: "one\ntwo!",
    });
    expect(normalizeToolName("workspace_edit")).toBe("edit");
    expect(
      buildEditDiffCode({
        name: "workspace_edit",
        arg,
      })
    ).toContain("-two");
    expect(editDiffStats("workspace_edit", arg)).toEqual({
      added: 1,
      removed: 1,
    });
  });

  it("workspace_read 的 chip 可点开右侧文件内容", () => {
    const onOpenToolDiff = vi.fn();
    const html = renderToStaticMarkup(
      createElement(ReadToolCall, {
        model: readModelOf({
          toolName: "workspace_read",
          status: "success",
          inputText: '{"path":"src/app/main.ts"}',
          output: {
            text: "",
            display: { kind: "read", path: "src/app/main.ts" },
          },
        }),
        onOpenToolDiff,
      })
    );
    expect(html).toContain("main.ts");
    expect(html).toContain("<button");
  });

  it("workspace_edit 的 chip 可点开右侧 diff", () => {
    const onOpenToolDiff = vi.fn();
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "workspace_edit",
          status: "success",
          inputText: '{"path":"src/app/main.ts","old_string":"a","new_string":"b"}',
          output: {
            text: "",
            display: { kind: "file_diff", path: "src/app/main.ts" },
          },
        }),
        onOpenToolDiff,
      })
    );
    expect(html).toContain("main.ts");
    expect(html).toContain("<button");
  });

  it("workspace_glob / grep / list 命中各自图标分流（不落 generic 的 Wrench）", () => {
    expect(normalizeToolName("workspace_glob")).toBe("glob");
    expect(normalizeToolName("workspace_grep")).toBe("grep");
    expect(normalizeToolName("workspace_list")).toBe("ls");
  });

  it("code_execution 走运行 Python 卡", () => {
    expect(normalizeToolName("code_execution")).toBe("code_execution");
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "code_execution",
          status: "success",
          inputText: '{"source":"print(1)"}',
          output: {
            text: "1",
            display: {
              kind: "code_execution",
              source: "print(1)",
              stdout: "1",
            },
          },
        })
      )
    );
    expect(html).toContain("运行 Python");
    expect(html).toContain("print(1)");
    expect(html).toContain("1");
  });

  it("write_stdin 走终端写入卡并显示会话", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "write_stdin",
          status: "success",
          inputText: '{"session_id":"sess-12345678","chars":"ls\\n"}',
          output: {
            text: "a.txt",
            display: {
              kind: "write_stdin",
              sessionId: "sess-12345678",
              chars: "ls\n",
              output: "a.txt",
            },
          },
        })
      )
    );
    expect(html).toContain("终端写入");
    expect(html).toContain("会话 sess-123");
    expect(html).toContain("ls");
    expect(html).toContain("a.txt");
  });

  it("code_mode 走运行 JS 卡", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "code_mode",
          status: "success",
          inputText: '{"source":"async function main() { return 1; }"}',
          output: {
            text: "1",
            display: {
              kind: "code_mode",
              source: "async function main() { return 1; }",
              result: "1",
              toolCalls: 2,
            },
          },
        })
      )
    );
    expect(html).toContain("运行 JS");
    expect(html).toContain("async function main()");
    expect(html).toContain("2 次工具调用");
    expect(html).toContain("1");
  });

  it("host_cli 走主机 CLI 卡并展示 argv", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "host_cli",
          status: "success",
          inputText: '{"tool":"git","args":["status","--short"]}',
          output: {
            text: "M a.ts",
            display: {
              kind: "host_cli",
              tool: "git",
              args: ["status", "--short"],
              stdout: "M a.ts",
            },
          },
        })
      )
    );
    expect(html).toContain("主机 CLI");
    expect(html).toContain("git status --short");
    expect(html).toContain("M a.ts");
  });
});

describe("ZCode 对齐 · 专用工具卡", () => {
  it("search 只显示查找/列出摘要，不可展开", () => {
    const findHtml = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "workspace_grep",
          status: "success",
          output: {
            text: "found Controller",
            display: {
              kind: "search",
              mode: "find",
              query: "Controller",
              path: "src",
            },
          },
        })
      )
    );
    expect(findHtml).toContain("搜索");
    expect(findHtml).toContain("查找 Controller");
    expect(findHtml).not.toContain("kimi-tool-row-toggle");
    expect(findHtml).not.toContain("found Controller");

    const listHtml = renderToStaticMarkup(
      viewOf(
        modelOf({
          toolName: "workspace_list",
          status: "success",
          output: {
            text: "",
            display: { kind: "search", mode: "list", path: "src/components" },
          },
        })
      )
    );
    expect(listHtml).toContain("列出 src/components");
    expect(listHtml).not.toContain("kimi-tool-row-toggle");
  });

  it("todo 展示当前步骤、完成计数和步骤列表", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "TodoWrite",
          status: "success",
          inputText: '{"todos":[{"content":"旧数据"}]}',
          output: {
            text: '{"todos":[{"content":"旧数据"}]}',
            display: {
              kind: "todo",
              steps: [
                { id: "1", title: "检索资料", status: "completed" },
                { id: "2", title: "整理结论", status: "in_progress" },
                { id: "3", title: "输出报告", status: "pending" },
              ],
            },
          },
        })
      )
    );
    expect(html).toContain("待办");
    expect(html).toContain("整理结论");
    expect(html).toContain("1/3");
    expect(html).toContain("检索资料");
    expect(html).toContain("输出报告");
    expect(html).not.toContain("旧数据");
  });

  it("task_stop 展示任务类型、命令和结果", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "TaskStop",
          status: "success",
          output: {
            text: "stopped",
            display: {
              kind: "task_stop",
              taskId: "task-42",
              taskType: "shell",
              command: "npm run dev",
              message: "Successfully stopped task: task-42",
            },
          },
        })
      )
    );
    expect(html).toContain("停止任务");
    expect(html).toContain("task-42");
    expect(html).toContain("任务类型");
    expect(html).toContain("shell");
    expect(html).toContain("命令");
    expect(html).toContain("npm run dev");
    expect(html).toContain("Successfully stopped task: task-42");
  });

  it("SendMessage 展示摘要、目标和正文", () => {
    const model = modelOf({
      toolName: "SendMessage",
      status: "success",
      output: {
        text: "queued",
        display: {
          kind: "message",
          to: "agent-1",
          summary: "继续排查",
          message: "请继续检查配置",
          status: "queued",
        },
      },
    });
    const collapsed = renderToStaticMarkup(viewOf(model));
    expect(collapsed).toContain("给");
    expect(collapsed).toContain("agent-1");

    const html = renderToStaticMarkup(
      expandedViewOf(
        model
      )
    );
    expect(html).toContain("消息");
    expect(html).toContain("继续排查");
    expect(html).toContain("agent-1");
    expect(html).toContain("目标子智能体");
    expect(html).toContain("请继续检查配置");
  });

  it("EnterPlanMode 展示 markdown 指引", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "EnterPlanMode",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "plan_guidance",
              markdown: "先调研，再给出实施步骤。",
            },
          },
        })
      )
    );
    expect(html).toContain("已开启 Plan Mode");
    expect(html).toContain("先调研，再给出实施步骤。");
  });

  it("ExitPlanMode 展示计划预览卡并支持打开完整计划", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "ExitPlanMode",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "plan",
              planFilePath: ".cute/plans/tool-card.md",
              markdown: "## 步骤\n\n- 完成协议改造",
            },
          },
        }),
        { onOpenWorkspace: () => undefined }
      )
    );
    expect(html).toContain("计划");
    expect(html).toContain("tool-card.md");
    expect(html).toContain("查看完整计划");
    expect(html).toContain("完成协议改造");
  });

  it("AskUserQuestion 只展示题干和答案，不展示选项列表", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "AskUserQuestion",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "ask_user",
              questions: [
                {
                  id: "q1",
                  question: "选择哪个方案？",
                  answer: "方案 A",
                },
              ],
            },
          },
        })
      )
    );
    expect(html).toContain("已询问");
    expect(html).toContain("1 个问题");
    expect(html).toContain("选择哪个方案？");
    expect(html).toContain("方案 A");
  });

  it("AskUserQuestion 自动继续时显示提示文案", () => {
    const html = renderToStaticMarkup(
      viewOf(
        modelOf({
          toolName: "AskUserQuestion",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "ask_user",
              questions: [{ id: "q1", question: "是否继续？" }],
              autoContinued: true,
            },
          },
        })
      )
    );
    expect(html).toContain("未回答，已自动继续");
  });

  it("skill_view 展示技能名、参数和输出", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "skill_view",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "skill",
              name: "x-reply-style",
              args: "--draft",
              output: "技能已加载",
            },
          },
        })
      )
    );
    expect(html).toContain("技能");
    expect(html).toContain("x-reply-style");
    expect(html).toContain("--draft");
    expect(html).toContain("技能已加载");
  });

  it("exec_command 失败时显示错误文案而不是 exit_code", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf(
          {
            toolName: "exec_command",
            status: "error",
            output: {
              text: "permission denied",
              display: {
                kind: "exec_command",
                command: "rm -rf /tmp/x",
                output: "permission denied",
              },
            },
            error: { message: "permission denied" },
          },
          { status: "FAILED" }
        )
      )
    );
    expect(html).toContain("执行失败");
    expect(html).toContain("permission denied");
    expect(html).not.toContain("exit_code");
  });

  it("AgentList 渲染为对象列表，参数收进调用详情", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "AgentList",
          status: "success",
          inputText: '{"query":"explore"}',
          output: {
            text: "",
            display: {
              kind: "list",
              summary: "2 个子智能体",
              items: [
                {
                  title: "扫描登录模块",
                  subtitle: "Explore",
                  status: "running",
                },
                {
                  title: "整理接口文档",
                  subtitle: "general-purpose",
                  status: "completed",
                },
              ],
            },
          },
        })
      )
    );
    expect(html).toContain("子智能体");
    expect(html).toContain("扫描登录模块");
    expect(html).toContain("整理接口文档");
    expect(html).toContain("调用详情");
    expect(html).not.toContain("explore");
  });

  it("AgentList 无子智能体时展示空态", () => {
    const html = renderToStaticMarkup(
      viewOf(
        modelOf({
          toolName: "AgentList",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "list",
              summary: "暂无子智能体",
              emptyText: "暂无子智能体",
            },
          },
        })
      )
    );
    expect(html).toContain("暂无子智能体");
  });

  it("get_model_schema 渲染字段表与指标", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "get_model_schema",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "schema",
              summary: "表结构 · 销售",
              models: [
                {
                  code: "sales",
                  name: "销售",
                  columns: [
                    { id: "amount", name: "金额", type: "decimal", metric: true },
                    { id: "dt", name: "日期", type: "date", timeField: true },
                  ],
                  metrics: [
                    { code: "amount_sum", name: "销售额", formula: "sum(amount)" },
                  ],
                },
              ],
            },
          },
        })
      )
    );
    expect(html).toContain("表结构");
    expect(html).toContain("销售");
    expect(html).toContain("金额");
    expect(html).toContain("sum(amount)");
    expect(html).toContain("时间");
  });

  it("ToolDescribe 主内容展示说明，参数折叠在调用详情", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "ToolDescribe",
          status: "success",
          inputText: '{"name":"send_message"}',
          output: {
            text: "",
            display: {
              kind: "describe",
              name: "send_message",
              sourceName: "内置",
              description: "向子 Agent 发送一条消息",
              parameters: { to: "string", message: "string" },
            },
          },
        })
      )
    );
    expect(html).toContain("工具说明");
    expect(html).toContain("send_message");
    expect(html).toContain("向子 Agent 发送一条消息");
    expect(html).toContain("调用详情");
    expect(html).not.toContain("message: string");
  });

  it("产物卡展示文件与 OCR 文本，不展示 URL", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "image_ocr",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "artifacts",
              summary: "识别完成",
              files: [
                {
                  name: "invoice.png",
                  path: "data/invoice.png",
                  mime: "image/png",
                },
              ],
              text: "发票金额：￥1250",
            },
          },
        })
      )
    );
    expect(html).toContain("识别图片");
    expect(html).toContain("识别完成");
    expect(html).toContain("invoice.png");
    expect(html).toContain("发票金额：￥1250");
    expect(html).not.toContain("https://");
  });

  it("memory 渲染为字段卡，不铺开内部存储字段", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "memory",
          status: "success",
          inputText: '{"action":"add","target":"user","content":"喜欢简洁"}',
          output: {
            text: "",
            display: {
              kind: "keyvalue",
              summary: "新增记忆 · 用户画像 · 已新增",
              fields: [
                { label: "操作", value: "新增记忆" },
                { label: "目标", value: "用户画像" },
                { label: "结果", value: "已新增" },
                { label: "用量", value: "1301 / 1375 字符" },
              ],
            },
          },
        })
      )
    );
    expect(html).toContain("记忆");
    expect(html).toContain("新增记忆 · 用户画像 · 已新增");
    expect(html).toContain("1301 / 1375 字符");
    expect(html).toContain("调用详情");
    expect(html).not.toContain("owner_id");
    expect(html).not.toContain("MyBatisCuratedMemoryStore");
  });

  it("run_sql 渲染结果表格与 CSV 文件卡，不展示原始 JSON", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "run_sql",
          status: "success",
          inputText: '{"sql":"select amount from sales"}',
          output: {
            text: "",
            display: {
              kind: "table",
              summary: "查询成功 · 1 行",
              columns: [
                { name: "采购总价格", type: "DECIMAL" },
                { name: "采购量", type: "DECIMAL" },
              ],
              rows: [["1250.5", "3"]],
              rowCount: 1,
              file: {
                name: "sql_probe.csv",
                path: "test-tools/sql_probe.csv",
                mime: "text/csv",
              },
            },
          },
        })
      )
    );
    expect(html).toContain("问数");
    expect(html).toContain("查询成功 · 1 行");
    expect(html).toContain("采购总价格");
    expect(html).toContain("1250.5");
    expect(html).toContain("sql_probe.csv");
    expect(html).toContain("调用详情");
    expect(html).not.toContain("csvPath");
  });

  it("ReadMcpResource 渲染资源内容或错误提示，不展示 JSON 外壳", () => {
    const okModel = modelOf({
      toolName: "ReadMcpResource",
      status: "success",
      inputText: '{"server":"docs","uri":"file:///README.md"}',
      output: {
        text: "",
        display: {
          kind: "read",
          path: "file:///README.md",
          snippet: "# 标题\n正文",
        },
      },
    });
    const failedModel = modelOf({
      toolName: "ReadMcpResource",
      status: "success",
      inputText: '{"server":"docs","uri":"file:///README.md"}',
      output: {
        text: "",
        display: {
          kind: "read",
          path: "file:///README.md",
          notice:
            "Resource read Error. Server does not provide the resources capability",
        },
      },
    });
    setToolCardOpen(okModel.rowId, true);
    setToolCardOpen(failedModel.rowId, true);
    const ok = renderToStaticMarkup(
      expandedViewOf(okModel)
    );
    const failed = renderToStaticMarkup(
      expandedViewOf(failedModel)
    );
    expect(ok).toContain("读取资源");
    expect(ok).toContain("docs · file:///README.md");
    expect(ok).toContain("正文");
    expect(ok).not.toContain('"server"');
    expect(failed).toContain("does not provide the resources capability");
    expect(failed).not.toContain('"content"');
  });
});

describe("write 工具也有可点 chip（回归）", () => {
  it("workspace_write 渲染文件名 chip 且带 +N −0", () => {
    const onOpenToolDiff = vi.fn();
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "workspace_write",
          status: "success",
          inputText: JSON.stringify({
            path: "src/app/new.ts",
            content: "one\ntwo",
          }),
          output: {
            text: "",
            display: { kind: "file_diff", path: "src/app/new.ts" },
          },
        }),
        onOpenToolDiff,
      })
    );

    // 文件名 chip 必须是 button（可点开右侧）
    expect(html).toContain("new.ts");
    expect(html).toContain("<button");
    // 摘要行 chip 走翻页节点
    expect(html).toContain("kimi-tool-diff");
  });

  it("没有 onOpenToolDiff 时退化为不可点的 span（不报错）", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "workspace_write",
          status: "success",
          inputText: JSON.stringify({
            path: "src/app/new.ts",
            content: "x",
          }),
          output: {
            text: "",
            display: { kind: "file_diff", path: "src/app/new.ts" },
          },
        }),
      })
    );
    expect(html).toContain("new.ts");
    expect(html).not.toContain('<button type="button" title="src/app/new.ts"');
  });
});

describe("Edit 卡内联 diff（对齐 ZCode EditInlineDiffContent）", () => {
  it("单文件 edit 展开体只渲染 diff，不再摊 Parameters", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "Edit",
          status: "success",
          inputText: JSON.stringify({
            path: "a.ts",
            old_string: "const a = 1",
            new_string: "const a = 2",
          }),
          output: {
            text: "updated a.ts",
            display: { kind: "file_diff", path: "a.ts" },
          },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("kimi-inline-diff");
    expect(html).toContain('data-testid="inline-diff-preview"');
    expect(html).toContain("const a = 2");
    // ZCode 在有内联 diff 的分支会把通用 Parameters 关掉：变更内容已由 diff 表达
    expect(html).not.toContain("参数");
    // diffToolStrategy 是 `showOutput: Boolean(errorText)` —— 成功态**不渲染 Result**。
    // 现在 toolResult 里还带着整份 patch，渲染出来就是一坨 JSON。
    expect(html).not.toContain("kimi-tool-section-title");
    expect(html).not.toContain("updated a.ts");
  });

  it("后端 diff 进展开体：hunk 头与上下文行都保留", () => {
    const backendPatch = [
      "--- a/a.ts",
      "+++ b/a.ts",
      "@@ -44,7 +44,7 @@",
      " 第44行",
      "-第47行",
      "+第47行-新",
      " 第50行",
      "",
    ].join("\n");
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "workspace_edit",
          status: "success",
          inputText: JSON.stringify({
            path: "a.ts",
            old_string: "第47行",
            new_string: "第47行-新",
          }),
          output: {
            text: "",
            display: {
              kind: "file_diff",
              path: "a.ts",
              additions: 1,
              deletions: 1,
              patch: backendPatch,
            },
          },
        }),
        defaultExpanded: true,
      })
    );

    // getPlainTextPatchPreviewLines 剥掉 ---/+++/@@ 协议头，但保留上下文行
    expect(html).toContain("第44行");
    expect(html).toContain("第50行");
    expect(html).toContain("第47行-新");
    expect(html).not.toContain("@@ -44");
  });

  it("成功态不渲染 Result，但失败态渲染 Error", () => {
    const failed = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf(
          {
            toolName: "workspace_edit",
            status: "error",
            inputText: JSON.stringify({
              path: "a.ts",
              old_string: "x",
              new_string: "y",
            }),
            output: { text: "old_string not found" },
            error: { message: "old_string not found" },
          },
          { status: "FAILED" }
        ),
        defaultExpanded: true,
      })
    );
    expect(failed).toContain("错误");
    expect(failed).toContain("old_string not found");
    expect(failed).not.toContain("结果");
  });

  it("多文件 edit 走 border-l 导轨 + 逐文件可展开子卡", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "MultiEdit",
          status: "success",
          inputText: JSON.stringify({
            files: [
              { path: "a.ts", old_string: "x", new_string: "y" },
              { path: "b/c.ts", old_string: "p\nq", new_string: "p" },
            ],
          }),
          output: { text: "done" },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("kimi-tool-multi-edit-list");
    expect(html).toContain("2 个文件");
    // 主行 + 每个文件一张子卡。子卡沿用 ZCode `EDIT_CHILD_LAYOUT`（canToggle=true /
    // forceOpen=false）：默认收起、展开后才渲染自己的 diff —— 所以这里断言的是
    // 「子卡结构」，不再断言收起态下 DOM 里就有 diff 预览。
    expect(html.match(/class="kimi-tool-row(?![-\w])/g)).toHaveLength(3);
    expect(html).toContain("a.ts");
    expect(html).toContain("c.ts");
  });

  it("write 走合成 patch：展开后是整文件新增的 diff", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "Write",
          status: "success",
          inputText: JSON.stringify({
            path: "new.ts",
            content: "alpha\nbeta",
          }),
          output: { text: "written" },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("kimi-inline-diff");
    expect(html).toContain("alpha");
    expect(html).toContain("beta");
  });

  it("默认折叠：write 卡不展开时 diff 不渲染", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "Write",
          status: "success",
          inputText: JSON.stringify({
            path: "new.ts",
            content: "alpha\nbeta",
          }),
          output: { text: "written" },
        }),
      })
    );

    expect(html).toContain('aria-expanded="false"');
    expect(html).not.toContain("kimi-inline-diff");
  });

  it("失败态只渲染错误文本，不渲染 diff 也不渲染 Parameters", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf(
          {
            toolName: "Edit",
            status: "error",
            inputText: JSON.stringify({
              path: "a.ts",
              old_string: "x",
              new_string: "y",
            }),
            output: { text: "old_string not found" },
            error: { message: "old_string not found" },
          },
          { status: "FAILED" }
        ),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("错误");
    expect(html).toContain("old_string not found");
    expect(html).not.toContain("kimi-inline-diff");
    expect(html).not.toContain("参数");
  });
});

describe("agent 行", () => {
  it("subagent 行生成可下钻的 Agent 卡", () => {
    const model = toAgentToolCardModel(
      toToolCardModel({
        protocolVersion: "3.0",
        rowId: "row-agent",
        entityId: "row-agent",
        sessionId: "session-1",
        runId: "req-1",
        turnId: "req-1",
        kind: "subagent",
        status: "COMPLETED",
        orderKey: 2,
        createdAt: "2026-12-17T09:00:00Z",
        updatedAt: "2026-12-17T09:05:00Z",
        payload: {
          toolCallId: "call-1",
          childSessionId: "sub_1",
          agentName: "Explore",
          description: "扫描项目",
          subAgentPhase: "completed",
        },
      })
    );
    if (!model) {
      throw new Error("expected agent card model");
    }
    expect(model.presentation.view.childSessionId).toBe("sub_1");
    expect(model.presentation.view.status).toBe("completed");
  });
});

describe("调用详情参数渲染", () => {
  it("对象参数按字段展示，不再铺原始 JSON", () => {
    const html = renderToStaticMarkup(
      createElement(ToolParametersView, {
        value: { server: "mcp", limit: 10, nested: { a: 1 } },
      })
    );
    expect(html).toContain("server");
    expect(html).toContain("mcp");
    expect(html).toContain("limit");
    expect(html).toContain("10");
    expect(html).toContain("nested");
    expect(html).not.toContain("&quot;server&quot;");
  });
});
