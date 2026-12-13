const SUMMARY_MAX = 80;
const BASH_MAX = 72;

const NAME_ALIASES: Record<string, string> = {
  multiedit: "multi_edit",
  multiedits: "multi_edit",
  shell: "bash",
  run: "bash",
  exec: "bash",
  execute: "bash",
  execute_command: "bash",
  code_interpreter: "bash",
  // Cute-agent 的代码执行工具注册名是 code_execution（Python 解释器），
  // 与 code_interpreter 同义，一并按 execute 卡渲染。
  code_execution: "bash",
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
  todowrite: "todo",
  todo_write: "todo",
  todoread: "todo",
  todolist: "todo",
  todo_list: "todo",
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
  /**
   * Code Mode（GraalJS 同 JVM 执行 JS）入参是 `source` / `workspaceFile` / `inputs` /
   * `timeoutMs`，与 `code_execution` 同族，按 execute 卡渲染源码。
   * 缺这条别名会一路落到 generic，表现为没有源码预览、点不开右侧面板。
   */
  code_mode: "bash",
};

const TOOL_LABELS: Record<string, string> = {
  read: "Read",
  bash: "Bash",
  edit: "Edit",
  multi_edit: "Edit",
  write: "Write",
  grep: "Grep",
  glob: "Glob",
  ls: "LS",
  web_fetch: "Fetch",
  search: "Search",
  todo: "Todo",
  task: "Agent",
  askuserquestion: "提问",
  canvas_publish: "发布画布",
  html: "发布画布",
  list_data_sources: "数据目录",
  recall_schema: "召回数据",
  get_model_schema: "表结构",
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
  // code_mode 与 code_execution 共用 execute 卡渲染，但两者不是同一个工具：
  // 前者是 JS 编排，后者是 Python 解释器，标签必须区分。
  if (key === "code_mode") return "Code Mode";
  return TOOL_LABELS[NAME_ALIASES[key] ?? key] ?? (name?.trim() || "Tool");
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

/**
 * 抽「要执行的命令」全文（不截断），供 execute 卡展开区的 `$ 命令` 行使用。
 *
 * 与 `toolSummary` 的区别：summary 会 clip 到 72 字符用于摘要行，这里要完整命令，
 * 且要认 ZCode 的几种入参形态（字符串命令 / `["bash","-lc","<cmd>"]` 数组 / 对象字段）。
 */
export function extractExecuteCommand(arg?: string | null): string {
  const raw = (arg ?? "").trim();
  if (!raw) return "";

  // 数组形态：`["bash", "-lc", "<cmd>"]` —— 取 -lc 之后那一段。
  if (raw.startsWith("[")) {
    try {
      const parsed = JSON.parse(raw);
      if (Array.isArray(parsed) && parsed.every((item) => typeof item === "string")) {
        const parts = parsed.map((item: string) => item.trim()).filter(Boolean);
        const lcIndex = parts.indexOf("-lc");
        if (lcIndex >= 0 && parts[lcIndex + 1]) return parts[lcIndex + 1];
        return parts.join(" ");
      }
    } catch {
      // 落到下面按对象 / 原文处理
    }
  }

  const d = parseArg(raw);
  if (d) {
    const cmd = commandText(d);
    if (cmd) return cmd;
  }

  // 纯字符串命令：剥掉 `bash -lc ` 之类的包装前缀。
  const shellMatch = raw.match(/^(?:\/bin\/)?(?:zsh|bash|sh)\s+-lc\s+([\s\S]+)$/i);
  return (shellMatch ? shellMatch[1] : raw).replace(/^·\s*/, "").trim();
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
    const fallback = () => c(raw.replace(/^·\s*/, ""));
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
      case "bash": {
        const intent = str(d.intent)?.trim();
        if (intent) return c(intent);
        const cmd = commandText(d);
        return cmd ? c(cmd, BASH_MAX) : fallback();
      }
      case "browser":
      case "agent_browser":
      case "host_cli": {
        const intent = str(d.intent)?.trim();
        return intent ? c(intent) : fallback();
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
      case "todo":
      case "task": {
        const label =
          str(d.description) ??
          str(d.title) ??
          str(d.prompt) ??
          str(d.name) ??
          str(d.subagent_type) ??
          str(d.subAgentType);
        if (label) return c(label);
        let items: unknown[] | undefined;
        if (Array.isArray(d.todos)) {
          items = d.todos;
        } else if (Array.isArray(d.items)) {
          items = d.items;
        }
        if (items) return c(`${items.length} todos`);
        return fallback();
      }
      default:
        return fallback();
    }
  } catch {
    return raw;
  }
}

export function toolChip(tool: ToolChipInput): string {
  try {
    switch (normalizeToolName(tool.name)) {
      case "bash":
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

