import type { Options } from "react-markdown";

export interface MathPlugins {
  remarkPlugins: NonNullable<Options["remarkPlugins"]>;
  rehypePlugins: NonNullable<Options["rehypePlugins"]>;
}

let mathPluginsPromise: Promise<MathPlugins> | undefined;

/**
 * 按需加载数学公式支持（remark-math + rehype-katex + katex 样式）。
 *
 * katex 及样式体积可观，绝大多数 markdown 里没有公式，所以只在
 * `containsMath()` 命中时才真正拉取这个 chunk。
 */
export function loadMathPlugins(): Promise<MathPlugins> {
  return (mathPluginsPromise ??= import("./katexPlugins").then(
    (module) => module.mathPlugins,
    (error: unknown) => {
      // 失败的 chunk 不缓存，否则重试永远拿到同一个 rejection。
      mathPluginsPromise = undefined;
      throw error;
    }
  ));
}

/**
 * 粗判文本里是否可能出现数学公式，用于决定要不要加载 katex。
 *
 * 这里只做「值不值得加载」的预筛，真正的语法判定交给 remark-math。
 * 允许误判为 true（多加载一个 chunk），但不允许漏判导致公式不渲染。
 *
 * 注意 `$100 到 $200` 这类金额写法：remark-math 要求收尾 `$` 前不能是空白，
 * 因此不会被当成公式，这里也就无需特意排除。
 */
export function containsMath(content: string): boolean {
  if (!content || !content.includes("$")) return false;
  // 块级 $$...$$
  if (/\$\$[\s\S]+?\$\$/.test(content)) return true;
  // 行内 $...$：开头不能是空白，结尾不能是空白
  return /(^|[^\\$])\$(?!\s)[^$\n]*?[^\s$]\$(?!\$)/.test(content);
}

/**
 * 流式增量版 containsMath：内容只在尾部增长时不重扫全文。
 *
 * - 上一帧已确认有公式且新内容以它为前缀 → 仍有公式，零扫描；
 * - 上一帧全文没有 `$` → 公式只能出现在新增尾部，只扫尾部；
 * - 上一帧有未配对的 `$`（金额/半截公式）→ 公式可能跨帧配对，退回全扫，
 *   这种情况少且全扫结果与 containsMath 完全一致，不漏判。
 */
export function containsMathIncremental(
  previous: { content: string; hasMath: boolean } | null,
  content: string
): boolean {
  if (
    previous &&
    content.length >= previous.content.length &&
    content.startsWith(previous.content)
  ) {
    if (previous.hasMath) {
      return true;
    }
    if (!previous.content.includes("$")) {
      return containsMath(content.slice(previous.content.length));
    }
  }
  return containsMath(content);
}
