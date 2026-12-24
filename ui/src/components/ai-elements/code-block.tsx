import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ComponentProps,
  type HTMLAttributes,
  type ReactNode,
} from "react";
import { WrapTextIcon } from "lucide-react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import {
  COPY_FEEDBACK_MS,
  CopyFeedbackIcon,
} from "@/components/CopyFeedbackIcon";
import type { ThemedToken } from "shiki";
import { Button } from "@/components/ui/button";
import { useIsDarkTheme } from "@/hooks/useIsDarkTheme";
import { cn } from "@/lib/utils";
import {
  peekTokenizedCode,
  shouldUseSyntaxHighlighting,
  tokenStyle,
  tokenizeCode,
} from "@/lib/shikiTokens";
import { copyToClipboard } from "@/utils";

type CodeBlockContextValue = {
  code: string;
  wrapLongLines: boolean;
  toggleWrapLongLines: () => void;
};

const CodeBlockContext = createContext<CodeBlockContextValue>({
  code: "",
  wrapLongLines: false,
  toggleWrapLongLines: () => {},
});

export type CodeBlockProps = HTMLAttributes<HTMLDivElement> & {
  code: string;
  language: string;
  enableSyntaxHighlighting?: boolean;
  wrapLongLines?: boolean;
  fontSizePx?: number;
  contentClassName?: string;
  children?: ReactNode;
};

export const CodeBlockContainer = ({
  className,
  language,
  style,
  ...props
}: HTMLAttributes<HTMLDivElement> & { language: string }) => (
  <div
    className={cn(
      "group relative w-full overflow-hidden rounded-xl bg-background text-foreground",
      className
    )}
    data-language={language}
    style={{
      containIntrinsicSize: "auto 200px",
      contentVisibility: "auto",
      ...style,
    }}
    {...props}
  />
);

export const CodeBlockHeader = ({
  children,
  className,
  ...props
}: HTMLAttributes<HTMLDivElement>) => (
  <div
    className={cn(
      "flex items-center justify-between gap-3 px-3 py-2 text-ui-base text-muted-foreground",
      className
    )}
    {...props}
  >
    {children}
  </div>
);

export const CodeBlockTitle = ({
  children,
  className,
  ...props
}: HTMLAttributes<HTMLDivElement>) => (
  <div className={cn("flex items-center gap-2", className)} {...props}>
    {children}
  </div>
);

export const CodeBlockActions = ({
  children,
  className,
  ...props
}: HTMLAttributes<HTMLDivElement>) => (
  <div className={cn("-my-1 -mr-1 flex items-center gap-1", className)} {...props}>
    {children}
  </div>
);

type TokenizedState = {
  code: string;
  language: string;
  dark: boolean;
  lines: ThemedToken[][];
};

/**
 * 代码正文渲染。
 *
 * 首帧永远渲染完整纯文本（与高亮后的行高、字号、换行完全一致），
 * shiki token 只做原地着色，不再经过懒加载 Suspense / Shadow DOM 的
 * “空白 → 高亮”切换，避免展开工具卡时闪一下。
 */
function CodeBlockBody({
  code,
  language,
  enableSyntaxHighlighting,
  wrapLongLines,
  fontSizePx,
}: {
  code: string;
  language: string;
  enableSyntaxHighlighting: boolean;
  wrapLongLines: boolean;
  fontSizePx: number;
}) {
  const isDark = useIsDarkTheme();
  const shouldHighlight =
    enableSyntaxHighlighting && shouldUseSyntaxHighlighting(language);
  const [tokenized, setTokenized] = useState<TokenizedState | null>(() => {
    if (!shouldHighlight) return null;
    const cached = peekTokenizedCode(code, language, isDark);
    return cached
      ? { code, language, dark: isDark, lines: cached.tokens }
      : null;
  });

  useEffect(() => {
    if (!shouldHighlight) {
      setTokenized(null);
      return;
    }
    const cached = peekTokenizedCode(code, language, isDark);
    if (cached) {
      setTokenized({ code, language, dark: isDark, lines: cached.tokens });
      return;
    }
    let alive = true;
    tokenizeCode(code, language, isDark)
      .then((result) => {
        if (alive) {
          setTokenized({ code, language, dark: isDark, lines: result.tokens });
        }
      })
      .catch(() => {
        if (alive) setTokenized(null);
      });
    return () => {
      alive = false;
    };
  }, [code, language, isDark, shouldHighlight]);

  const lines =
    shouldHighlight &&
    tokenized &&
    tokenized.code === code &&
    tokenized.language === language &&
    tokenized.dark === isDark
      ? tokenized.lines
      : null;

  return (
    <pre
      className={cn(
        "m-0 px-1 py-0.5 font-mono text-foreground",
        wrapLongLines ? "whitespace-pre-wrap break-words" : "whitespace-pre"
      )}
      style={{ fontSize: fontSizePx, lineHeight: 1.55 }}
      data-testid="code-block-body"
    >
      <code className="font-[inherit]">
        {lines
          ? lines.map((line, lineIndex) => (
              <span key={lineIndex}>
                {line.map((token, tokenIndex) => (
                  <span key={tokenIndex} style={tokenStyle(token)}>
                    {token.content}
                  </span>
                ))}
                {lineIndex < lines.length - 1 ? "\n" : null}
              </span>
            ))
          : code}
      </code>
    </pre>
  );
}

export const CodeBlock = ({
  code,
  language,
  enableSyntaxHighlighting = true,
  wrapLongLines = false,
  fontSizePx = 14,
  className,
  children,
  contentClassName,
  style,
  ...props
}: CodeBlockProps) => {
  const [isWrapped, setIsWrapped] = useState(wrapLongLines);

  useEffect(() => {
    setIsWrapped(wrapLongLines);
  }, [wrapLongLines]);

  const toggleWrapLongLines = useCallback(() => {
    setIsWrapped((current) => !current);
  }, []);

  const contextValue = useMemo(
    () => ({ code, wrapLongLines: isWrapped, toggleWrapLongLines }),
    [code, isWrapped, toggleWrapLongLines]
  );

  return (
    <CodeBlockContext.Provider value={contextValue}>
      <CodeBlockContainer className={className} language={language} style={style} {...props}>
        {children}
        <div className={cn("p-2 pt-0 pb-3", contentClassName)}>
          <CodeBlockBody
            code={code}
            language={language}
            enableSyntaxHighlighting={enableSyntaxHighlighting}
            wrapLongLines={isWrapped}
            fontSizePx={fontSizePx}
          />
        </div>
      </CodeBlockContainer>
    </CodeBlockContext.Provider>
  );
};

export type CodeBlockWrapButtonProps = ComponentProps<typeof Button>;

export const CodeBlockWrapButton = ({
  "aria-label": ariaLabel,
  children,
  className,
  onClick,
  title,
  ...props
}: CodeBlockWrapButtonProps) => {
  const { toggleWrapLongLines, wrapLongLines } = useContext(CodeBlockContext);
  const label = ariaLabel ?? title ?? "自动换行";

  return (
    <SimpleTooltip label={title ?? label}>
    <Button
      aria-label={label}
      aria-pressed={wrapLongLines}
      className={cn("shrink-0", wrapLongLines && "bg-muted", className)}
      onClick={(event) => {
        onClick?.(event);
        if (!event.defaultPrevented) {
          toggleWrapLongLines();
        }
      }}
      size="icon-sm"
      type="button"
      variant="ghost"
      {...props}
    >
      {children ?? <WrapTextIcon className="size-3.5" />}
    </Button>
    </SimpleTooltip>
  );
};

export type CodeBlockCopyButtonProps = ComponentProps<typeof Button> & {
  onCopy?: () => void;
  onError?: (error: Error) => void;
  timeout?: number;
};

export const CodeBlockCopyButton = ({
  "aria-label": ariaLabel,
  onCopy,
  onError,
  title,
  timeout = COPY_FEEDBACK_MS,
  children,
  className,
  onClick,
  ...props
}: CodeBlockCopyButtonProps) => {
  const [isCopied, setIsCopied] = useState(false);
  const timeoutRef = useRef<number>(0);
  const { code } = useContext(CodeBlockContext);
  const label = ariaLabel ?? title ?? "复制结果";

  const copyCode = useCallback(async () => {
    const ok = await copyToClipboard(code);
    if (!ok) {
      onError?.(new Error("Clipboard API not available"));
      return;
    }
    setIsCopied(true);
    onCopy?.();
    timeoutRef.current = window.setTimeout(() => setIsCopied(false), timeout);
  }, [code, onCopy, onError, timeout]);

  useEffect(
    () => () => {
      window.clearTimeout(timeoutRef.current);
    },
    []
  );


  return (
    <SimpleTooltip label={title ?? label}>
    <Button
      aria-label={label}
      className={cn("shrink-0", className)}
      onClick={(event) => {
        onClick?.(event);
        if (!event.defaultPrevented) {
          void copyCode();
        }
      }}
      size="icon-sm"
      type="button"
      variant="ghost"
      {...props}
    >
      {children ?? <CopyFeedbackIcon copied={isCopied} className="size-3.5" />}
    </Button>
    </SimpleTooltip>
  );
};
