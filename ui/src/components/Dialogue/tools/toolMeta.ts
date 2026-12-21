import { pickJsonStringField } from "@/utils/jsonStreamField";

const SUMMARY_MAX = 80;
const BASH_MAX = 72;

const CODE_LIKE_TOOLS = new Set([
  "bash",
  "exec_command",
  "write_stdin",
  "code_execution",
  "code_mode",
  "host_cli",
  "browser",
  "agent_browser",
]);

const NAME_ALIASES: Record<string, string> = {
  multiedit: "multi_edit",
  multiedits: "multi_edit",
  shell: "bash",
  run: "bash",
  exec: "bash",
  execute: "bash",
  execute_command: "bash",
  code_interpreter: "bash",
  ripgrep: "grep",
  rg: "grep",
  find: "glob",
  fetch: "web_fetch",
  webfetch: "web_fetch",
  url_fetch: "web_fetch",
  urlfetch: "web_fetch",
  list: "ls",
  listdir: "ls",
  list_dir: "ls",
  agent: "task",
  subagent: "task",
  agent_dispatch: "task",
  websearch: "search",
  web_search: "search",
  internal_search: "search",
  read_file: "read",
  read_tool: "read",
  write_file: "write",
  edit_file: "edit",
  file_edit: "edit",
  /**
   * Cute-agent 后端（`runtime/tool/workspace/Workspace*Tool.java`）注册的是
   * `workspace_*` 前缀名，不是 Claude 风格的裸名。缺了这几条别名，
   * `workspace_read` / `workspace_write` / `workspace_edit` 会一路落到 generic，
   * 表现为「工具卡没有文件名 chip、点了不开右侧」。
   *
   * 入参字段已核对与裸名渲染器一致：
   * read→`path`/`start_line`/`line_count`，write→`path`/`content`，
   * edit→`path`/`old_string`/`new_string`，glob/grep→`path`/`pattern`，list→`path`。
   *
   * 注意：**不要**给 `deep_search` 加 → `search` 的别名 —— `ActionPanel/useMsgTypes.ts`
   * 用 `toolName === "search"` 判定「结果列表」渲染，deep_search 产出的是报告文件，
   * 别名过去会让它误入列表渲染。
   */
  workspace_read: "read",
  workspace_write: "write",
  workspace_edit: "edit",
  workspace_glob: "glob",
  workspace_grep: "grep",
  workspace_list: "ls",
  /**
   * 必须与 `toolRegistry.resolveToolRendererKind` 的派发键保持同一套归一化语义：
   * 后端可能以 snake_case 注册这两个工具，不别名就会被判成 generic。
   */
  ask_user_question: "askuserquestion",
  request_desktop_control: "requestdesktopcontrol",
};

const TOOL_LABELS: Record<string, string> = {
  read: "读取",
  bash: "命令",
  exec_command: "执行命令",
  write_stdin: "终端写入",
  code_execution: "运行 Python",
  code_mode: "运行 JS",
  host_cli: "主机 CLI",
  browser: "浏览器",
  agent_browser: "浏览器",
  edit: "编辑",
  multi_edit: "编辑",
  write: "写入",
  grep: "搜索",
  glob: "查找文件",
  ls: "列目录",
  web_fetch: "抓取网页",
  search: "搜索",
  todo: "待办",
  task: "子智能体",
  askuserquestion: "提问",
  agentlist: "子智能体",
  canvas_publish: "发布画布",
  html: "发布画布",
  list_data_sources: "数据目录",
  recall_schema: "召回数据",
  get_model_schema: "表结构",
  skills_search: "技能搜索",
  toolsearch: "搜索工具",
  tooldescribe: "工具说明",
  listmcpresources: "MCP 资源",
  readmcpresource: "读取资源",
  memory: "记忆",
  session_search: "会话检索",
  get_ui_components: "UI 组件",
  image_generation: "生成图片",
  image_generation_tool: "生成图片",
  image_ocr: "识别图片",
  run_sql: "问数",
};

export type ToolChipInput = {
  name: string;
  arg?: string;
  output?: string[];
  timing?: string;
  status?: string;
};

function rawKey(name: string): string {
  return (name ?? "").trim().toLowerCase().replace(/[\s-]+/g, "_");
}

export function normalizeToolName(name: string): string {
  const key = rawKey(name);
  return NAME_ALIASES[key] ?? key;
}

export function toolLabel(name: string): string {
  const key = rawKey(name);
  const known = TOOL_LABELS[NAME_ALIASES[key] ?? key];
  if (known) return known;
  // 未知工具标签人话化：snake/kebab 转空格分词，不把内部命名原样上行头
  const human = (name ?? "").trim().replace(/[_-]+/g, " ").trim();
  return human || "工具";
}

function clip(s: string, max = SUMMARY_MAX): string {
  const trimmed = s.trim();
  return trimmed.length > max ? `${trimmed.slice(0, max - 1)}…` : trimmed;
}

function isEmptyArg(
  arg: string | null | undefined,
  d: Record<string, unknown> | null
): boolean {
  const s = (arg ?? "").trim();
  if (s === "" || s === "{}" || s === "[]" || s === "null") return true;
  if (d && Object.keys(d).length === 0) return true;
  return false;
}

function parseArg(
  arg: string | null | undefined
): Record<string, unknown> | null {
  const s = (arg ?? "").trim();
  if (!s.startsWith("{")) return null;
  try {
    const v = JSON.parse(s);
    return v && typeof v === "object" && !Array.isArray(v)
      ? (v as Record<string, unknown>)
      : null;
  } catch {
    return null;
  }
}

function str(v: unknown): string | undefined {
  return typeof v === "string" && v.length > 0 ? v : undefined;
}

function num(v: unknown): number | undefined {
  return typeof v === "number" && Number.isFinite(v) ? v : undefined;
}

function urlHost(url: string): string {
  try {
    const u = new URL(url);
    const seg = u.pathname.split("/").filter(Boolean)[0];
    return seg ? `${u.host}/${seg}` : u.host;
  } catch {
    return url.replace(/^https?:\/\//, "");
  }
}

/**
 * 代码型工具统一要求模型填写 `intent`（见 ToolCallIntentSchema）。
 * 这里把模型写的调用目的抽出来，作为工具卡折叠摘要；参数还在流式输出时
 * 也尽量从未闭合的 JSON 中提取，空值由调用方回退到命令 / 源码摘要。
 */
export function toolCallIntent(
  name: string,
  arg?: string | null
): string {
  if (!CODE_LIKE_TOOLS.has(normalizeToolName(name))) return "";
  return pickJsonStringField("intent", arg ?? "")
    .replace(/\s+/g, " ")
    .trim();
}

export function filePath(d: Record<string, unknown>): string | undefined {
  return (
    str(d.path) ??
    str(d.file_path) ??
    str(d.filePath) ??
    str(d.filename) ??
    str(d.fileName) ??
    str(d.file_name) ??
    str(d.targetPath) ??
    str(d.outputFileName) ??
    str(d.displayName) ??
    str(d.name)
  );
}

/**
 * 从工具入参里抽「真实文件路径」。
 * 与 `toolSummary` 的区别：这里只认路径字段，不拼 offset/limit 之类的行号后缀，
 * 供右侧预览定位文件用。
 */
export function extractToolFilePath(
  arg?: string | null
): string | undefined {
  const d = parseArg(arg);
  if (!d) return undefined;
  return filePath(d);
}

/**
 * 命令类工具的字段优先级。execute 卡的展开区（`$ 命令`）与折叠摘要共用这一处，
 * 避免两边各列一份、逐渐漂移（历史上摘要就漏了 `input`）。
 *
 * `source` 是 Cute-agent `code_execution` 的代码字段名，`input` 是 Code-Mode 的入参字段。
 */
function commandText(d: Record<string, unknown>): string | undefined {
  return (
    str(d.command) ??
    str(d.cmd) ??
    str(d.script) ??
    str(d.code) ??
    str(d.source) ??
    str(d.input)
  );
}

export function toolSummary(
  name: string,
  arg?: string | null,
  full = false
): string {
  const raw = arg ?? "";
  const c = (s: string, max = SUMMARY_MAX): string =>
    full ? s.trim() : clip(s, max);
  try {
    const d = parseArg(arg);
    if (!full && isEmptyArg(arg, d)) return "";
    const intent = toolCallIntent(name, arg);
    if (intent) return c(intent);
    const fallback = () => {
      const text = raw.replace(/^·\s*/, "").trim();
      if (full) return c(text);
      // 原始 JSON 永不上摘要行：解析失败/未知形状只报参数规模
      if (text.startsWith("{") || text.startsWith("[")) {
        const count = d ? Object.keys(d).length : 0;
        return count > 0 ? `参数 ${count} 项` : "参数";
      }
      return c(text);
    };
    if (!d) return fallback();

    switch (normalizeToolName(name)) {
      case "read": {
        const path = filePath(d);
        if (!path) return fallback();
        const start =
          num(d.offset) ?? num(d.line_start) ?? num(d.start_line);
        // line_count 是 Cute-agent `workspace_read` 的读行数字段名。
        const len = num(d.limit) ?? num(d.length) ?? num(d.line_count);
        const end =
          num(d.line_end) ??
          num(d.end_line) ??
          (start !== undefined && len !== undefined
            ? start + len
            : undefined);
        if (start !== undefined && end !== undefined) {
          return c(`${path}:${start}-${end}`);
        }
        if (start !== undefined) return c(`${path}:${start}`);
        return c(path);
      }
      case "write": {
        const path = filePath(d);
        return path ? c(`${path}  created`) : fallback();
      }
      case "canvas_publish":
      case "html": {
        const path = str(d.html_path) ?? str(d.htmlPath) ?? filePath(d);
        return path ? c(path) : fallback();
      }
      case "edit":
      case "multi_edit": {
        const path = filePath(d);
        return path ? c(path) : fallback();
      }
      case "bash":
      case "exec_command": {
        const cmd = commandText(d);
        return cmd ? c(cmd, BASH_MAX) : fallback();
      }
      case "write_stdin": {
        const chars = str(d.chars);
        return chars && chars.trim()
          ? c(`→ ${chars}`, BASH_MAX)
          : "轮询输出";
      }
      case "code_execution":
      case "code_mode": {
        const file = str(d.workspaceFile) ?? str(d.workspace_file);
        if (file) return c(file);
        const source = str(d.source)?.trim();
        if (source) {
          const firstLine = source.split("\n").find((line) => line.trim());
          return c(firstLine?.trim() ?? source);
        }
        return fallback();
      }
      case "host_cli": {
        const cli = str(d.tool)?.trim();
        if (!cli) return fallback();
        const args = Array.isArray(d.args)
          ? d.args.filter((item): item is string => typeof item === "string")
          : [];
        return c([cli, ...args].join(" "));
      }
      case "grep":
      case "search": {
        const pattern =
          str(d.pattern) ?? str(d.query) ?? str(d.regex) ?? str(d.q);
        const path = str(d.path) ?? str(d.glob) ?? str(d.include);
        if (pattern && path) return c(`${pattern}  in ${path}`);
        if (pattern) return c(pattern);
        // 与 glob 同一形状：没有 pattern 时退回路径本身，用上面算好的 path，
        // 别漏掉 glob / include 兜底的那几种入参形态。
        if (path) return c(path);
        return fallback();
      }
      case "glob": {
        const pattern = str(d.pattern) ?? str(d.glob) ?? str(d.query);
        const path = str(d.path) ?? str(d.cwd);
        if (pattern && path) return c(`${pattern}  in ${path}`);
        if (pattern) return c(pattern);
        // 没有 pattern 时退回路径本身：这里必须用上面算好的 path，
        // 直接读 str(d.path) 会漏掉 d.cwd 兜底的那一种入参形态。
        if (path) return c(path);
        return fallback();
      }
      case "ls": {
        const dir =
          str(d.path) ?? str(d.dir) ?? str(d.directory) ?? str(d.cwd);
        return dir ? c(dir) : fallback();
      }
      case "web_fetch": {
        const url = str(d.url) ?? str(d.uri);
        return url ? c(urlHost(url)) : fallback();
      }
      case "task": {
        const label =
          str(d.description) ??
          str(d.title) ??
          str(d.prompt) ??
          str(d.name) ??
          str(d.subagent_type) ??
          str(d.subAgentType);
        if (label) return c(label);
        return fallback();
      }
      case "agentlist": {
        // 管理类工具的参数是查询条件，不是用户可读摘要；摘要行只保留动作。
        return "列出子智能体";
      }
      case "readmcpresource": {
        const server = str(d.server)?.trim();
        const uri = str(d.uri)?.trim();
        if (server && uri) return c(`${server} · ${uri}`);
        return uri ? c(uri) : fallback();
      }
      case "listmcpresources": {
        const server = str(d.server)?.trim();
        return server ? c(`服务 ${server}`) : "列出全部 MCP 资源";
      }
      case "memory": {
        const operations = Array.isArray(d.operations) ? d.operations : null;
        if (operations && operations.length > 0) {
          return c(`批量记忆 · ${operations.length} 项`);
        }
        const action = str(d.action)?.trim().toLowerCase();
        const target = str(d.target)?.trim().toLowerCase();
        const actionLabel =
          action === "add"
            ? "新增记忆"
            : action === "replace"
              ? "替换记忆"
              : action === "remove"
                ? "删除记忆"
                : "记忆操作";
        const targetLabel =
          target === "user"
            ? "用户画像"
            : target === "curated"
              ? "Agent 笔记"
              : "";
        return targetLabel ? c(`${actionLabel} · ${targetLabel}`) : actionLabel;
      }
      case "session_search": {
        const query = str(d.query)?.trim();
        const sessionId = str(d.session_id)?.trim();
        const around = num(d.around_message_id);
        if (around !== undefined) {
          return c(`定位会话消息 #${around}`);
        }
        if (query && sessionId) return c(`在会话内搜索 ${query}`);
        if (query) return c(`搜索 ${query}`);
        if (sessionId) return c(`读取会话 ${sessionId}`);
        return "浏览最近会话";
      }
      case "run_sql": {
        return d.dryRun === true ? "校验 SQL 执行计划" : "执行只读查询";
      }
      case "get_ui_components": {
        return "查看可用组件";
      }
      default: {
        // 未知工具语义摘要：只答对象是谁——挑第一个人话字段，没有就报参数规模，
        // 内部 ID 类字段永不进摘要行。
        const pick =
          str(d.description) ??
          str(d.title) ??
          str(d.name) ??
          str(d.query) ??
          str(d.url) ??
          str(d.path) ??
          str(d.action);
        if (pick) return c(pick);
        const count = Object.keys(d).length;
        return count > 0 ? `参数 ${count} 项` : "";
      }
    }
  } catch {
    return raw;
  }
}

export function toolChip(tool: ToolChipInput): string {
  try {
    switch (normalizeToolName(tool.name)) {
      case "bash":
      case "exec_command":
      case "write_stdin":
      case "code_execution":
      case "code_mode":
      case "host_cli":
        return tool.timing || "";
      case "read":
        if (tool.output && tool.output.length > 0) {
          return `${tool.output.length} lines`;
        }
        return "";
      case "edit":
      case "multi_edit":
      case "write": {
        // 精确 +A −B 由 EditToolCall.formatEditDiffChip 负责；此处兜底 output 文本
        if (tool.output) {
          for (const line of tool.output) {
            const match = line.match(/\+(\d+).*[-−](\d+)/);
            if (match) return `+${match[1]} −${match[2]}`;
          }
          if (tool.status !== "error") return "edited";
        }
        return "";
      }
      case "grep":
      case "search":
        if (tool.output && tool.output.length > 0) {
          return `${tool.output.length} results`;
        }
        return "";
      default:
        return "";
    }
  } catch {
    return "";
  }
}

/**
 * 工具耗时文案。`approximate` 用于行时间戳派生的约数（createdAt→updatedAt），
 * 与服务端实测耗时区分，避免把约数当精确值展示。
 */
export function formatToolDuration(
  ms?: number,
  approximate = false
): string {
  if (typeof ms !== "number" || !Number.isFinite(ms) || ms <= 0) {
    return "";
  }
  const prefix = approximate ? "约" : "";
  if (ms < 1000) {
    return `${prefix}${Math.round(ms)}ms`;
  }
  const seconds = ms / 1000;
  if (seconds < 60) {
    return `${prefix}${seconds.toFixed(1)}s`;
  }
  const minutes = Math.floor(seconds / 60);
  const rest = Math.round(seconds % 60);
  return `${prefix}${minutes}m${rest > 0 ? ` ${rest}s` : ""}`;
}
