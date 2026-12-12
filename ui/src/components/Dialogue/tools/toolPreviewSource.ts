/**
 * 工具卡 → 右侧预览的**内容**判定（Stage 3/4 共用）。
 *
 * 与 ChatView 传给工具卡的点击载荷区分：那个是「用户点了哪张卡」
 * （task + chat + fileIndex），本模块是「该展示什么内容」的判定结果。
 * 两者配合：点击载荷 → 本模块 → `CodeViewerSource` → 面板 / 侧栏 tab。
 *
 * 之所以独立成模块（而不是留在 `ChatView/index.tsx`）：ChatView 的模块图很重
 * （拉入整条对话渲染链），放这里才能在 node 环境直接单测判定逻辑。
 */

import type { CodeViewerSource } from "@/lib/codeViewerSource";
import {
  buildEditCodeViewerSource,
  buildFileCodeViewerSource,
  buildReadCodeViewerSource,
  buildTextCodeViewerSource,
  pathBaseName,
} from "@/lib/codeViewerSource";
import { resolveTaskFields, resolveTaskToolResult } from "@/utils/chat/toolCalls";
import {
  extractToolFilePath,
  normalizeToolName,
  toolLabel,
} from "./toolMeta";
import {
  buildEditDiffCode,
  extractEditFileSummaries,
  extractEditPath,
} from "./toolDiff";
import {
  resolveTaskToolArg,
  resolveTaskToolName,
  resolveTaskToolOutput,
  resolveTaskToolPatch,
  resolveTaskToolStatus,
} from "./toolTaskAdapter";

/** 右侧预览的完整描述：内容来源 + 运行时才知道的附加信息。 */
export type ToolPreviewSource = {
  source: CodeViewerSource;
  /** 降级原因（不在会话产物中 / 已失效 / 超体积上限） */
  unavailableReason?: string;
  /** 工具执行输出，patch 之外的兜底内容 */
  output?: string[];
  status?: "running" | "ok" | "error" | "suspended";
  /** 源文件路径（供侧栏判断能否并进同 key 的文件 tab） */
  path?: string;
  /** 片段预览的起始行号（1 基）。read 的行片段靠它把 gutter 对齐到真实行号 */
  startLine?: number;
  /**
   * 整文件预览拿不到文件时的兜底正文。
   *
   * 典型场景：`workspace_read` 只回了一段内容，文件不在会话产物里 ——
   * 此时宁可展示已读到的那一段，也不要弹「无法预览」。
   */
  fallbackContent?: string;
};

/**
 * 工具卡上「点哪里」决定「看什么」。
 *
 * - `file`：点文件名 chip —— 看整份文件；
 * - `detail`：点内联面板上的展开按钮 —— 看这张卡内联展示的那段内容
 *   （read 的行片段、write 的新增正文、edit 的差异）。
 */
export type ToolPreviewIntent = "file" | "detail";

/** 工具卡 → 右侧预览的统一点击载荷。 */
export type OpenToolPreviewHandler = (
  task: CHAT.Task,
  chat: CHAT.SessionTurnSummary,
  fileIndex?: number,
  intent?: ToolPreviewIntent
) => void;

/** 从 write 的入参里取要写入的正文。 */
function extractWriteContent(arg: string): string | undefined {
  const trimmed = (arg || "").trim();
  if (!trimmed.startsWith("{")) return undefined;
  try {
    const parsed = JSON.parse(trimmed);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      return undefined;
    }
    const record = parsed as Record<string, unknown>;
    const content = record.content ?? record.contents ?? record.text;
    return typeof content === "string" ? content : undefined;
  } catch {
    return undefined;
  }
}

/** 宽松解析工具结果里的 JSON 对象（读不到就返回 null，不抛）。 */
function parseObject(text: string | undefined): Record<string, unknown> | null {
  const trimmed = (text || "").trim();
  if (!trimmed.startsWith("{")) return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    return null;
  }
  return parsed && typeof parsed === "object" && !Array.isArray(parsed)
    ? (parsed as Record<string, unknown>)
    : null;
}

/** 正整数行号；其余一律当作缺失。 */
function positiveLine(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) && value > 0
    ? Math.floor(value)
    : undefined;
}

/**
 * 从 read 工具的结果里取正文与起始行号。
 *
 * Cute-agent 的 `workspace_read` 返回结构化结果
 * `{ type: "text", path, startLine, endLine, numLines, totalLines, content, truncated? }`
 * —— **正文就在结果里**，不需要再去会话产物清单里找 URL。
 * 这条路径覆盖「读工作区任意文件」，正好绕开决策点 B（前端没有按绝对路径读文件的接口）。
 *
 * `type === "file_unchanged"` 时后端只回一个占位 stub、不带 content，返回 null 让调用方回退。
 */
export type ReadSnippet = {
  content: string;
  path?: string;
  startLine?: number;
};

export function extractReadSnippet(tool: CHAT.Task): ReadSnippet | null {
  const record = parseObject(resolveTaskToolResult(tool)?.toolResult);
  if (!record || record.type === "file_unchanged") return null;
  const content = typeof record.content === "string" ? record.content : "";
  if (!content) return null;
  return {
    content,
    path: typeof record.path === "string" ? record.path : undefined,
    startLine: positiveLine(record.startLine),
  };
}

/**
 * read 没有正文时的提示文案。
 *
 * 后端去重（`type === "file_unchanged"`）等场景把提示放在 `message` 里，
 * 正文缺席并不代表这次调用没发生 —— 卡片要把它显示出来，而不是留一行空壳。
 *
 * 只认文本读取的两种形态：图片结果的 `message` 是给模型看的技术说明
 * （“以多模态内容加载”），不适合当成卡片正文展示给用户。
 */
export function extractReadNotice(tool: CHAT.Task): string | null {
  const resultMap = resolveTaskFields(tool) as Record<string, unknown>;
  const result = resolveTaskToolResult(tool);
  const directError =
    (typeof resultMap.errorMsg === "string" && resultMap.errorMsg.trim()) ||
    (typeof resultMap.error_message === "string" && resultMap.error_message.trim());
  if (directError) return directError;
  const record = parseObject(result?.toolResult);
  if (!record) return null;
  const type = typeof record.type === "string" ? record.type : "";
  // `image_too_large` 是 soft-fail：`failed=false`，但 `message` 是给用户看的
  // 可执行提示（改用更小的截图范围等），必须像 file_unchanged 一样展示。
  // 成功读取图片的 `image` 类型仍然排除：那条 message 是给模型的技术说明。
  if (
    type !== "file_unchanged" &&
    type !== "text" &&
    type !== "image_too_large"
  ) {
    return null;
  }
  const content = typeof record.content === "string" ? record.content : "";
  if (content) return null;
  const message = typeof record.message === "string" ? record.message.trim() : "";
  return message || null;
}

/**
 * read 入参里的起始行：`start_line`（旧版叫 `offset`）。
 *
 * 内联面板要按它把 gutter 对齐到真实行号。结果里的 `startLine` 更权威，
 * 这里只是结果缺字段时的回退 —— 两者必须分开，因为结果可能整个缺席
 * （`file_unchanged` 占位）。
 */
export function parseReadStartLine(arg: string): number {
  const record = parseObject(arg);
  if (!record) return 1;
  return positiveLine(record.start_line) ?? positiveLine(record.offset) ?? 1;
}

/**
 * 从工具任务算出「该在右侧展示什么」。
 *
 * 纯函数（无 hook / 无闭包状态），因此「点开的 tab」与「独立面板」共用同一份判定，
 * 不会出现两条路径显示不同内容。
 *
 * 分三种情况：
 * 1. 多文件 edit + `fileIndex` → 取该文件自己的 patch（否则永远只看第一个文件）；
 * 2. `read` → 打开文件内容（不是 diff）；
 * 3. 其余 → 按 edit 语义构造 patch，无 patch 时退化为 file source。
 */
export function buildToolPreviewSource(
  task: CHAT.Task,
  fileIndex?: number,
  intent: ToolPreviewIntent = "detail"
): ToolPreviewSource | null {
  const name = resolveTaskToolName(task);
  const arg = resolveTaskToolArg(task);
  const output = resolveTaskToolOutput(task);
  const status = resolveTaskToolStatus(task);
  // 后端 unified diff（带文件真实行号 + 3 行上下文）。历史会话没有该字段时返回 null，
  // 由 buildEditDiffCode / extractEditFileSummaries 内部回退到片段 LCS。
  const backendPatch = resolveTaskToolPatch(task);

  // 1. 多文件 edit：按 fileIndex 取该文件自己的 patch / 路径。
  const summaries = extractEditFileSummaries(name, arg, backendPatch);
  const picked = fileIndex != null ? summaries[fileIndex] : undefined;
  if (picked) {
    // 点文件名 chip → 整文件；点内联展开 → 该文件的 diff。
    if (intent === "file") {
      return {
        source: buildFileCodeViewerSource(picked.path),
        path: picked.path,
        output,
        status,
      };
    }
    return {
      source: buildEditCodeViewerSource({
        path: picked.path,
        fileName: picked.fileName,
        patch: picked.patch,
      }),
      path: picked.path,
      output,
      status,
    };
  }

  // 2. read：文件名 chip 看整文件，内联展开看本次读到的片段（都不是 diff）。
  if (normalizeToolName(name) === "read") {
    const argPath = extractToolFilePath(arg);
    const result = extractReadSnippet(task);
    const readPath = result?.path || argPath;

    // 2c. 点内联展开按钮 → 只展示这次读到的行片段（带真实起始行号）。
    if (intent === "detail" && result && readPath) {
      return {
        source: buildTextCodeViewerSource({
          title: pathBaseName(readPath) || readPath,
          path: readPath,
          content: result.content,
          highlight: "read",
        }),
        path: readPath,
        output,
        status,
        startLine: result.startLine ?? parseReadStartLine(arg),
      };
    }

    // 2a. 点文件名 chip → 整文件；整文件读不到时用已读片段兜底，至少不是空白。
    if (intent === "file" && result && readPath) {
      return {
        source: buildFileCodeViewerSource(readPath),
        path: readPath,
        output,
        status,
        fallbackContent: result.content,
      };
    }

    // 2b. 没拿到正文（file_unchanged / 历史数据）→ 出 file source；
    //     产物 URL 与降级提示由 ActionView 按会话产物 catalog 补齐。
    if (readPath) {
      return {
        source: buildReadCodeViewerSource({ path: readPath }),
        path: readPath,
        unavailableReason: `该文件不在会话产物中，无法预览：${readPath}`,
        output,
        status,
      };
    }
  }

  // 3. 其余：按 edit 语义构造。
  const patch = buildEditDiffCode({
    name,
    arg,
    backendPatch,
  });
  const path = extractEditPath(arg);

  // 3b. 点文件名 chip → 整文件（不是 diff）。
  if (intent === "file" && path) {
    // write 的正文就在入参里：产物索引晚一拍时先用它兜底，
    // 用户点刚写完的文件不应该看到「不在会话产物中」。
    const writtenContent =
      normalizeToolName(name) === "write"
        ? extractWriteContent(arg)
        : undefined;
    return {
      source: buildFileCodeViewerSource(path),
      path,
      output,
      status,
      fallbackContent: writtenContent,
    };
  }

  // 3a. write 没有 old_string，构造不出 diff；直接展示「写进去的正文」，
  //     不依赖产物 URL 是否已就绪（workspace_write 的返回里只有 chars，没有 content）。
  if (normalizeToolName(name) === "write" && path) {
    const content = extractWriteContent(arg);
    if (content !== undefined) {
      return {
        source: buildTextCodeViewerSource({
          title: pathBaseName(path) || path,
          path,
          content,
          highlight: "added",
        }),
        path,
        output,
        status,
      };
    }
  }

  return {
    source: buildEditCodeViewerSource({
      path: path || toolLabel(name),
      fileName: path ? pathBaseName(path) : toolLabel(name),
      patch: patch || undefined,
    }),
    path: path || undefined,
    output,
    status,
  };
}
