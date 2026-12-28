import { normalizeToolName } from "./toolMeta";
import {
  fallbackStreamRawPreview,
  pickJsonStringFieldAny,
} from "@/utils/jsonStreamField";

const PATH_KEYS = [
  "path",
  "file_path",
  "filePath",
  "filename",
  "fileName",
  "file_name",
  "targetPath",
  "outputFileName",
  "displayName",
];

const BODY_KEYS_BY_TOOL: Record<string, string[]> = {
  write: ["content", "contents", "text", "body", "code", "html", "markdown"],
  edit: ["new_string", "newString", "replacement", "content", "text"],
  multi_edit: ["new_string", "newString", "replacement", "content", "text"],
  exec_command: ["command", "cmd", "script"],
  write_stdin: ["chars"],
  code_execution: ["source", "workspaceFile", "workspace_file"],
  code_mode: ["source", "workspaceFile", "workspace_file"],
  bash: ["command", "cmd", "script", "code", "source"],
  code_execute: ["code", "script", "command", "source"],
  search: ["query", "q", "pattern", "regex"],
  grep: ["pattern", "query", "regex", "q"],
  web_fetch: ["url", "uri"],
  task: ["prompt", "description", "title", "query"],
  todo: ["description", "title", "prompt"],
  exit_plan_mode: ["plan", "content", "text", "prompt"],
  image_generation: ["prompt", "description", "text"],
  generate_image: ["prompt", "description", "text"],
  web_search: ["query", "q", "pattern"],
  glob: ["pattern", "query", "glob"],
  read: ["file_path", "path"],
};

const DEFAULT_BODY_KEYS = [
  "content",
  "code",
  "text",
  "body",
  "command",
  "new_string",
  "newString",
  "html",
  "markdown",
  "prompt",
  "query",
  "script",
  "source",
];

export type ToolStreamPreviewModel = {
  /** 工具卡标题行短摘要（path / 命令前缀等） */
  header: string;
  /** 展开区主预览正文（content/code 等） */
  body: string;
  /** 是否已从半截 JSON 抽到结构化正文 */
  hasStructuredBody: boolean;
};

/**
 * 参数是否仍在流式生成（逐字光标）。
 * 与执行 status 解耦：优先看 argsStreaming；兼容 status=streaming/preparing。
 */
export function resolveToolStreamPath(arg: string): string {
  return pickJsonStringFieldAny(PATH_KEYS, arg || "");
}

export function resolveToolStreamBody(name: string, arg: string): string {
  const key = normalizeToolName(name);
  const keys = BODY_KEYS_BY_TOOL[key] || DEFAULT_BODY_KEYS;
  return pickJsonStringFieldAny(keys, arg || "");
}

/**
 * 从累计 argumentsText（可未闭合）构建 streaming 预览模型。
 */
export function resolveToolStreamPreview(
  name: string,
  arg: string
): ToolStreamPreviewModel {
  const raw = arg || "";
  const path = resolveToolStreamPath(raw);
  const body = resolveToolStreamBody(name, raw);
  const key = normalizeToolName(name);

  let header = "";
  if (path) {
    header = path;
  } else if (
    key === "exec_command" ||
    key === "write_stdin" ||
    key === "code_execution" ||
    key === "code_mode" ||
    key === "bash" ||
    key === "code_execute"
  ) {
    header = body ? body.split("\n")[0] || body : "";
  } else if (body) {
    const firstLine = body.split("\n")[0] || body;
    header = firstLine.length > 72 ? `${firstLine.slice(0, 71)}…` : firstLine;
  } else if (raw.trim()) {
    const compact = raw.replace(/\s+/g, " ").trim();
    header = compact.length > 72 ? `${compact.slice(0, 71)}…` : compact;
  }

  if (body) {
    return {
      header,
      body,
      hasStructuredBody: true,
    };
  }

  // 尚抽不到 content/code：展示累计 raw JSON，保证用户仍能看到入参增长
  const fallback = fallbackStreamRawPreview(raw);
  return {
    header,
    body: fallback,
    hasStructuredBody: false,
  };
}

/** 正文以多行内容为主的工具：哪怕只生成了第一行也按行数报进度。 */
const LINE_FIRST_TOOLS = new Set([
  "write",
  "edit",
  "multi_edit",
  "code_execution",
  "code_mode",
  "code_execute",
]);

export type ToolStreamChipMetric = {
  kind: "pending" | "lines" | "chars";
  value: number;
};

/** 解码后正文的行数：末尾换行只表示上一行写完，不虚报新的一行。 */
export function countToolStreamBodyLines(body: string): number {
  if (!body) {
    return 0;
  }
  const lines = body.replace(/\r\n?/g, "\n").split("\n");
  if (lines[lines.length - 1] === "") {
    lines.pop();
  }
  return lines.length;
}
/** 后端未截断计数：窗口文本（头+尾）冻结后，chip 靠它们继续增长。 */
export type ToolStreamBackendMetric = {
  inputLength?: number;
  inputBodyLength?: number;
  inputLineCount?: number;
};

/**
 * streaming 时 chip 的计数口径（人话进度，不报 KB / chars）：
 * - 已解码出正文且是多行内容（或 write/edit/code 这类正文型工具）→ 已生成 N 行；
 * - 正文只有一行（命令 / 查询 / 提示词）→ 已生成 N 字，数字才跳得动；
 * - 正文还没开始（还在生成 path 等前置字段）→ 按累计参数长度报字数回退；
 * - 什么都还没到 → pending，只报状态。
 */
export function resolveToolStreamChipMetric(
  name: string,
  arg: string,
  body: string,
  backend?: ToolStreamBackendMetric
): ToolStreamChipMetric {
  const backendLines = backend?.inputLineCount ?? 0;
  if (body || backendLines > 0) {
    const lines = Math.max(countToolStreamBodyLines(body), backendLines);
    if (lines > 1 || LINE_FIRST_TOOLS.has(normalizeToolName(name))) {
      return { kind: "lines", value: Math.max(1, lines) };
    }
    if (body || (backend?.inputBodyLength ?? 0) > 0) {
      return {
        kind: "chars",
        value: Math.max(body.length, backend?.inputBodyLength ?? 0),
      };
    }
  }
  const argLength = Math.max(arg.length, backend?.inputLength ?? 0);
  if (argLength > 0) {
    return { kind: "chars", value: argLength };
  }
  return { kind: "pending", value: 0 };
}
/**
 * 计数只增不减钳制：半截转义解码偶尔会让正文短暂变短，数字不许回退。
 * 单位切换（字 → 行）是换了计数口径，钳制随之重置，不拿旧单位的最大值压新单位。
 */
export function clampToolStreamChipMetric(
  previous: ToolStreamChipMetric | null,
  next: ToolStreamChipMetric
): ToolStreamChipMetric {
  if (!previous || previous.kind !== next.kind) {
    return next;
  }
  return next.value >= previous.value ? next : previous;
}

export function formatToolStreamChipMetric(
  metric: ToolStreamChipMetric
): string {
  if (metric.kind === "lines") {
    return `已生成 ${metric.value} 行`;
  }
  if (metric.kind === "chars") {
    return `已生成 ${metric.value} 字`;
  }
  return "生成中…";
}
/** 展开预览只渲染的尾部行数：长文件不再逐行 span 全量挂 DOM。 */
export const TOOL_STREAM_PREVIEW_TAIL_LINES = 200;

export type ToolStreamTailWindow = {
  lines: string[];
  /** 被窗口省略的前部行数，0 表示全文都在窗口内。 */
  omittedLineCount: number;
  /** lines[0] 在全文中的行下标，供渲染 key 保持绝对身份、窗口滑动不重挂。 */
  startLineIndex: number;
};

export function resolveToolStreamTailWindow(
  text: string,
  maxLines: number = TOOL_STREAM_PREVIEW_TAIL_LINES
): ToolStreamTailWindow {
  const limit = Math.max(1, Math.floor(maxLines) || 1);
  const allLines = (text || "").replace(/\r\n?/g, "\n").split("\n");
  if (allLines.length <= limit) {
    return { lines: allLines, omittedLineCount: 0, startLineIndex: 0 };
  }
  const omittedLineCount = allLines.length - limit;
  return {
    lines: allLines.slice(omittedLineCount),
    omittedLineCount,
    startLineIndex: omittedLineCount,
  };
}
/**
 * 入参流展示分档（第 4 批体验收尾）：
 * - primary：正文长、值得盯着长的工具，流式卡默认半展开；
 * - secondary：入参就是一句话（查询词 / URL / 路径），只在摘要行
 *   显示已生成内容，不计数、不展开；
 * - standard：其余工具维持折叠 + 计数 chip，点开才看；
 * - none：MCP 不读 inputText，连摘要都不从入参里取。
 */
export type ToolArgStreamTier = "primary" | "secondary" | "standard" | "none";

const PRIMARY_STREAM_TOOLS = new Set([
  "write",
  "edit",
  "multi_edit",
  "code_execution",
  "code_mode",
  "code_execute",
  "task",
  "exit_plan_mode",
  "image_generation",
  "generate_image",
  "image_generate",
]);

const SECONDARY_STREAM_TOOLS = new Set([
  "search",
  "grep",
  "glob",
  "web_fetch",
  "read",
]);

/** 命令类工具只有多行才算第一档：单行命令摘要 + 计数就够了。 */
const MULTILINE_PRIMARY_TOOLS = new Set(["bash", "exec_command"]);

export function resolveToolArgStreamTier(
  name: string,
  body: string,
  backend?: ToolStreamBackendMetric
): ToolArgStreamTier {
  const key = normalizeToolName(name);
  if (key.startsWith("mcp__") || key.startsWith("mcp_")) {
    return "none";
  }
  if (PRIMARY_STREAM_TOOLS.has(key)) {
    return "primary";
  }
  if (MULTILINE_PRIMARY_TOOLS.has(key)) {
    const multiline =
      countToolStreamBodyLines(body) > 1 || (backend?.inputLineCount ?? 0) > 1;
    return multiline ? "primary" : "standard";
  }
  if (SECONDARY_STREAM_TOOLS.has(key)) {
    return "secondary";
  }
  return "standard";
}

/**
 * provider 整包缓冲（不逐 token 流式）时的降级文案阈值：
 * - 等待首帧：还没任何内容，8 秒内只报「生成中…」，超过 8 秒
 *   明说内容到达后显示，不让用户以为卡死；
 * - 长时间无增量：已有内容但 12 秒没新片段，报「仍在生成，
 *   等待下一段内容」；计数一旦再跳动文案自动消失。
 * 两档都只说生成中，永不报卡死 / 超时 —— 缓冲型 provider
 * 本来就会整包到达，慢不等于挂。
 */
export const TOOL_STREAM_FIRST_FRAME_STALE_MS = 8000;
export const TOOL_STREAM_NO_DELTA_STALE_MS = 12000;

export function resolveToolStreamStaleLabel(
  hasContent: boolean,
  idleMs: number
): string | null {
  if (!hasContent) {
    return idleMs >= TOOL_STREAM_FIRST_FRAME_STALE_MS
      ? "仍在生成，内容到达后显示"
      : "生成中…";
  }
  return idleMs >= TOOL_STREAM_NO_DELTA_STALE_MS
    ? "仍在生成，等待下一段内容"
    : null;
}

/**
 * 是否该自动展开流式卡：只有第一档、用户没手动开合过、当前折叠时。
 * 用户手动折叠后同轮内永不强行再展开（userToggled 由调用方在
 * 手动点击时置位，并靠开合持久表跨重挂保留）。
 */
export function shouldAutoOpenToolArgStream(
  tier: ToolArgStreamTier,
  userToggled: boolean,
  open: boolean
): boolean {
  return tier === "primary" && !userToggled && !open;
}
