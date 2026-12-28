import { useEffect, useState, type ReactNode } from "react";
import type { BundledLanguage, ThemedToken } from "shiki";
import type { LightweightDiffLineParts } from "@/lib/patchPreview";
import { tokenStyle, tokenizeCode } from "@/lib/shikiTokens";
import { shouldTokenizeCode } from "../markdown/codeHighlightPolicy";

/** 超过这个字符数就放弃语法高亮：展开动作不值得为它阻塞主线程。 */
export const MAX_HIGHLIGHT_CHARS = 120_000;

/**
 * 代码预览的异步 shiki 高亮。
 *
 * Read 片段、Edit 内联 diff、右侧 Snippet 三处原本各写了一份相同的
 * effect（流式门禁 + 体积上限 + alive 清理），任何一处改阈值都会漂移。
 */
export function useTokenizedCodeLines(
  code: string,
  language: BundledLanguage,
  isDark: boolean,
  streaming: boolean,
  warnLabel?: string
): ThemedToken[][] | null {
  const [tokens, setTokens] = useState<ThemedToken[][] | null>(null);

  useEffect(() => {
    let alive = true;
    setTokens(null);

    if (
      !shouldTokenizeCode(code, streaming) ||
      code.length > MAX_HIGHLIGHT_CHARS
    ) {
      return () => {
        alive = false;
      };
    }

    // 高亮延到空闲再跑：展开当帧先让高度过渡与首屏行渲染占主线程，
    // shiki 全量 tokenize（17KB 约百毫秒量级）不与展开动画抢帧。
    let idleId: number | undefined;
    let timer: number | undefined;
    const run = () => {
      tokenizeCode(code, language, isDark)
        .then((tokenized) => {
          if (alive) setTokens(tokenized.tokens);
        })
        .catch((error) => {
          // 语言不可用 / shiki 加载失败都只是丢掉高亮，纯文本仍然完整可读。
          if (import.meta.env.DEV && warnLabel) {
            console.warn(`[${warnLabel}] 语法高亮失败，已回退纯文本`, error);
          }
          if (alive) setTokens(null);
        });
    };
    if (typeof window.requestIdleCallback === "function") {
      idleId = window.requestIdleCallback(run, { timeout: 400 });
    } else {
      timer = window.setTimeout(run, 180);
    }

    return () => {
      alive = false;
      if (idleId !== undefined) window.cancelIdleCallback(idleId);
      if (timer !== undefined) window.clearTimeout(timer);
    };
  }, [code, language, isDark, streaming, warnLabel]);

  return tokens;
}

/** 渲染一行高亮 token；没有 token 时回退纯文本。 */
export function renderTokenizedLine(
  parts: LightweightDiffLineParts,
  tokens: ThemedToken[][] | null,
  index: number
): ReactNode {
  const lineTokens = tokens?.[index];
  if (!lineTokens || lineTokens.length === 0) {
    return parts.content || " ";
  }
  return lineTokens.map((token, tokenIndex) => (
    <span key={tokenIndex} style={tokenStyle(token)}>
      {token.content}
    </span>
  ));
}
