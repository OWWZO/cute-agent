import { useEffect, useMemo, useRef } from "react";
import { useStreamingText } from "@/hooks/useStreamingText";
import { cn } from "@/lib/utils";
import { StreamingCursor } from "@/components/StreamingCursor";
import {
  TOOL_CONTENT_IN_CLASS,
  toolStaggerStyle,
} from "./ToolContentMotion";

type ToolArgStreamPreviewProps = {
  /** 后端累计入参（argumentsText），可能尚未形成合法 JSON */
  text: string;
  label?: string;
  streaming?: boolean;
  /** 后端为展示安全截断了参数，完整 JSON 不在前端可用 */
  truncated?: boolean;
  className?: string;
  /** 像终答一样占满可见区，不塞在折叠卡深处 */
  prominent?: boolean;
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
 */
export function ToolArgStreamPreview({
  text,
  label = "Arguments",
  streaming = true,
  truncated = false,
  className,
  prominent = true,
}: ToolArgStreamPreviewProps) {
  const scrollerRef = useRef<HTMLPreElement | null>(null);
  // 首帧已有的行逐条入场；流式中新到的行立即出现（只淡入不延迟），
  // 否则新行要等 stagger 延迟才可见，追赶感会被动画拖住。
  const initialLineCountRef = useRef<number | null>(null);
  const autoScrollFrameRef = useRef(0);
  const displayed = useStreamingText(text || "", streaming);
  const visibleText = useMemo(() => {
    if (streaming || !text) {
      return text;
    }
    return formatCompletedToolArguments(text);
  }, [streaming, text]);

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
        </div>
      ) : null}
      <pre
        ref={scrollerRef}
        className="cute-tool-stream-preview-body"
        aria-live="polite"
      >
        {/* 逐行出现：真实入参按行渲染，新到的行依次淡入（Write 的
            content 就是这样一行行长出来的）；结束后以最终入参为准。 */}
        {(streaming ? displayed : visibleText)
          .split("\n")
          .map((line, index, lines) => {
            if (initialLineCountRef.current === null) {
              initialLineCountRef.current = lines.length;
            }
            return (
            <span
              key={index}
              className={`cute-tool-stream-line ${TOOL_CONTENT_IN_CLASS}`}
              style={toolStaggerStyle(
                index < initialLineCountRef.current ? index : 0
              )}
            >
              {line}
              {streaming && index === lines.length - 1 ? (
                <StreamingCursor />
              ) : null}
            </span>
            );
          })}
      </pre>
      {truncated ? (
        <div className="cute-tool-stream-preview-truncated" role="status">
          参数已截断，仅展示可用于定位的前缀
        </div>
      ) : null}
    </div>
  );
}
