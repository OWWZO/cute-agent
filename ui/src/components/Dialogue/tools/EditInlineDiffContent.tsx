import { memo, useMemo } from "react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { Maximize2 } from "lucide-react";
import type { BundledLanguage } from "shiki";
import { useCodePreviewWrap } from "@/hooks/useCodePreviewWrap";
import { useIsDarkTheme } from "@/hooks/useIsDarkTheme";
import { DEFAULT_CODE_PREVIEW_SETTINGS } from "@/lib/codePreviewSettings";
import { resolveCodeLanguage } from "@/lib/filePreview/language";
import { getLightweightDiffLineParts, getPlainTextPatchPreview } from "@/lib/patchPreview";
import { LightweightDiffPreview } from "./LightweightDiffPreview";
import { renderTokenizedLine, useTokenizedCodeLines } from "./useTokenizedCodeLines";

type EditInlineDiffContentProps = {
  /** unified diff 文本（后端 `structuredPatch` 投影或 `buildEditDiffCode()` 产出） */
  patch: string;
  /** 目标文件路径，用于推断高亮语言 */
  path?: string;
  title?: string;
  /**
   * 工具仍在执行 / 参数仍在生成。
   *
   * 对齐 ZCode `message.tsx` 的 `enableSyntaxHighlighting={!renderStreaming}`：
   * 流式期间 `patch` 每帧都在变，而一次 tokenize 实测 ~116ms（30KB HTML）。
   * 不门禁的话每帧都是一次全量 TextMate 高亮，主线程被直接打满 ——
   * 表现就是「展开后整个前端卡住」。落定后 effect 会因 `streaming` 变化重跑一次。
   */
  streaming?: boolean;
  /** 传了就显示右上角「在右侧展开」按钮，点击打开完整 diff 面板 */
  onExpand?: () => void;
};

/**
 * Edit 卡展开体的内联 diff（对齐 ZCode `renderers/EditInlineDiffContent.tsx`）。
 *
 * 首帧只渲染纯文本 hunk，再在 effect 里异步补 shiki token —— 直接同步高亮会把
 * 展开动作卡住。这里刻意不复用 `@pierre/diffs`：内联场景要的是「一眼看清改了哪几行」，
 * 不是可交互的完整 diff 查看器，后者在消息流里会带来 Shadow DOM 与横向滚动条的额外成本。
 */
export const EditInlineDiffContent = memo(function EditInlineDiffContent({
  patch,
  path,
  title,
  streaming = false,
  onExpand,
}: EditInlineDiffContentProps) {
  const isDark = useIsDarkTheme();
  const [wrapLongLines] = useCodePreviewWrap();

  const { lines, lineNumbers } = useMemo(
    () => getPlainTextPatchPreview(patch),
    [patch]
  );
  // 高亮输入必须是「去掉协议前缀后的内容」，否则 shiki 会把 `+` / `-` 当成运算符着色。
  const highlightCode = useMemo(
    () => lines.map((line) => getLightweightDiffLineParts(line).content).join("\n"),
    [lines]
  );
  const language = useMemo(
    () => resolveCodeLanguage(path ?? title) as BundledLanguage,
    [path, title]
  );
  // dev 下的告警用来区分「预期的语言回退」与真正的实现 bug。
  const tokens = useTokenizedCodeLines(
    highlightCode,
    language,
    isDark,
    streaming,
    "EditInlineDiffContent"
  );

  return (
    <div className="cute-inline-diff-shell">
      {onExpand ? (
        <SimpleTooltip label="在右侧展开差异">
        <button
          type="button"
          className="cute-inline-diff-expand"
          aria-label="在右侧展开差异"
          onClick={(event) => {
            event.stopPropagation();
            onExpand();
          }}
        >
          <Maximize2 className="size-3.5" />
        </button>
        </SimpleTooltip>
      ) : null}
      <div className="cute-inline-diff" data-testid="edit-inline-diff">
        <LightweightDiffPreview
          lines={lines}
          lineNumbers={lineNumbers}
          showLineNumbers={DEFAULT_CODE_PREVIEW_SETTINGS.showLineNumbers}
          wrapLongLines={wrapLongLines}
          fontSizePx={DEFAULT_CODE_PREVIEW_SETTINGS.fontSizePx}
          animateRows
          renderLineContent={(parts, index) =>
            renderTokenizedLine(parts, tokens, index)
          }
        />
      </div>
    </div>
  );
});

EditInlineDiffContent.displayName = "EditInlineDiffContent";
