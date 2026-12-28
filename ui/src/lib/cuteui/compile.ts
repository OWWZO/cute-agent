import { bannedApiDiagnostics } from './banned';
import { completionCandidates, scanSource } from './completion';
import { fnv1a } from './hash';
import { TransformCache, tryTransform, type TransformResult } from './transform';
import type { CompileDiagnostic, CompileOutcome } from './types';

export interface CompileOptions {
  blockId?: string;
  final?: boolean;
  cache?: TransformCache;
}

type TransformError = Extract<TransformResult, { ok: false }>;

function errorIndexFromError(error: TransformError, source: string): number {
  const lines = source.split('\n');
  let index = 0;
  for (let l = 0; l < Math.min(error.line - 1, lines.length); l++) {
    index += lines[l].length + 1;
  }
  index += Math.max(0, error.column - 1);
  return Math.min(index, source.length);
}

/** 报错位置在源码尾部之前 → 是中间写错了，不是“还没写完” */
function looksInterior(error: TransformError, source: string): boolean {
  if (/unterminated/i.test(error.message)) {
    return source
      .split('\n')
      .slice(error.line)
      .some((line) => line.trim().length > 0);
  }
  return errorIndexFromError(error, source) < source.trimEnd().length - 1;
}

function lineText(source: string, line: number): string {
  const lines = source.split('\n');
  return (lines[line - 1] ?? '').slice(0, 120);
}

function snippetAt(source: string, line: number, column: number): string {
  return lineText(source, line).slice(Math.max(0, column - 1)).slice(0, 80);
}

/**
 * 定版前的 JSX 属性预检：`level={2">` 这类“花括号里多写了引号 / 漏了 }”
 * 会让 Sucrase 的引号一路吞到几十行之后，行号失去定位价值；这里直接按属性行报错。
 */
function malformedJsxAttribute(
  source: string,
): { line: number; column: number; message: string } | null {
  const attributeStart = /\b([A-Za-z_][\w-]*)\s*=\s*\{/g;
  const validBeforeQuote = /[(,:[?+\-*/%!&|=<>;{]/;
  const lines = source.split('\n');
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index];
    attributeStart.lastIndex = 0;
    let match: RegExpExecArray | null;
    while ((match = attributeStart.exec(line)) !== null) {
      const openBrace = match.index + match[0].length - 1;
      let quote: string | null = null;
      for (let cursor = openBrace + 1; cursor < line.length; cursor += 1) {
        const char = line[cursor];
        if (quote) {
          if (char === '\\') {
            cursor += 1;
          } else if (char === quote) {
            quote = null;
          }
          continue;
        }
        if (char === '"' || char === "'" || char === '`') {
          let previous = cursor - 1;
          while (previous > openBrace && /\s/.test(line[previous])) previous -= 1;
          const before = previous > openBrace ? line[previous] : '';
          if (before && !validBeforeQuote.test(before)) {
            return {
              line: index + 1,
              column: match.index + 1,
              message: `JSX 属性 ${match[1]} 的花括号里多写了引号或漏了 }，检查这一行（如 level={2"> 应为 level={2}>）`,
            };
          }
          quote = char;
          continue;
        }
        if (char === '}') break;
      }
    }
  }
  return null;
}

/** 把常见的 JSX 写法错误翻译成可直接照做的修改建议，errorType 与定位保持不变。 */
function friendlySyntaxMessage(message: string, source: string, line: number): string {
  if (/unterminated string/i.test(message)) {
    return '字符串没有闭合：检查这一行的引号是否成对，以及 JSX 属性是否漏了 } 或多写了引号（如 level={2"> 应为 level={2}>）';
  }
  if (!/^Unexpected token\b/.test(message)) return message;
  const content = lineText(source, line);
  if (
    /[\w-]+\s*=\s*"[^"]*"\s*\+/.test(content) ||
    /[\w-]+\s*=\s*'[^']*'\s*\+/.test(content)
  ) {
    return 'JSX 属性里的字符串拼接需要用 {} 包起来，例如 title={"第 " + n + " 步"}';
  }
  return message;
}

function lastLineOf(source: string): { line: number; column: number } {
  const lines = source.split('\n');
  return { line: lines.length, column: (lines[lines.length - 1]?.length ?? 0) + 1 };
}

/**
 * 编译单个 UI 块：
 * - 原文完整 → complete
 * - 原文残缺但能补成“最后闭合子树” → partial
 * - 还没写完的中间态 → incomplete（不产诊断）
 * - 确定出错或已到生成结束仍不完整 → error + 结构化诊断
 */
export function compileSource(source: string, options: CompileOptions = {}): CompileOutcome {
  const { blockId, final = false, cache } = options;
  const sourceHash = fnv1a(source);
  const diagnostics: CompileDiagnostic[] = [];

  if (!source.trim()) {
    // 流式中间态的空块先不报错；已定版仍是空块就是确定失败，
    // 必须产诊断走显式失败 + Autofix，不能让界面永远停在「正在准备」。
    if (final) {
      diagnostics.push({
        blockId,
        phase: 'compile',
        errorType: 'incomplete',
        line: 1,
        column: 1,
        message: '界面代码为空：围栏里没有可渲染的 Block()',
        snippet: '',
        sourceHash,
      });
      return { status: 'error', code: null, diagnostics, sourceHash };
    }
    return { status: 'incomplete', code: null, diagnostics, sourceHash };
  }
  const scan = scanSource(source);
  diagnostics.push(...bannedApiDiagnostics(scan, source, blockId, sourceHash));
  if (diagnostics.some((diagnostic) => diagnostic.errorType === 'banned-api')) {
    return { status: 'error', code: null, diagnostics, sourceHash };
  }

  if (final) {
    const malformed = malformedJsxAttribute(source);
    if (malformed) {
      diagnostics.push({
        blockId,
        phase: 'compile',
        errorType: 'syntax',
        line: malformed.line,
        column: malformed.column,
        message: malformed.message,
        snippet: lineText(source, malformed.line),
        sourceHash,
      });
      return { status: 'error', code: null, diagnostics, sourceHash };
    }
  }

  const runTransform = (input: string): TransformResult =>
    cache ? cache.get(input) : tryTransform(input);

  const structurallyUnfinished =
    scan.mismatch === null &&
    (scan.partialTagStart !== null ||
      scan.unterminated !== null ||
      scan.brackets.length > 0 ||
      scan.jsxStack.length > 0 ||
      scan.mode !== 'code');

  const syntaxDiagnostic = (error: TransformError): CompileOutcome => {
    diagnostics.push({
      blockId,
      phase: 'compile',
      errorType: 'syntax',
      line: error.line,
      column: error.column,
      message: friendlySyntaxMessage(error.message, source, error.line),
      snippet: snippetAt(source, error.line, error.column),
      sourceHash,
    });
    return { status: 'error', code: null, diagnostics, sourceHash };
  };

  // 结构闭合（含闭合标签对不上的情况）：直接转译，失败即语法错误
  if (scan.mismatch) {
    const direct = runTransform(source);
    if (direct.ok) {
      return { status: 'complete', code: direct.code, diagnostics, sourceHash };
    }
    return syntaxDiagnostic(direct);
  }

  if (!structurallyUnfinished) {
    const direct = runTransform(source);
    if (direct.ok) {
      return { status: 'complete', code: direct.code, diagnostics, sourceHash };
    }
    if (final || looksInterior(direct, source)) {
      return syntaxDiagnostic(direct);
    }
    return { status: 'incomplete', code: null, diagnostics, sourceHash };
  }

  // 流式中间态放宽补全（写到哪长到哪）；终态不放宽，校验与报错口径不变。
  for (const candidate of completionCandidates(source, { relaxed: !final })) {
    const transformed = runTransform(candidate);
    if (transformed.ok) {
      return { status: 'partial', code: transformed.code, diagnostics, sourceHash };
    }
  }

  const direct = runTransform(source);
  if (direct.ok) {
    return { status: 'complete', code: direct.code, diagnostics, sourceHash };
  }

  if (looksInterior(direct, source)) {
    return syntaxDiagnostic(direct);
  }

  if (final) {
    if (/unterminated/i.test(direct.message)) {
      return syntaxDiagnostic(direct);
    }
    const tail = lastLineOf(source);
    diagnostics.push({
      blockId,
      phase: 'compile',
      errorType: 'incomplete',
      line: tail.line,
      column: tail.column,
      message: '代码未写完',
      snippet: lineText(source, tail.line),
      sourceHash,
    });
    return { status: 'error', code: null, diagnostics, sourceHash };
  }

  return { status: 'incomplete', code: null, diagnostics, sourceHash };
}

/** 按块持有编译结果与转译缓存；块销毁时 drop，缓存随之释放。 */
export class CompileCache {
  readonly transformCache = new TransformCache();
  private blocks = new Map<string, { key: string; outcome: CompileOutcome }>();

  compile(blockId: string, source: string, final = false): CompileOutcome {
    const key = `${final ? 'F' : 'S'}:${source}`;
    const hit = this.blocks.get(blockId);
    if (hit && hit.key === key) {
      return hit.outcome;
    }
    const outcome = compileSource(source, {
      blockId,
      final,
      cache: this.transformCache,
    });
    this.blocks.set(blockId, { key, outcome });
    return outcome;
  }

  drop(blockId: string): void {
    this.blocks.delete(blockId);
  }

  clear(): void {
    this.blocks.clear();
    this.transformCache.clear();
  }

  get size(): number {
    return this.blocks.size;
  }
}
