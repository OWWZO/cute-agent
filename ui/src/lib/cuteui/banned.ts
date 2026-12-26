import type { ScanState } from './completion';
import type { CompileDiagnostic } from './types';

const RENAME_HINTS: Record<string, string> = {
  history: '不要用浏览器全局名做变量名，可改名为 recent / records',
  location: '不要用浏览器全局名做变量名，可改名为 place / region',
  navigator: '不要用浏览器全局名做变量名，可改名为 browser / device',
};

export const BANNED_IDENTIFIERS: ReadonlySet<string> = new Set([
  // React 副作用 hook 不在迷你 hooks 里
  'useEffect',
  'useLayoutEffect',
  'useInsertionEffect',
  // 网络
  'fetch',
  'XMLHttpRequest',
  'WebSocket',
  'EventSource',
  // 定时器
  'setTimeout',
  'setInterval',
  'setImmediate',
  'clearTimeout',
  'clearInterval',
  'requestAnimationFrame',
  'cancelAnimationFrame',
  // DOM / 宿主全局
  'window',
  'document',
  'globalThis',
  'localStorage',
  'sessionStorage',
  'indexedDB',
  'navigator',
  'location',
  'history',
  'Worker',
  'importScripts',
  // 动态执行 / 模块加载
  'eval',
  'Function',
  'require',
  'import',
]);

function lineColumnAt(source: string, index: number): { line: number; column: number } {
  let line = 1;
  let column = 1;
  for (let i = 0; i < index && i < source.length; i++) {
    if (source[i] === '\n') {
      line++;
      column = 1;
    } else {
      column++;
    }
  }
  return { line, column };
}

/**
 * 禁用 API 诊断：直接复用结构扫描时收集到的标识符，
 * 字符串/注释/JSX 文本里的同名文字不会误报，也不再额外 parse 一遍语法树。
 */
export function bannedApiDiagnostics(
  scan: ScanState,
  source: string,
  blockId: string | undefined,
  sourceHash: string,
): CompileDiagnostic[] {
  const hits: Array<{ name: string; index: number }> = [];
  const seen = new Set<string>();

  for (const identifier of scan.identifiers) {
    if (
      BANNED_IDENTIFIERS.has(identifier.name) &&
      !seen.has(`${identifier.name}@${identifier.index}`)
    ) {
      seen.add(`${identifier.name}@${identifier.index}`);
      hits.push(identifier);
    }
  }
  hits.sort((a, b) => a.index - b.index);
  return hits.map((hit) => {
    const { line, column } = lineColumnAt(source, hit.index);
    const hint = RENAME_HINTS[hit.name];
    return {
      blockId,
      phase: 'compile' as const,
      errorType: 'banned-api' as const,
      line,
      column,
      message: `禁用 API: ${hit.name}${hint ? `（${hint}）` : ''}`,
      snippet: source.slice(hit.index, hit.index + 60).split('\n')[0],
      sourceHash,
    };
  });
}
