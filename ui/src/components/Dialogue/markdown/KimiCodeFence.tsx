import {
  memo,
  useCallback,
  useEffect,
  useState,
  type ReactNode,
} from "react";
import { WrapText } from "lucide-react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import {
  COPY_FEEDBACK_MS,
  CopyFeedbackIcon,
} from "@/components/CopyFeedbackIcon";
import { useCodePreviewWrap } from "@/hooks/useCodePreviewWrap";
import { cn } from "@/lib/utils";
import type { ThemedToken } from "shiki";
import { tokenizeCode, tokenStyle } from "@/lib/shikiTokens";
import { shouldTokenizeCode } from "./codeHighlightPolicy";
import { copyToClipboard } from "@/utils";
import { useIsDarkTheme } from "@/hooks/useIsDarkTheme";

type DiffRow = {
  type: "add" | "del" | "hunk" | "ctx";
  sign: string;
  text: string;
};

export function parseDiffLines(code: string): DiffRow[] {
  return code.split("\n").map((line) => {
    if (line.startsWith("@@")) return { type: "hunk", sign: "", text: line };
    if (/^\+(?!\+\+)/.test(line))
      return { type: "add", sign: "+", text: line.slice(1) };
    if (/^-(?!--)/.test(line))
      return { type: "del", sign: "-", text: line.slice(1) };
    if (line.startsWith(" "))
      return { type: "ctx", sign: "", text: line.slice(1) };
    return { type: "ctx", sign: "", text: line };
  });
}

function FenceChrome({
  lang,
  code,
  children,
  className,
}: {
  lang: string;
  code: string;
  children: ReactNode;
  className?: string;
}) {
  const [copied, setCopied] = useState(false);
  const [wrap, , toggleWrap] = useCodePreviewWrap();

  const onCopy = useCallback(async () => {
    const ok = await copyToClipboard(code);
    if (!ok) return;
    setCopied(true);
    window.setTimeout(() => setCopied(false), COPY_FEEDBACK_MS);
  }, [code]);

  return (
    <div
      className={cn("cute-code-fence", className)}
      data-wrap={wrap ? "true" : "false"}
    >
      <div className="cute-code-fence-bar">
        <span className="cute-code-fence-lang">{lang}</span>
        <SimpleTooltip label={wrap ? "自动换行：已开启" : "自动换行：已关闭"}>
          <button
            type="button"
            className="cute-code-fence-wrap"
            aria-label="自动换行"
            aria-pressed={wrap}
            onClick={toggleWrap}
          >
            <WrapText className="size-3.5" />
          </button>
        </SimpleTooltip>
        <button
          type="button"
          className="cute-code-fence-copy"
          aria-label="Copy code"
          onClick={onCopy}
        >
          <CopyFeedbackIcon copied={copied} className="size-3.5" />
        </button>
      </div>
      {children}
    </div>
  );
}

export const DiffCodeFence = memo(function DiffCodeFence({
  code,
  streaming = false,
}: {
  code: string;
  /** 流式进行中：跳过整段 diff 解析与逐行 DOM，落定后再一次性解析。 */
  streaming?: boolean;
}) {
  const rows = streaming ? null : parseDiffLines(code);
  return (
    <FenceChrome lang="diff" code={code} className="cute-diff-wrap">
      {rows ? (
        <pre className="cute-diff-pre">
          <code>
            {rows.map((ln, j) => (
              <span
                key={j}
                className={cn("cute-diff-line", `cute-diff-${ln.type}`)}
              >
                {ln.type !== "hunk" ? (
                  <span className="cute-diff-sign">{ln.sign}</span>
                ) : null}
                <span className="cute-diff-text">{ln.text}</span>
              </span>
            ))}
          </code>
        </pre>
      ) : (
        <pre className="cute-code-fence-fallback">
          <code>{code}</code>
        </pre>
      )}
    </FenceChrome>
  );
});

export const KimiCodeFence = memo(function KimiCodeFence({
  code,
  language,
  streaming = false,
}: {
  code: string;
  /** 未知语言由 `tokenizeCode` 回退到纯文本，这里不做类型收窄。 */
  language?: string;
  /**
   * 流式进行中：**跳过 shiki 高亮**，直接渲染纯文本。
   *
   * 对齐 ZCode（`message.tsx` 的 `enableSyntaxHighlighting={!renderStreaming}`）：
   * 流式时 `code` 每帧都在变，tokenize 是异步的，会和消息流更新叠加 ——
   * 既浪费 CPU（每个 token 重跑一遍 TextMate 语法），又容易在高频更新下产生抖动。
   * 消息落定后 `streaming` 转 false，再一次性高亮。
   */
  streaming?: boolean;
}) {
  const [lines, setLines] = useState<ThemedToken[][] | null>(null);
  const lang = language || "text";

  const isDark = useIsDarkTheme();
  useEffect(() => {
    let alive = true;
    // 流式期间不做高亮：等落定后 effect 会因 streaming 变化重新执行。
    if (!shouldTokenizeCode(code, streaming)) {
      setLines(null);
      return () => {
        alive = false;
      };
    }
    const preferDark = isDark;
    tokenizeCode(code, lang, preferDark)
      .then((tokenized) => {
        if (alive) setLines(tokenized.tokens);
      })
      .catch(() => {
        if (alive) setLines(null);
      });
    return () => {
      alive = false;
    };
  }, [code, lang, streaming, isDark]);

  return (
    <FenceChrome lang={String(language || "text")} code={code}>
      {lines ? (
        <pre className="cute-code-fence-body">
          <code>
            {lines.map((line, lineIdx) => (
              <span key={lineIdx} className="cute-code-line">
                {line.map((token, tokenIdx) => (
                  <span key={tokenIdx} style={tokenStyle(token)}>
                    {token.content}
                  </span>
                ))}
                {lineIdx < lines.length - 1 ? "\n" : null}
              </span>
            ))}
          </code>
        </pre>
      ) : (
        <pre className="cute-code-fence-fallback">
          <code>{code}</code>
        </pre>
      )}
    </FenceChrome>
  );
});
