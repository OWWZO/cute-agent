import { memo } from "react";
import { SquareTerminalIcon } from "lucide-react";
import type { ToolCardModel } from "@/conversation/render/toolCardModel";
import type { ToolDisplay } from "@/conversation/protocol/rows";
import { cn } from "@/lib/utils";
import { ExecuteOutput } from "./ExecuteOutput";
import { formatToolDuration, toolCallIntent } from "./toolMeta";
import { ToolRow, type ToolRowStackPosition } from "./ToolRow";
import { useToolCardOpen } from "./useToolCardOpen";

type TerminalDisplay = Extract<
  ToolDisplay,
  {
    kind:
      | "exec_command"
      | "write_stdin"
      | "code_execution"
      | "code_mode"
      | "host_cli";
  }
>;

type TerminalMeta = {
  label: string;
  summary: string;
  detail?: string;
  prefix: string;
  code?: string;
  output: string;
  multiline: boolean;
  outcomeUnknown: boolean;
  outputIncomplete: boolean;
  exitCode?: number | null;
};

function isTerminalDisplay(display: ToolDisplay): display is TerminalDisplay {
  return (
    display.kind === "exec_command" ||
    display.kind === "write_stdin" ||
    display.kind === "code_execution" ||
    display.kind === "code_mode" ||
    display.kind === "host_cli"
  );
}

function firstNonEmptyLine(value?: string): string {
  if (!value) {
    return "";
  }
  const line = value
    .split("\n")
    .map((item) => item.trim())
    .find((item) => item.length > 0);
  return line ?? "";
}

function shortSession(sessionId?: string): string {
  if (!sessionId) {
    return "";
  }
  const trimmed = sessionId.trim();
  return trimmed.length > 8 ? trimmed.slice(0, 8) : trimmed;
}

function joinOutput(...parts: Array<string | undefined>): string {
  return parts
    .map((part) => part?.trim() ?? "")
    .filter((part) => part.length > 0)
    .join("\n");
}

function terminalMeta(
  display: TerminalDisplay,
  inputText: string
): TerminalMeta {
  const meta = baseTerminalMeta(display);
  const intent = toolCallIntent(display.kind, inputText);
  return intent ? { ...meta, summary: intent } : meta;
}

function baseTerminalMeta(display: TerminalDisplay): TerminalMeta {
  switch (display.kind) {
    case "exec_command": {
      const command = display.command?.trim() ?? "";
      const detail = [
        display.tty ? "TTY" : "",
        display.sessionId ? `会话 ${shortSession(display.sessionId)}` : "",
      ]
        .filter(Boolean)
        .join(" · ");
      return {
        label: "执行命令",
        summary: command || "执行命令",
        detail: detail || undefined,
        prefix: "$",
        code: command || undefined,
        output: display.output ?? "",
        multiline: false,
        outcomeUnknown:
          display.status === "exited" && display.exitCode == null,
        outputIncomplete: display.bufferTruncated === true,
        exitCode: display.exitCode,
      };
    }
    case "write_stdin": {
      const chars = display.chars ?? "";
      const detail = display.sessionId
        ? `会话 ${shortSession(display.sessionId)}`
        : undefined;
      return {
        label: "终端写入",
        summary: chars ? `→ ${chars}` : "轮询输出",
        detail,
        prefix: "→",
        code: chars || "轮询输出",
        output: display.output ?? "",
        multiline: false,
        outcomeUnknown: false,
        outputIncomplete: display.bufferTruncated === true,
        exitCode: display.exitCode,
      };
    }
    case "code_execution": {
      const summary =
        display.workspaceFile ||
        firstNonEmptyLine(display.source) ||
        "Python 代码";
      return {
        label: "运行 Python",
        summary,
        prefix: "Python",
        code: display.workspaceFile
          ? `# ${display.workspaceFile}`
          : display.source,
        output:
          joinOutput(display.stdout, display.stderr) ||
          joinOutput(display.result),
        multiline: true,
        outcomeUnknown: false,
        outputIncomplete: false,
        // 非零退出码是业务结果（断言失败等），中性展示「退出码 N」，不爆红。
        exitCode: display.exitCode,
      };
    }
    case "code_mode": {
      const summary =
        display.workspaceFile ||
        firstNonEmptyLine(display.source) ||
        "JavaScript 编排";
      const detail = [
        display.toolCalls !== undefined
          ? `${display.toolCalls} 次工具调用`
          : "",
        display.failedCalls
          ? `${display.failedCalls} 次内部失败`
          : "",
      ]
        .filter(Boolean)
        .join(" · ");
      return {
        label: "运行 JS",
        summary,
        detail: detail || undefined,
        prefix: "JS",
        code: display.workspaceFile
          ? `// ${display.workspaceFile}`
          : display.source,
        output: joinOutput(display.logs, display.result),
        multiline: true,
        outcomeUnknown: false,
        outputIncomplete: false,
      };
    }
    case "host_cli": {
      const command = [display.tool, ...(display.args ?? [])]
        .filter(Boolean)
        .join(" ");
      return {
        label: "主机 CLI",
        summary: command || "主机 CLI",
        prefix: "$",
        code: command || undefined,
        output: joinOutput(display.stdout, display.stderr),
        multiline: false,
        outcomeUnknown: display.exitCode == null && display.status !== "running",
        outputIncomplete: false,
        exitCode: display.exitCode,
      };
    }
  }
}

type TerminalToolCallProps = {
  model: ToolCardModel;
  stackPosition?: ToolRowStackPosition;
  defaultExpanded?: boolean;
};

export const TerminalToolCall = memo(function TerminalToolCall({
  model,
  stackPosition = "single",
  defaultExpanded,
}: TerminalToolCallProps) {
  const display = isTerminalDisplay(model.display) ? model.display : null;
  const meta = display ? terminalMeta(display, model.inputText) : null;
  const isRunning = model.status === "running";
  const isError = model.status === "error";
  const outcomeUnknown = meta?.outcomeUnknown === true;
  const rowStatus = outcomeUnknown ? "unknown" : model.status;
  const outputText = meta?.output ?? "";
  const failureText =
    model.errorMessage || outputText || model.outputText || "";
  const expandable = Boolean(
    meta && (meta.code || outputText || isRunning || meta.detail)
  );
  const [open, setOpen] = useToolCardOpen(
    model.rowId,
    Boolean(defaultExpanded && expandable)
  );

  if (!display || !meta) {
    return null;
  }

  return (
    <ToolRow
      status={rowStatus}
      icon={<SquareTerminalIcon className="size-4 shrink-0" />}
      name={meta.label}
      kindDetail={meta.detail}
      arg={meta.summary}
      trailing={formatToolDuration(model.durationMs, true) || undefined}
      animateSummary={isRunning}
      statusTitle={
        isError
          ? failureText
          : outcomeUnknown
            ? "进程被外部终止或句柄异常，未拿到退出码。"
            : undefined
      }
      open={open}
      expandable={expandable}
      stacked={stackPosition !== "single"}
      stackPosition={stackPosition}
      onToggle={() => {
        if (expandable) setOpen((value) => !value);
      }}
    >
      <div className="mb-2 space-y-3 cute-tool-detail px-3 py-3">
        {meta.exitCode != null ? (
          <p className="font-sans text-ui-caption text-foreground-subtle">
            退出码 {meta.exitCode}
          </p>
        ) : null}
        {meta.outputIncomplete ? (
          <p className="font-sans text-ui-caption text-foreground-subtle">
            输出不完整：只保留了开头和结尾，中间内容已截断。
          </p>
        ) : null}
        {meta.code ? (
          <div className="flex items-start gap-2 font-sans text-ui-caption text-foreground">
            <span className="shrink-0 text-foreground-subtle">
              {meta.prefix}
            </span>
            <pre
              className={cn(
                "block min-w-0 flex-1 overflow-auto whitespace-pre-wrap break-words font-mono text-ui-sm leading-5",
                meta.multiline ? "max-h-[10lh]" : "max-h-[3.75rem]"
              )}
            >
              {meta.code}
              {isRunning && !outputText ? (
                <span className="cute-terminal-cursor" aria-hidden />
              ) : null}
            </pre>
          </div>
        ) : null}
        {outputText ? (
          <ExecuteOutput
            text={outputText}
            running={isRunning}
            error={isError}
          />
        ) : !isRunning ? (
          <p className="font-mono text-ui-caption text-foreground-subtle">
            没有输出。
          </p>
        ) : null}
      </div>
    </ToolRow>
  );
});
