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

/** streaming 时 chip 展示生成进度 */
export function formatToolStreamChip(arg: string, body: string): string {
  const n = (body || arg || "").length;
  if (n <= 0) {
    return "生成参数…";
  }
  if (n < 1024) {
    return `${n} chars`;
  }
  return `${(n / 1024).toFixed(n < 10 * 1024 ? 1 : 0)} KB`;
}

