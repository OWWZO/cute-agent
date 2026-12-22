/**
 * unified diff → 轻量预览行。
 *
 * 移植自 ZCode `lib/patchDiffPreview.ts` 的轻量分支，只保留工具卡内联 diff 用得到的部分：
 * - 剥掉 `diff --git` / `index` / `---` / `+++` 这些协议头，只留 hunk 正文，
 *   但 hunk 头 `@@ -44,7 +47,7 @@` 的 old/new 起始行要保留下来算真实行号；
 * - 没有 hunk 的 patch（rename-only / mode-only）退化为保留元信息行，避免展开后一片空白；
 * - 超大 patch 中间插一条截断 marker，由渲染层翻译成「已省略 N 行」。
 *
 * ⚠️ Cute 的 `buildEditDiffCode()` 产出的是**简化 patch**：文件头 + 裸 `@@` + 正文，
 * 没有 `@@ -1,3 +1,3 @@` 的行号区间。所以这里不能依赖行号做校验，只能按前缀分类。
 */

export type LightweightDiffLineKind = "added" | "removed" | "context";

export interface LightweightDiffLineParts {
  content: string;
  kind: LightweightDiffLineKind;
  marker: string;
  raw: string;
}

/** 超过这个行数就中间截断：内联 diff 挂在消息流里，不能让它拖垮渲染。 */
const MAX_PLAIN_TEXT_FALLBACK_RENDER_LINES = 800;
// 与 ZCode 同样用内部 marker token 承载截断信息，展示文案留给组件层（避免 lib 层硬编码中文）。
const TRUNCATED_MARKER_PREFIX = "\\ __CUTE_DIFF_TRUNCATED__:";
const TRUNCATED_MARKER_REGEX = /^\\ __CUTE_DIFF_TRUNCATED__:(\d+)$/;

function isPatchHunkHeaderLine(line: string): boolean {
  return line === "@@" || line.startsWith("@@ ");
}

const HUNK_HEADER_REGEX = /^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@/;

/** 一行在旧文件 / 新文件中的真实行号；增行无旧行号，删行无新行号。 */
export interface LightweightDiffLineNumbers {
  oldLineNumber: number | null;
  newLineNumber: number | null;
}

/** 解析 hunk 头的 old/new 起始行；裸 `@@`（简化 patch）返回 null，行号无从得知。 */
export function parsePatchHunkHeader(
  line: string
): { oldStart: number; newStart: number } | null {
  const matched = HUNK_HEADER_REGEX.exec(line);
  if (!matched) return null;
  return {
    oldStart: Number.parseInt(matched[1] ?? "", 10),
    newStart: Number.parseInt(matched[2] ?? "", 10),
  };
}

/**
 * patch 是否具备完整 diff 查看器（`@pierre/diffs` 的 `PatchDiff`）能解析的 hunk 头
 * —— 即带行号区间的 `@@ -44,7 +44,7 @@`。
 *
 * ⚠️ 前端 `toolDiff.ts buildEditDiffCode()` 的 LCS 回退产出的是**裸 `@@`**：
 * 那个形态喂给 `parsePatchFiles` 会得到 `hunks: 0`，面板一片空白。
 * 历史会话（toolResult 里没有后端 `diff` 字段）走的就是这条路径，
 * 所以调用方必须先判定，不兼容时退回 markdown 围栏渲染。
 */
export function isPatchDiffCompatible(patch: string): boolean {
  return /^@@ -\d+(?:,\d+)? \+\d+(?:,\d+)? @@/m.test(patch);
}

function buildTruncatedMarkerLine(omittedLineCount: number): string {
  return `${TRUNCATED_MARKER_PREFIX}${omittedLineCount}`;
}

export function parseTruncatedMarkerOmittedLineCount(line: string): number | null {
  const matched = TRUNCATED_MARKER_REGEX.exec(line);
  if (!matched) return null;

  const omittedLineCount = Number.parseInt(matched[1] ?? "", 10);
  if (!Number.isFinite(omittedLineCount) || omittedLineCount <= 0) return null;
  return omittedLineCount;
}

/** 去掉 unified diff 的 `+` / `-` / 空格协议前缀，取出真正的代码内容。 */
export function getPatchPreviewLineContent(line: string): string {
  if (line.startsWith("+") || line.startsWith("-") || line.startsWith(" ")) {
    return line.slice(1);
  }
  return line;
}

export function getLightweightDiffLineParts(line: string): LightweightDiffLineParts {
  if (line.startsWith("+")) {
    return {
      content: getPatchPreviewLineContent(line),
      kind: "added",
      marker: "+",
      raw: line,
    };
  }
  if (line.startsWith("-")) {
    return {
      content: getPatchPreviewLineContent(line),
      kind: "removed",
      marker: "-",
      raw: line,
    };
  }
  if (line.startsWith(" ")) {
    return {
      content: getPatchPreviewLineContent(line),
      kind: "context",
      marker: " ",
      raw: line,
    };
  }
  return {
    content: getPatchPreviewLineContent(line),
    kind: "context",
    marker: "",
    raw: line,
  };
}

/** 一行 diff 的解析结果：截断标记，或普通行（带已剥协议的展示内容与真实行号）。 */
export type ParsedLightweightDiffRow =
  | { kind: "omitted"; omittedLineCount: number }
  | {
      kind: "line";
      parts: LightweightDiffLineParts;
      /** 与 lines 等长对齐传入时才有；null 表示该行行号未知（裸 @@ / 元信息行）。 */
      lineNumbers: LightweightDiffLineNumbers | null;
    };

/**
 * 批量解析 diff 行。
 *
 * 渲染层把它交给 `useMemo`：同一份 `lines` 引用下只解析一次，
 * 父组件因 token 补齐 / 主题切换等原因重渲染时不再重复跑 regex 与分配。
 * 最多 800 行，每帧都重算是实打实的主线程浪费。
 */
export function parseLightweightDiffRows(
  lines: readonly string[],
  lineNumbers?: readonly (LightweightDiffLineNumbers | null)[]
): ParsedLightweightDiffRow[] {
  return lines.map((line, index) => {
    const omittedLineCount = parseTruncatedMarkerOmittedLineCount(line);
    if (omittedLineCount !== null) {
      return {
        kind: "omitted",
        omittedLineCount,
      };
    }
    return {
      kind: "line",
      parts: getLightweightDiffLineParts(line),
      lineNumbers: lineNumbers?.[index] ?? null,
    };
  });
}

function collectPatchMetadataPreviewLines(lines: readonly string[]): string[] {
  return lines.filter((line) => {
    if (!line.trim()) return false;
    return (
      !line.startsWith("diff --git ") &&
      !line.startsWith("index ") &&
      !line.startsWith("--- ") &&
      !line.startsWith("+++ ")
    );
  });
}

interface CollectedPreview {
  lines: string[];
  /** 与 lines 等长对齐；null = 该行真实行号未知。 */
  lineNumbers: (LightweightDiffLineNumbers | null)[];
}

function collectPlainTextPreview(lines: readonly string[]): CollectedPreview {
  const previewLines: string[] = [];
  const previewNumbers: (LightweightDiffLineNumbers | null)[] = [];
  let inHunk = false;
  // 双计数器：hunk 头给出 old/new 起始行，之后增行只推 new、删行只推 old、
  // 上下文行两边一起推。裸 @@ 没有起始行，计数器保持 null（行号未知，
  // 渲染层退回顺序编号），不能拿 1 硬凑冒充真实行号。
  // 对象持有计数器：闭包赋值 TS 收窄不到，裸 let 会被判成恒 null。
  const counters: { old: number | null; new: number | null } = {
    old: null,
    new: null,
  };

  const enterHunk = (header: string) => {
    inHunk = true;
    const parsed = parsePatchHunkHeader(header);
    counters.old = parsed?.oldStart ?? null;
    counters.new = parsed?.newStart ?? null;
  };

  for (const line of lines) {
    if (!inHunk) {
      if (isPatchHunkHeaderLine(line)) {
        enterHunk(line);
      }
      continue;
    }

    // 不能按 `+++ / ---` 前缀过滤：hunk 正文里真实存在以 `++` / `--` 开头的行。
    // 只跳过 hunk 头本身（但要先用它重置双计数器），进入 hunk 之后一律原样保留。
    if (isPatchHunkHeaderLine(line)) {
      enterHunk(line);
      continue;
    }
    previewLines.push(line);
    if (line.startsWith("\\")) {
      // `\ No newline at end of file` 是协议注记，不占任何一边的行号。
      previewNumbers.push(null);
    } else if (line.startsWith("+")) {
      previewNumbers.push({
        oldLineNumber: null,
        newLineNumber: counters.new,
      });
      if (counters.new !== null) counters.new += 1;
    } else if (line.startsWith("-")) {
      previewNumbers.push({
        oldLineNumber: counters.old,
        newLineNumber: null,
      });
      if (counters.old !== null) counters.old += 1;
    } else {
      previewNumbers.push({
        oldLineNumber: counters.old,
        newLineNumber: counters.new,
      });
      if (counters.old !== null) counters.old += 1;
      if (counters.new !== null) counters.new += 1;
    }
  }

  if (inHunk || previewLines.length > 0) {
    return { lines: previewLines, lineNumbers: previewNumbers };
  }

  // rename-only / mode-only 这类 patch 没有 @@，但变更信息仍然要展示。
  const metadata = collectPatchMetadataPreviewLines(lines);
  return { lines: metadata, lineNumbers: metadata.map(() => null) };
}

function limitPlainTextPreview(preview: CollectedPreview): CollectedPreview {
  const { lines, lineNumbers } = preview;
  if (lines.length <= MAX_PLAIN_TEXT_FALLBACK_RENDER_LINES) {
    return { lines: [...lines], lineNumbers: [...lineNumbers] };
  }

  const keepCount = MAX_PLAIN_TEXT_FALLBACK_RENDER_LINES - 1;
  const headCount = Math.ceil(keepCount / 2);
  const tailCount = keepCount - headCount;

  return {
    lines: [
      ...lines.slice(0, headCount),
      buildTruncatedMarkerLine(lines.length - keepCount),
      ...lines.slice(lines.length - tailCount),
    ],
    // 截断后尾部行号仍是真实行号（计数器在截断前已算好），不能按位置重编。
    lineNumbers: [
      ...lineNumbers.slice(0, headCount),
      null,
      ...lineNumbers.slice(lines.length - tailCount),
    ],
  };
}

/**
 * 内联 diff 的最终行列表：已剥协议头、已截断、已去掉尾部空行。
 * 空 patch 返回 `[""]`（渲染成一行空白），而不是空数组 —— 与 ZCode 一致，
 * 让调用方不必为「有 patch 但内容为空」再分一次支。
 */
/**
 * 内联 diff 的最终行列表 + 等长对齐的真实行号：已剥协议头、已截断、
 * 已去掉尾部空行。空 patch 返回一行空白 + [null]，与 lines 版一致。
 */
export function getPlainTextPatchPreview(patch: string): CollectedPreview {
  const normalized = limitPlainTextPreview(
    collectPlainTextPreview(patch.split(/\r?\n/))
  );

  while (
    normalized.lines.length > 0 &&
    normalized.lines[normalized.lines.length - 1] === ""
  ) {
    normalized.lines.pop();
    normalized.lineNumbers.pop();
  }

  return normalized.lines.length > 0
    ? normalized
    : { lines: [""], lineNumbers: [null] };
}

export function getPlainTextPatchPreviewLines(patch: string): string[] {
  return getPlainTextPatchPreview(patch).lines;
}
