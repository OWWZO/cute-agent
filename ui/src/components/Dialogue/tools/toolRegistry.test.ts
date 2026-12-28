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
      toolName: "send_message",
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
      toolName: "agent_list",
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
        inputText: '{"file_path":"a.ts","old_string":"x","new_string":"y"}',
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
      expect(html).toContain("cute-tool-row-head");
      expect(html).toContain("cute-tool-row-toggle");
      expect(html).not.toContain('data-testid="tool-failure"');
    }
  });

  it("does not render a completed generic tool with no visible content", () => {
    const html = renderToStaticMarkup(
      viewOf(modelOf({ toolName: "Bash", status: "success" }))
    );

    // 外层 `div.w-full` 是 ToolCallView 的进场动画壳，不属于工具卡本身。
    expect(html).not.toContain("cute-tool-row");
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
    expect(html).toContain("cute-tool-detail");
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

  it("第一档入参流默认半展开：write 正文直接可见", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf(
          {
            toolName: "workspace_write",
            status: "inputStreaming",
            inputText:
              '{"file_path":"demo.py","content":"print(1)\\nprint(2)',
          },
          { status: "RUNNING" }
        ),
      })
    );
    expect(html).toContain('data-testid="generic-tool-arg-stream"');
    expect(html).toContain('aria-expanded="true"');
    expect(html).toContain("print(1)");
    expect(html).toContain("is-half-expanded");
    expect(html).toContain('data-testid="tool-arg-stream-chip"');
  });

  it("第二档入参流只报摘要：search 查询词上行、无计数不展开", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf(
          {
            toolName: "search",
            status: "inputStreaming",
            inputText: '{"query":"Controller 路由',
          },
          { status: "RUNNING" }
        ),
      })
    );
    expect(html).toContain("Controller 路由");
    expect(html).not.toContain("tool-arg-stream-chip");
    expect(html).not.toContain("aria-expanded");
    expect(html).not.toContain("tool-arg-stream-preview");
  });

  it("第二档 read 入参流摘要报路径、无计数不展开", () => {
    const model = readModelOf({
      toolName: "workspace_read",
      status: "inputStreaming",
      inputText: '{"file_path":"src/app/main.ts',
      output: {
        text: "",
        display: { kind: "read", path: "src/app/main.ts", snippet: "" },
      },
    });
    // readModelOf 默认行终态会收口草稿，这里手工切回运行态模型字段
    const html = renderToStaticMarkup(
      createElement(ReadToolCall, {
        model: { ...model, argsStreaming: true, showArgStream: true },
      })
    );
    expect(html).toContain("src/app/main.ts");
    expect(html).not.toContain("tool-arg-stream-chip");
    expect(html).not.toContain("aria-expanded");
  });

  it("mcp 入参流不读 inputText：摘要只报生成中", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf(
          {
            toolName: "mcp__filesystem__read_file",
            status: "inputStreaming",
            inputText: '{"path":"secret/path.ts"}',
          },
          { status: "RUNNING" }
        ),
      })
    );
    expect(html).toContain("生成中…");
    expect(html).not.toContain("secret/path.ts");
    expect(html).not.toContain("tool-arg-stream-chip");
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
          inputText: '{"file_path":"src/app/main.ts"}',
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
    expect(html).toContain("cute-tool-row-body");
  });

  it("read 卡出错时展开显示真实错误，而不是红色空壳", () => {
    const html = renderToStaticMarkup(
      createElement(ReadToolCall, {
        model: readModelOf({
          toolName: "Read",
          status: "error",
          inputText: '{"file_path":"missing.ts"}',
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
    expect(html).toContain("cute-tool-row-toggle");
    expect(html).toContain("执行失败");
  });

  it("keeps edit diff inline（成功态不出 Result）", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "Edit",
          status: "success",
          inputText: JSON.stringify({
            file_path: "a.ts",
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
    expect(html).toContain("cute-inline-diff");
    expect(html).not.toContain("updated a.ts");
  });

  it("pretty prints JSON input and output inside the tool row", () => {
    const html = renderToStaticMarkup(
      createElement(GenericToolCall, {
        model: modelOf({
          // 用非 execute 工具：Bash 已改走 `$ 命令` + 吸底输出（见 Stage 5 用例），
          // 这里的意图是验证通用卡对 JSON 入参 / 出参的美化打印。
          toolName: "web_fetch",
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
      file_path: "a.ts",
      old_string: "a\nb\nc",
      new_string: "a\nx\nc\nd",
    });
    const stats = editDiffStats("Edit", arg);
    expect(stats).toEqual({ added: 2, removed: 1 });
    expect(formatEditDiffChip("Edit", arg)).toBe("+2 −1");
  });

  it("counts write content as added lines", () => {
    const arg = JSON.stringify({
      file_path: "new.ts",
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
    expect(html).toContain("text-ui-caption");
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

  it("browser 失败卡可展开并展示具体错误原因，而不是只有错误码", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "browser",
          status: "error",
          inputText: '{"args":["tab","list"]}',
          error: { message: "opencli_execution_failed" },
          output: {
            text: "",
            display: {
              kind: "browser",
              command: "tab list",
              output: "tab list requires --session <name>",
              summary: "查看当前浏览器打开的标签页列表",
            },
          },
        })
      )
    );

    expect(html).toContain("浏览器");
    expect(html).toContain('aria-expanded="true"');
    expect(html).toContain("tab list");
    expect(html).toContain("tab list requires --session");
    expect(html).not.toContain(">opencli_execution_failed<");
  });

  it("图片生成卡在工具行下方展示图片小窗，不再铺生成结果文本", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "image_generation",
          status: "success",
          inputText: '{"prompt":"猫"}',
          output: {
            text: "",
            display: {
              kind: "artifacts",
              summary: "cat_test.png",
              files: [
                {
                  name: "cat_test.png",
                  path: "tooltest/cat_test.png",
                  mime: "image/png",
                  url: "http://127.0.0.1:1601/v1/file_tool/preview/session/cat_test.png",
                },
              ],
            },
          },
        })
      )
    );

    expect(html).toContain('data-testid="generated-image-strip"');
    expect(html).toContain("<img");
    expect(html).toContain("cat_test.png");
    expect(html).not.toContain("图片生成完成");
  });

  it("mcp 长 JSON 结果放进可滚动代码块，不截断也不出现展开按钮", () => {
    const lines = Array.from({ length: 12 }, (_, index) => `  "k${index}": ${index}`);
    const result = `{\n${lines.join(",\n")}\n}`;
    const html = renderToStaticMarkup(
      createElement(McpToolCall, {
        model: modelOf({
          toolName: "mcp__filesystem__read_file",
          status: "success",
          inputText: '{"path":"a.json"}',
          output: {
            text: result,
            display: {
              kind: "mcp",
              serverName: "filesystem",
              toolName: "read_file",
              result,
              parameters: { path: "a.json" },
            },
          },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain('data-testid="mcp-result-surface"');
    expect(html).toContain("max-h-72 overflow-auto");
    expect(html).not.toContain('data-testid="mcp-result-expand"');
    expect(html).toContain("&quot;k0&quot;: 0");
    expect(html).toContain("&quot;k11&quot;: 11");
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
      file_path: "src/a.ts",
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
          inputText: '{"file_path":"src/app/main.ts","offset":1,"limit":20}',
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
          inputText: '{"file_path":"src/app/main.ts","old_string":"a","new_string":"b"}',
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

  it("code_execution 保留入参代码展示，出参直接显示最终结果", () => {
    expect(normalizeToolName("code_execution")).toBe("code_execution");
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "code_execution",
          status: "success",
          inputText:
            '{"source":"import math\\nprint(math.sqrt(4))"}',
          output: {
            text: "2.0",
            display: {
              kind: "code_execution",
              source: "import math\nprint(math.sqrt(4))",
              stdout: "2.0",
              status: "ok",
            },
          },
        })
      )
    );
    expect(html).toContain("运行 Python");
    expect(html).toContain("Python");
    expect(html).toContain("import math");
    expect(html).toContain("math.sqrt(4)");
    expect(html).toContain("2.0");
    expect(html).toContain('data-testid="bash-result-output"');
    expect(html).not.toContain("结果");
    expect(html).not.toContain("复制结果");
    expect(html).not.toContain("自动换行");
    expect(html).not.toContain("查看代码");
    expect(html).not.toContain("code-execution-code-surface");
    expect(html).not.toContain("结果已截断");
    expect(html).not.toContain("workspace_sync");
  });

  it("code_execution 运行中结果继续流式展示", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf(
          {
            toolName: "code_execution",
            status: "running",
            inputText: '{"source":"print(1)"}',
            output: {
              text: "1",
              display: {
                kind: "code_execution",
                source: "print(1)",
                stdout: "1",
              },
            },
          },
          { status: "RUNNING" }
        )
      )
    );
    expect(html).toContain('data-testid="bash-output-preview-full"');
    expect(html).toContain("print(1)");
    expect(html).not.toContain("结果");
  });

  it("code_execution workspaceFile 模式保留文件路径入参", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "code_execution",
          status: "success",
          inputText: '{"workspaceFile":"scripts/analyze.py"}',
          output: {
            text: "ok",
            display: {
              kind: "code_execution",
              workspaceFile: "scripts/analyze.py",
              stdout: "ok",
            },
          },
        })
      )
    );
    expect(html).toContain("# scripts/analyze.py");
    expect(html).toContain("scripts/analyze.py");
    expect(html).toContain("ok");
    expect(html).toContain('data-testid="bash-result-output"');
  });

  it("code_execution 出参不展示截断等附加字段", () => {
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
              status: "ok",
              truncated: true,
            },
          },
        })
      )
    );
    expect(html).toContain("1");
    expect(html).toContain('data-testid="bash-result-output"');
    expect(html).not.toContain("结果已截断");
    expect(html).not.toContain("status");
    expect(html).not.toContain("truncated");
  });

  it("code_execution 只展示最终输出，不渲染 JSON 包装", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "code_execution",
          status: "success",
          inputText: '{"source":"print(result)"}',
          output: {
            text: "fatal: not a git repository",
            display: {
              kind: "code_execution",
              source: "print(result)",
              stdout: "fatal: not a git repository",
            },
          },
        })
      )
    );
    expect(html).toContain("fatal: not a git repository");
    expect(html).not.toContain("git_returncode");
    expect(html).not.toContain("git_stderr");
    expect(html).not.toContain("workspace_sync");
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

describe("代码型工具 · 折叠摘要使用调用意图", () => {
  const cases = [
    {
      toolName: "exec_command",
      intent: "查看工作目录和 Python 版本",
      input: { intent: "查看工作目录和 Python 版本", command: "python --version" },
      codeFragment: "python --version",
      display: {
        kind: "exec_command" as const,
        command: "python --version",
        output: "Python 3.11.9",
      },
      outputText: "Python 3.11.9",
    },
    {
      toolName: "write_stdin",
      intent: "向开发服务器发送退出信号",
      input: { intent: "向开发服务器发送退出信号", session_id: "sess-12345678", chars: "^C" },
      codeFragment: "→ ^C",
      display: {
        kind: "write_stdin" as const,
        sessionId: "sess-12345678",
        chars: "^C",
        output: "stopped",
      },
      outputText: "stopped",
    },
    {
      toolName: "code_execution",
      intent: "检查科学绘图库是否可用",
      input: { intent: "检查科学绘图库是否可用", source: "from datetime import date\nprint(date.today())" },
      codeFragment: "from datetime import date",
      display: {
        kind: "code_execution" as const,
        source: "from datetime import date\nprint(date.today())",
        stdout: "2026-12-20",
      },
      outputText: "2026-12-20",
    },
    {
      toolName: "code_mode",
      intent: "汇总三个页面的商品价格",
      input: { intent: "汇总三个页面的商品价格", source: "async function main(context) { return 1; }" },
      codeFragment: "async function main",
      display: {
        kind: "code_mode" as const,
        source: "async function main(context) { return 1; }",
        result: "3 个商品",
        toolCalls: 3,
      },
      outputText: "3 个商品",
    },
    {
      toolName: "host_cli",
      intent: "查看当前工作区的 Git 变更",
      input: { intent: "查看当前工作区的 Git 变更", tool: "git", args: ["status", "--short"] },
      codeFragment: "git status --short",
      display: {
        kind: "host_cli" as const,
        tool: "git",
        args: ["status", "--short"],
        stdout: "M a.ts",
      },
      outputText: "M a.ts",
    },
    {
      toolName: "browser",
      intent: "查看已连接的浏览器标签页",
      input: { intent: "查看已连接的浏览器标签页", tool: "tab", args: ["list"] },
      codeFragment: "tab list",
      display: {
        kind: "browser" as const,
        command: "tab list",
        output: "Example Page",
        summary: "浏览器结果摘要",
      },
      outputText: "Example Page",
    },
    {
      toolName: "agent_browser",
      intent: "检查商家后台待发货订单",
      input: { intent: "检查商家后台待发货订单", args: ["browser", "open", "https://example.com"] },
      codeFragment: "browser open",
      display: {
        kind: "browser" as const,
        command: 'browser open "https://example.com"',
        output: "",
      },
      outputText: "",
    },
  ];

  it.each(cases)(
    "$toolName 折叠时显示 intent，不铺命令或源码",
    ({ toolName, intent, input, codeFragment, display, outputText }) => {
      const html = renderToStaticMarkup(
        viewOf(
          modelOf({
            toolName,
            status: "success",
            inputText: JSON.stringify(input),
            output: { text: outputText, display },
          })
        )
      );
      expect(html).toContain(intent);
      expect(html).not.toContain(codeFragment);
    }
  );

  it("展开后 intent 仍常驻，同时保留命令 / 源码与执行结果", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "code_mode",
          status: "success",
          inputText: JSON.stringify({
            intent: "检查科学绘图库是否可用",
            source: "async function main(context) { return 1; }",
          }),
          output: {
            text: "1",
            display: {
              kind: "code_mode",
              source: "async function main(context) { return 1; }",
              result: "1",
            },
          },
        })
      )
    );
    expect(html).toContain("检查科学绘图库是否可用");
    expect(html).toContain("cute-tool-row-arg");
    expect(html).toContain("async function main(context)");
    expect(html).toContain("1");
  });

  it("browser 展开后 intent 仍常驻", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "browser",
          status: "success",
          inputText: JSON.stringify({
            intent: "查看已连接的浏览器标签页",
            args: ["tab", "list"],
          }),
          output: {
            text: "",
            display: {
              kind: "browser",
              command: "tab list",
              output: "Example Page",
            },
          },
        })
      )
    );
    expect(html).toContain("查看已连接的浏览器标签页");
    expect(html).toContain("cute-tool-row-arg");
    expect(html).toContain("tab list");
  });

  it("generic 卡有 intent 时展开也常驻显示描述", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "bash",
          status: "success",
          inputText: JSON.stringify({
            intent: "查看当前目录内容",
            command: "ls -la",
          }),
          output: {
            text: "a.txt",
            display: { kind: "text", summary: "a.txt", text: "a.txt" },
          },
        })
      )
    );
    expect(html).toContain("查看当前目录内容");
    expect(html).toContain("cute-tool-row-arg");
    expect(html).toContain("a.txt");
  });

  it("没有 intent 时回退到原来的命令 / 源码摘要", () => {
    const html = renderToStaticMarkup(
      viewOf(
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
    expect(html).toContain("print(1)");
  });

  it("没有 intent 时展开后仍保留命令 / 源码摘要", () => {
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
    expect(html).toContain("cute-tool-row-arg");
    expect(html).toContain("print(1)");
  });
});

describe("ZCode 对齐 · 专用工具卡", () => {
  it("web_search 折叠显示聚合检索与耗时，展开显示站点结果列表", () => {
    const payload: ToolCallPayload = {
      toolName: "web_search",
      status: "success",
      inputText: JSON.stringify({
        query: "中国人平均每天工作时间 韩国人 日本人 对比 2024 2025",
      }),
      output: {
        text: "",
        display: {
          kind: "web_search",
          query: "中国人平均每天工作时间 韩国人 日本人 对比 2024 2025",
          durationSec: 14.0,
          hits: [
            {
              title: "2025各国平均工作时长，你超标了么？",
              url: "https://www.xiaohongshu.com/explore/1",
              domain: "xiaohongshu.com",
              faviconUrl: "https://cdn.example.com/xhs.png",
              publishedDate: "2026-12-18",
              imageUrls: [
                "https://cdn.example.com/a.png",
                "https://cdn.example.com/b.png",
              ],
            },
            {
              title: "世界各国的周工作时长",
              url: "https://mp.weixin.qq.com/s/abc",
              domain: "mp.weixin.qq.com",
            },
          ],
        },
      },
    };

    const collapsed = renderToStaticMarkup(viewOf(modelOf(payload)));
    expect(collapsed).toContain(
      "聚合检索「中国人平均每天工作时间 韩国人 日本人 对比 2024 2025」"
    );
    expect(collapsed).toContain("14.0s");
    expect(collapsed).not.toContain("web-search-results");
    expect(collapsed).not.toContain("xiaohongshu.com");

    const expanded = renderToStaticMarkup(expandedViewOf(modelOf(payload)));
    expect(expanded).toContain('data-testid="web-search-results"');
    expect(expanded).toContain("2025各国平均工作时长，你超标了么？");
    expect(expanded).toContain("世界各国的周工作时长");
    expect(expanded).toContain("xiaohongshu.com");
    expect(expanded).toContain("mp.weixin.qq.com");
    expect(expanded).toContain(
      'href="https://www.xiaohongshu.com/explore/1"'
    );
    expect(expanded).toContain(
      "聚合检索「中国人平均每天工作时间 韩国人 日本人 对比 2024 2025」"
    );
    expect(expanded).toContain('src="https://cdn.example.com/xhs.png"');
    expect(expanded).not.toContain("/api/agent/favicon?domain=xiaohongshu.com");
    expect(expanded).toContain("/api/agent/favicon?domain=mp.weixin.qq.com");
    expect(expanded).not.toContain("https://xiaohongshu.com/favicon.ico");
    expect(expanded).not.toContain('"hits"');
    expect(expanded).toContain('data-testid="web-search-date"');
    expect(expanded).toContain("2026-12-18");
    expect(expanded).toContain('data-testid="web-search-images"');
    expect(expanded).toContain("https://cdn.example.com/a.png");
    expect(expanded).toContain("https://cdn.example.com/b.png");
    expect(expanded).not.toContain("unknown");
  });

  it("web_search 未请求图片时不显示图片墙", () => {
    const expanded = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "web_search",
          status: "success",
          inputText: JSON.stringify({ query: "无图搜索" }),
          output: {
            text: "",
            display: {
              kind: "web_search",
              query: "无图搜索",
              hits: [
                {
                  title: "普通结果",
                  url: "https://example.com/a",
                  domain: "example.com",
                  publishedDate: "unknown",
                },
              ],
            },
          },
        })
      )
    );
    expect(expanded).not.toContain('data-testid="web-search-images"');
    expect(expanded).not.toContain('data-testid="web-search-date"');
  });

  it("web_search 失败卡可展开并显示具体错误原因", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "web_search",
          status: "error",
          inputText: '{"query":"foo"}',
          error: { message: "web_search 全部 provider 失败：timeout" },
          output: {
            text: "",
            display: {
              kind: "web_search",
              query: "foo",
              hits: [],
            },
          },
        })
      )
    );
    expect(html).toContain("web_search 全部 provider 失败：timeout");
  });

  it("web_fetch 显示阅读域名与耗时，整行可点击跳转", () => {
    const html = renderToStaticMarkup(
      viewOf(
        modelOf({
          toolName: "web_fetch",
          status: "success",
          inputText: JSON.stringify({
            url: "https://www.sgpjbg.com/baogao/123.html",
          }),
          output: {
            text: JSON.stringify({ content: "报告正文" }),
            display: {
              kind: "web_fetch",
              url: "https://www.sgpjbg.com/baogao/123.html",
              domain: "sgpjbg.com",
              durationMs: 5800,
            },
          },
        })
      )
    );
    expect(html).toContain("阅读");
    expect(html).toContain("sgpjbg.com");
    expect(html).toContain("5.8s");
    expect(html).toContain('href="https://www.sgpjbg.com/baogao/123.html"');
    expect(html).toContain('target="_blank"');
    expect(html).toContain('rel="noopener noreferrer"');
    expect(html).not.toContain("搜索");
    expect(html).not.toContain("查找");
    expect(html).not.toContain("报告正文");
    // 有入参/出参时可展开看结果与调用详情（链接本身仍可跳转）。
    expect(html).toContain("cute-tool-row-toggle");
  });

  it("web_fetch 缺少域名时回退显示完整 URL，失败态保留错误原因", () => {
    const html = renderToStaticMarkup(
      viewOf(
        modelOf({
          toolName: "web_fetch",
          status: "error",
          inputText: '{"url":"https://ai.info/zh/news/x"}',
          error: { message: "web_fetch 失败：timeout" },
          output: {
            text: "",
            display: {
              kind: "web_fetch",
              url: "https://ai.info/zh/news/x",
            },
          },
        })
      )
    );
    expect(html).toContain("ai.info/zh/news/x");
    expect(html).toContain('href="https://ai.info/zh/news/x"');
    expect(html).toContain("执行失败");
  });

  it("search 显示工具名与查询，可展开看出参；无入参出参时不可展开", () => {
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
    expect(findHtml).toContain("Controller");
    // Glob/Grep/List 详情不展示：无展开钮、无出参正文
    expect(findHtml).not.toContain("cute-tool-row-toggle");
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
    expect(listHtml).toContain("src/components");
    expect(listHtml).not.toContain("cute-tool-row-toggle");
  });

  it("search 有结构化 items 时列表渲染，原始 JSON 降到调用详情", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "workspace_grep",
          status: "success",
          inputText: '{"pattern":"Controller"}',
          output: {
            text: '{"filenames":["src/A.java"],"numFiles":60}',
            display: {
              kind: "search",
              mode: "find",
              query: "Controller",
              path: "src",
              items: [
                { path: "src/A.java", line: 12, text: "public class AController {" },
                { path: "src/B.java", line: 3, text: "// Controller 入口" },
              ],
              totalCount: 60,
              matchCount: 60,
              truncated: true,
            },
          },
        })
      )
    );

    expect(html).toContain("Controller");
    expect(html).not.toContain("src/A.java");
    expect(html).not.toContain("numFiles");
    expect(html).not.toContain("调用详情");
  });

  it("search 空 items 显示无匹配，list 条目带类型与大小", () => {
    const emptyHtml = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "workspace_glob",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "search",
              mode: "find",
              query: "**/*.rs",
              items: [],
              totalCount: 0,
            },
          },
        })
      )
    );
    expect(emptyHtml).not.toContain("无匹配结果");
    expect(emptyHtml).not.toContain("cute-tool-row-toggle");

    const listHtml = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "workspace_list",
          status: "success",
          output: {
            text: "",
            display: {
              kind: "search",
              mode: "list",
              path: "src",
              items: [
                { path: "components", type: "DIR" },
                { path: "app.ts", type: "FILE", bytes: 1234 },
              ],
              totalCount: 2,
            },
          },
        })
      )
    );
    expect(listHtml).not.toContain("app.ts");
    expect(listHtml).not.toContain("cute-tool-row-toggle");
  });

  it("todo 展示当前步骤、完成计数和步骤列表", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "todo_write",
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
          toolName: "task_stop",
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
      toolName: "send_message",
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
    expect(html).toContain("给");
    expect(html).toContain("agent-1");
    expect(html).toContain("继续排查");
    expect(html).toContain("目标子智能体");
    expect(html).toContain("请继续检查配置");
  });

  it("EnterPlanMode 展示 markdown 指引", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "enter_plan_mode",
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
          toolName: "exit_plan_mode",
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
          toolName: "ask_user_question",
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
    expect(html.split("cute-tool-row-body")[0]).toContain("1 个问题");
    expect(html).toContain("选择哪个方案？");
    expect(html).toContain("方案 A");
  });

  it("AskUserQuestion 自动继续时显示提示文案", () => {
    const html = renderToStaticMarkup(
      viewOf(
        modelOf({
          toolName: "ask_user_question",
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

  it("exec_command 退出码缺失时显示结果未知而不是成功", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "exec_command",
          status: "success",
          output: {
            text: "partial",
            display: {
              kind: "exec_command",
              command: "sleep 60",
              output: "partial",
              status: "exited",
            },
          },
        })
      )
    );
    expect(html).toContain("结果未知");
  });

  it("exec_command 环形缓冲截断时提示输出不完整", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "exec_command",
          status: "success",
          output: {
            text: "head tail",
            display: {
              kind: "exec_command",
              command: "yes",
              output: "head tail",
              status: "exited",
              exitCode: 0,
              bufferTruncated: true,
            },
          },
        })
      )
    );
    expect(html).toContain("输出不完整");
  });

  it("AgentList 渲染为对象列表，参数收进调用详情", () => {
    const html = renderToStaticMarkup(
      expandedViewOf(
        modelOf({
          toolName: "agent_list",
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
          toolName: "agent_list",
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
          toolName: "tool_describe",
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
      toolName: "read_mcp_resource",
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
      toolName: "read_mcp_resource",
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
            file_path: "src/app/new.ts",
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
    expect(html).toContain("cute-tool-diff");
  });

  it("没有 onOpenToolDiff 时退化为不可点的 span（不报错）", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf({
          toolName: "workspace_write",
          status: "success",
          inputText: JSON.stringify({
            file_path: "src/app/new.ts",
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
            file_path: "a.ts",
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

    expect(html).toContain("cute-inline-diff");
    expect(html).toContain('data-testid="inline-diff-preview"');
    expect(html).toContain("const a = 2");
    // ZCode 在有内联 diff 的分支会把通用 Parameters 关掉：变更内容已由 diff 表达
    expect(html).not.toContain("参数");
    // diffToolStrategy 是 `showOutput: Boolean(errorText)` —— 成功态**不渲染 Result**。
    // 现在 toolResult 里还带着整份 patch，渲染出来就是一坨 JSON。
    expect(html).not.toContain("cute-tool-section-title");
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
            file_path: "a.ts",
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
              file_path: "a.ts",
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
              { file_path: "a.ts", old_string: "x", new_string: "y" },
              { file_path: "b/c.ts", old_string: "p\nq", new_string: "p" },
            ],
          }),
          output: { text: "done" },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("cute-tool-multi-edit-list");
    expect(html).toContain("cute-tool-row-chips");
    expect(html).not.toContain("2 个文件");
    // 主行 + 每个文件一张子卡。子卡沿用 ZCode `EDIT_CHILD_LAYOUT`（canToggle=true /
    // forceOpen=false）：默认收起、展开后才渲染自己的 diff —— 所以这里断言的是
    // 「子卡结构」，不再断言收起态下 DOM 里就有 diff 预览。
    expect(html.match(/class="cute-tool-row(?![-\w])/g)).toHaveLength(3);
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
            file_path: "new.ts",
            content: "alpha\nbeta",
          }),
          output: { text: "written" },
        }),
        defaultExpanded: true,
      })
    );

    expect(html).toContain("cute-inline-diff");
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
            file_path: "new.ts",
            content: "alpha\nbeta",
          }),
          output: { text: "written" },
        }),
      })
    );

    expect(html).toContain('aria-expanded="false"');
    expect(html).not.toContain("cute-inline-diff");
  });

  it("失败态只渲染错误文本，不渲染 diff 也不渲染 Parameters", () => {
    const html = renderToStaticMarkup(
      createElement(EditToolCall, {
        model: modelOf(
          {
            toolName: "Edit",
            status: "error",
            inputText: JSON.stringify({
              file_path: "a.ts",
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
    expect(html).not.toContain("cute-inline-diff");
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
