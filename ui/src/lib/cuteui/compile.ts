import { bannedApiDiagnostics } from './banned';
import { completionCandidates, scanSource } from './completion';
import { fnv1a } from './hash';
import { MAX_CUTEUI_SOURCE_CHARS } from './limits';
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
  if (/unterminated/i.test(error.message)) return false;
  return errorIndexFromError(error, source) < source.trimEnd().length - 1;
}

function lineText(source: string, line: number): string {
  const lines = source.split('\n');
  return (lines[line - 1] ?? '').slice(0, 120);
}

function snippetAt(source: string, line: number, column: number): string {
  return lineText(source, line).slice(Math.max(0, column - 1)).slice(0, 80);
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
  if (source.length > MAX_CUTEUI_SOURCE_CHARS) {
    diagnostics.push({
      blockId,
      phase: 'compile',
      errorType: 'limit',
      line: 1,
      column: 1,
      message: `单块源码超过 ${MAX_CUTEUI_SOURCE_CHARS} 字符上限`,
      snippet: source.slice(0, 80),
      sourceHash,
    });
    return { status: 'error', code: null, diagnostics, sourceHash };
  }

  const scan = scanSource(source);
  diagnostics.push(...bannedApiDiagnostics(scan, source, blockId, sourceHash));
  if (diagnostics.some((diagnostic) => diagnostic.errorType === 'banned-api')) {
    return { status: 'error', code: null, diagnostics, sourceHash };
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
      message: error.message,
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

  for (const candidate of completionCandidates(source)) {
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
