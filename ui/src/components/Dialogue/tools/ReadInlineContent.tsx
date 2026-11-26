import { memo, useEffect, useMemo, useState } from "react";
import { Maximize2 } from "lucide-react";
import type { BundledLanguage, ThemedToken } from "shiki";
import { useCodePreviewWrap } from "@/hooks/useCodePreviewWrap";
import { useIsDarkTheme } from "@/hooks/useIsDarkTheme";
import { DEFAULT_CODE_PREVIEW_SETTINGS } from "@/lib/codePreviewSettings";
import { resolveCodeLanguage } from "@/lib/filePreview/language";
import { tokenStyle, tokenizeCode } from "@/lib/shikiTokens";
import { shouldTokenizeCode } from "../markdown/codeHighlightPolicy";
import { LightweightDiffPreview } from "./LightweightDiffPreview";

/** 与内联 diff 同一条阈值：超过就不高亮，避免展开时卡住主线程。 */
const MAX_HIGHLIGHT_CHARS = 120_000;

type ReadInlineContentProps = {
  /** read 结果里的正文（后端已按 start_line / line_count 截好） */
  content: string;
  /** 目标文件路径，用于推断高亮语言 */
  path?: string;
  /** 片段起始行号（1 基），直接作为 gutter 的第一行 */
  startLine?: number;
  streaming?: boolean;
  /** 传了就显示右上角「在右侧展开」按钮 */
  onExpand?: () => void;
};

/**
 * Read 卡展开体的行片段预览。
 *
 * 复用 `LightweightDiffPreview` 的骨架（行号 gutter + 等宽排版 + 横向滚动），
 * 但**不带任何增删语义**：read 的每一行都是普通上下文行。
 * 行号用真实起始行，用户能对着右侧整文件预览核对位置。
 */
export const ReadInlineContent = memo(function ReadInlineContent({
  content,
  path,
  startLine = 1,
  streaming = false,
  onExpand,
}: ReadInlineContentProps) {
  const isDark = useIsDarkTheme();
  const [wrapLongLines] = useCodePreviewWrap();
  const [tokens, setTokens] = useState<ThemedToken[][] | null>(null);

  const code = useMemo(() => content.replace(/\r\n/g, "\n").replace(/\n$/, ""), [content]);
  const language = useMemo(
    () => resolveCodeLanguage(path) as BundledLanguage,
    [path]
  );

  useEffect(() => {
    let alive = true;
    setTokens(null);

    if (!shouldTokenizeCode(code, streaming) || code.length > MAX_HIGHLIGHT_CHARS) {
      return () => {
        alive = false;
      };
    }

    tokenizeCode(code, language, isDark)
      .then((tokenized) => {
        if (alive) setTokens(tokenized.tokens);
      })
      .catch(() => {
        if (alive) setTokens(null);
      });

    return () => {
      alive = false;
    };
  }, [code, language, isDark, streaming]);

  return (
    <div className="kimi-inline-diff-shell">
      {onExpand ? (
        <button
          type="button"
          className="kimi-inline-diff-expand"
          title="在右侧展开这段内容"
          aria-label="在右侧展开这段内容"
          onClick={(event) => {
            event.stopPropagation();
            onExpand();
          }}
        >
          <Maximize2 className="size-3.5" />
        </button>
      ) : null}
      <div className="kimi-inline-diff" data-testid="read-inline-content">
        <LightweightDiffPreview
          // 每一行都当上下文行处理：补一个空格前缀即「无增删」的 diff 行。
          lines={code.split("\n").map((line) => ` ${line}`)}
          firstLineNumber={startLine}
          showLineNumbers={DEFAULT_CODE_PREVIEW_SETTINGS.showLineNumbers}
          wrapLongLines={wrapLongLines}
          fontSizePx={DEFAULT_CODE_PREVIEW_SETTINGS.fontSizePx}
          className="is-read"
          renderLineContent={(parts, index) => {
            const lineTokens = tokens?.[index];
            if (!lineTokens || lineTokens.length === 0) {
              return parts.content || " ";
            }
            return lineTokens.map((token, tokenIndex) => (
              <span key={tokenIndex} style={tokenStyle(token)}>
                {token.content}
              </span>
            ));
          }}
        />
      </div>
    </div>
  );
});

ReadInlineContent.displayName = "ReadInlineContent";
