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
import { resetToolCardOpenState } from "./toolCardOpenState";
import { GenericToolCall } from "./GenericToolCall";
import { EditToolCall } from "./EditToolCall";
import { ReadToolCall } from "./ReadToolCall";
import { McpToolCall } from "./McpToolCall";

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
          output: { text: "ok", display: { kind: "mcp", summary: "ok" } },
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
    expect(html).toContain("参数");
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
      createElement(GenericToolCall, {
        model: modelOf({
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
        }),
        onOpenWorkspace: () => undefined,
      })
    );

    expect(html).toContain("发布画布");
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

    expect(html.match(/data-testid="tool-json-block"/g)).toHaveLength(2);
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
  it("execute 卡渲染 `$ 命令` 与吸底输出容器", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf({
          toolName: "Bash",
          status: "success",
          inputText: '{"command":"npm run build"}',
          output: {
            text: "build ok",
            display: { kind: "command", command: "npm run build", exitCode: 0 },
          },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("kimi-tool-execute");
    expect(html).toContain("kimi-tool-detail");
    expect(html).toContain("kimi-tool-execute-prompt");
    expect(html).toContain("npm run build");
    // 吸底容器与 following 标记由 ExecuteOutput 提供
    expect(html).toContain('data-testid="bash-output-scroll"');
    expect(html).toContain('data-following="true"');
  });

  it("mcp 卡以「结果」为一级内容，参数收进「调用详情」二级折叠", () => {
    const html = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf({
          toolName: "mcp__filesystem__read_file",
          status: "success",
          inputText: '{"path":"src/a.ts"}',
          // 多行结果走完整代码块分支（单行短结果会走 compact 分支，见下一个用例）
          output: {
            text: "line one\nline two\nline three",
            display: { kind: "mcp", serverName: "filesystem" },
          },
        }),
        defaultExpanded: true,
      })
    );

    // 一级：结果 + 头部动作
    expect(html).toContain("结果");
    expect(html).toContain("kimi-tool-detail");
    expect(html).toContain("自动换行");
    expect(html).toContain("复制结果");
    expect(html).toContain('data-testid="mcp-result-surface"');
    // 二级：调用详情折叠（默认收起，参数不在一级平铺）
    expect(html).toContain("调用详情");
    expect(html).toContain('data-testid="mcp-call-details-trigger"');
    expect(html).toContain('aria-expanded="false"');
    // 摘要行展示 server 段，工具段作主标题
    expect(html).toContain("read_file");
    expect(html).toContain("filesystem");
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
            display: { kind: "mcp", serverName: "filesystem" },
          },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("kimi-tool-mcp-compact");
    expect(html).toContain("kimi-tool-detail");
    expect(html).toContain("file contents");
    expect(html).not.toContain("kimi-tool-mcp-head");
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

  it("mcp 运行中复用统一的入参流卡", () => {
    const html = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf(
          {
            toolName: "mcp__filesystem__read_file",
            status: "inputStreaming",
            inputText: '{"path":"src/a.ts"}',
            output: { display: { kind: "mcp", serverName: "filesystem" } },
          },
          { status: "RUNNING" }
        ),
      })
    );

    expect(html).toContain('data-testid="mcp-tool-arg-stream"');
    expect(html).toContain("MCP");
    expect(html).toContain("filesystem · read_file");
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
            output: { display: { kind: "mcp", serverName: "filesystem" } },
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

  it("code_execution 归一为 bash，走 execute 卡", () => {
    expect(normalizeToolName("code_execution")).toBe("bash");
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf({
          toolName: "code_execution",
          status: "success",
          inputText: '{"source":"print(1)"}',
          output: {
            text: "1",
            display: { kind: "command", stdoutTail: "1" },
          },
        }),
        defaultExpanded: true,
      })
    );
    expect(html).toContain("kimi-tool-execute");
    expect(html).toContain("print(1)");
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
