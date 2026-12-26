import { transform, type Options } from 'sucrase';
import { fnv1a } from './hash';

export type TransformResult =
  | { ok: true; code: string }
  | { ok: false; message: string; line: number; column: number };

const SUCRASE_OPTIONS: Options = {
  transforms: ['jsx'],
  jsxRuntime: 'classic',
  jsxPragma: 'globalThis.h',
  jsxFragmentPragma: 'globalThis.Fragment',
  production: true,
  filePath: 'cute-ui.jsx',
};

function parseSucraseError(error: unknown): { message: string; line: number; column: number } {
  const raw = error instanceof Error ? error.message : String(error);
  const firstLine = (raw.split('\n')[0] ?? raw).replace(/^Error transforming [^:]+:\s*/, '');
  const match = /\((\d+):(\d+)\)\s*$/.exec(firstLine);
  if (match) {
    return {
      message: firstLine.replace(/\s*\(\d+:\d+\)\s*$/, ''),
      line: Number(match[1]),
      column: Number(match[2]),
    };
  }
  return { message: firstLine, line: 1, column: 1 };
}

/** 把 JSX 函数体转成 h(...) / Fragment 调用；失败即语法错误。 */
export function tryTransform(source: string): TransformResult {
  try {
    const result = transform(source, SUCRASE_OPTIONS);
    return { ok: true, code: result.code };
  } catch (error) {
    return { ok: false, ...parseSucraseError(error) };
  }
}

/**
 * 转译结果缓存：键是「补全后的源码」hash。
 * 流式生成时模型还在一个未闭合元素里继续写，补全出来的源码不变 → 直接命中，不再调用 Sucrase。
 */
export class TransformCache {
  transforms = 0;
  private entries = new Map<string, { source: string; result: TransformResult }>();

  constructor(private readonly limit = 256) {}

  get(source: string): TransformResult {
    const key = fnv1a(source);
    const hit = this.entries.get(key);
    if (hit && hit.source === source) {
      return hit.result;
    }
    const result = tryTransform(source);
    this.transforms++;
    this.entries.set(key, { source, result });
    if (this.entries.size > this.limit) {
      const oldestKey = this.entries.keys().next().value;
      if (oldestKey !== undefined) {
        this.entries.delete(oldestKey);
      }
    }
    return result;
  }

  clear(): void {
    this.entries.clear();
  }
}
