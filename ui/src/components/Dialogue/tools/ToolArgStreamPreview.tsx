import { useEffect, useLayoutEffect, useMemo, useRef } from "react";
import { useStreamingText } from "@/hooks/useStreamingText";
import { cn } from "@/lib/utils";
import { StreamingCursor } from "@/components/StreamingCursor";
import {
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";
import { resolveToolStreamTailWindow } from "./toolStreamPreview";

// SSR / 单测静态渲染时 useLayoutEffect 会告警，退回 useEffect（与 AgentDetailPanel 同口径）。
const useIsomorphicLayoutEffect =
  typeof window === "undefined" ? useEffect : useLayoutEffect;

type ToolArgStreamPreviewProps = {
  /** 预览正文：解码后的 content，或解码不出时的累计入参（可能尚未形成合法 JSON） */
  text: string;
  label?: string;
  streaming?: boolean;
  /** 后端为展示安全截断了参数，完整 JSON 不在前端可用 */
  truncated?: boolean;
  className?: string;
  /** 像终答一样占满可见区，不塞在折叠卡深处 */
  prominent?: boolean;
  /**
   * 终态是否把完整 JSON 美化排版。解码后的正文传 false：
   * 正文恰好是 JSON 文本时不许被当参数重排，写什么就显示什么。
   */
  formatJson?: boolean;
};

/** 距底部小于这个距离就继续跟随；用户手动上翻后不再抢滚动。 */
const AUTO_SCROLL_BOTTOM_THRESHOLD_PX = 160;

export function formatCompletedToolArguments(text: string): string {
  if (!text) {
    return text;
  }
  try {
    return JSON.stringify(JSON.parse(text), null, 2);
  } catch {
    return text;
  }
}
/**
 * 工具入参流式展示：与终答同款 useStreamingText 逐字追赶 + 闪烁光标。
 * 只渲染尾部窗口（最后 200 行）：长文件展开时 DOM 不随行数膨胀，
 * 被省略的前部行数在预览上方明示，不假装全文都在。
 */
export function ToolArgStreamPreview({
  text,
  label = "Arguments",
  streaming = true,
  truncated = false,
  className,
  prominent = true,
  formatJson = true,
}: ToolArgStreamPreviewProps) {
  const scrollerRef = useRef<HTMLPreElement | null>(null);
  // 首帧已有的行逐条入场；流式中新到的行立即出现（只淡入不延迟），
  // 否则新行要等 stagger 延迟才可见，追赶感会被动画拖住。
  const initialLineCountRef = useRef<number | null>(null);
  const autoScrollFrameRef = useRef(0);
  // 用户是否贴着底部：贴底才跟随新行，上翻阅读时窗口滑动要补偿 scrollTop 不跳。
  const nearBottomRef = useRef(true);
  const previousOmittedRef = useRef(0);
  const displayed = useStreamingText(text || "", streaming);
  const visibleText = useMemo(() => {
    if (streaming || !text || !formatJson) {
      return text;
    }
    return formatCompletedToolArguments(text);
  }, [formatJson, streaming, text]);
  const tailWindow = useMemo(
    () => resolveToolStreamTailWindow(streaming ? displayed : visibleText),
    [displayed, streaming, visibleText]
  );
  if (initialLineCountRef.current === null) {
    initialLineCountRef.current = tailWindow.lines.length;
  }
  // 流式期间 displayed 每秒变几十次；同步读写 scroll 属性会强制布局回流，
  // 用 rAF 合并到每帧最多一次。
  useEffect(() => {
    if (!streaming) {
      return;
    }
    cancelAnimationFrame(autoScrollFrameRef.current);
    autoScrollFrameRef.current = requestAnimationFrame(() => {
      const el = scrollerRef.current;
      if (!el) {
        return;
      }
      const distance = el.scrollHeight - el.scrollTop - el.clientHeight;
      if (distance < AUTO_SCROLL_BOTTOM_THRESHOLD_PX) {
        el.scrollTop = el.scrollHeight;
      }
    });
    return () => cancelAnimationFrame(autoScrollFrameRef.current);
  }, [displayed, streaming]);

  // 尾部窗口滑动时顶部行被摘掉：用户上翻阅读中则按摘掉的行高回补 scrollTop，
  // 眼前内容不跳（长行折行时行高只是近似，贴底跟随走上面的 rAF 分支不受影响）。
  const omittedLineCount = tailWindow.omittedLineCount;
  useIsomorphicLayoutEffect(() => {
    const delta = omittedLineCount - previousOmittedRef.current;
    previousOmittedRef.current = omittedLineCount;
    const el = scrollerRef.current;
    if (delta <= 0 || !el || nearBottomRef.current) {
      return;
    }
    const lineHeight = Number.parseFloat(
      window.getComputedStyle(el).lineHeight
    );
    if (Number.isFinite(lineHeight) && lineHeight > 0) {
      el.scrollTop = Math.max(0, el.scrollTop - delta * lineHeight);
    }
  }, [omittedLineCount]);

  if (!displayed && !text && !streaming && !truncated) {
    return null;
  }
  return (
    <div
      className={cn(
        "cute-tool-stream-preview",
        prominent && "is-prominent",
        className
      )}
      data-testid="tool-arg-stream-preview"
    >
      {label ? (
        <div className="cute-tool-stream-preview-label">
          {label}
          {streaming ? (
            <span className="cute-tool-stream-preview-pulse" aria-hidden>
              ●
            </span>
          ) : null}
          {omittedLineCount > 0 ? (
            <span
              className="cute-tool-stream-preview-omitted"
              data-testid="tool-arg-stream-omitted"
            >
              已省略前 {omittedLineCount} 行，仅显示最后{" "}
              {tailWindow.lines.length} 行
            </span>
          ) : null}
        </div>
      ) : null}
      <pre
        ref={scrollerRef}
        className="cute-tool-stream-preview-body"
        aria-live="polite"
        onScroll={(event) => {
          const el = event.currentTarget;
          nearBottomRef.current =
            el.scrollHeight - el.scrollTop - el.clientHeight <
            AUTO_SCROLL_BOTTOM_THRESHOLD_PX;
        }}
      >
        {/* 逐行出现：解码后的正文按行渲染，新到的行依次淡入（Write 的
            content 就是这样一行行长出来的）；key 用全文绝对行号，
            尾部窗口滑动时存活行不重挂、不重播入场。 */}
        {tailWindow.lines.map((line, index) => (
          <span
            key={tailWindow.startLineIndex + index}
            className={
              index < 24
                ? `cute-tool-stream-line ${TOOL_CONTENT_IN_CLASS}`
                : "cute-tool-stream-line"
            }
            style={
              index < 24
                ? toolStaggerStyle(
                    index < (initialLineCountRef.current ?? 0) ? index : 0
                  )
                : undefined
            }
          >
            {line}
            {streaming && index === tailWindow.lines.length - 1 ? (
              <StreamingCursor />
            ) : null}
          </span>
        ))}
      </pre>
      {truncated ? (
        <div className="cute-tool-stream-preview-truncated" role="status">
          参数已截断，仅展示可用于定位的前缀
        </div>
      ) : null}
    </div>
  );
}