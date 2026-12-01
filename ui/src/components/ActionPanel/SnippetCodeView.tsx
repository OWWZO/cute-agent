import { memo, useMemo } from "react";
import type { BundledLanguage } from "shiki";
import { useCodePreviewWrap } from "@/hooks/useCodePreviewWrap";
import { useIsDarkTheme } from "@/hooks/useIsDarkTheme";
import { DEFAULT_CODE_PREVIEW_SETTINGS } from "@/lib/codePreviewSettings";
import { resolveCodeLanguage } from "@/lib/filePreview/language";
import type { CodeSnippetTone } from "@/lib/codeViewerSource";
import { LightweightDiffPreview } from "../Dialogue/tools/LightweightDiffPreview";
import {
  renderTokenizedLine,
  useTokenizedCodeLines,
} from "../Dialogue/tools/useTokenizedCodeLines";

type SnippetCodeViewProps = {
  content: string;
  path?: string;
  startLine?: number;
  tone: CodeSnippetTone;
  streaming?: boolean;
};

/**
 * 右侧工作区的片段预览：沿用内联面板的行级着色（write 绿色 / read 蓝色），
 * 让「点展开」看到的内容与卡片内联展示一致，而不是变成一份看不出增删的纯文本。
 */
export const SnippetCodeView = memo(function SnippetCodeView({
  content,
  path,
  startLine = 1,
  tone,
  streaming = false,
}: SnippetCodeViewProps) {
  const isDark = useIsDarkTheme();
  const [wrapLongLines] = useCodePreviewWrap();

  const code = useMemo(
    () => content.replace(/\r\n/g, "\n").replace(/\n$/, ""),
    [content]
  );
  const language = useMemo(
    () => resolveCodeLanguage(path) as BundledLanguage,
    [path]
  );
  // 与内联渲染同一套协议：added 用 `+` 前缀，read 用空格前缀（无增删语义）。
  const lines = useMemo(
    () =>
      code
        .split("\n")
        .map((line) => (tone === "added" ? `+${line}` : ` ${line}`)),
    [code, tone]
  );
  const tokens = useTokenizedCodeLines(code, language, isDark, streaming);

  return (
    <div className="h-full w-full overflow-auto bg-[var(--chat-surface)]">
      <LightweightDiffPreview
        lines={lines}
        firstLineNumber={startLine}
        showLineNumbers={DEFAULT_CODE_PREVIEW_SETTINGS.showLineNumbers}
        wrapLongLines={wrapLongLines}
        fontSizePx={DEFAULT_CODE_PREVIEW_SETTINGS.fontSizePx}
        className={tone === "read" ? "is-read" : undefined}
        renderLineContent={(parts, index) =>
          renderTokenizedLine(parts, tokens, index)
        }
      />
    </div>
  );
});

SnippetCodeView.displayName = "SnippetCodeView";

export default SnippetCodeView;
