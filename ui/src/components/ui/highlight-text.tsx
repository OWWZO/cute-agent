import { Fragment } from "react";

import { cn } from "@/lib/utils";

/**
 * 搜索结果关键词高亮：按 query 切分文本，命中段包 <mark>。
 * 大小写不敏感、多词按空白拆分逐个高亮；query 为空原样渲染。
 * 只做文本切分不拼 HTML，天然无注入面。
 */
export function highlightSegments(
  text: string,
  query: string
): Array<{ text: string; hit: boolean }> {
  const terms = query
    .trim()
    .toLowerCase()
    .split(/\s+/)
    .filter(Boolean);
  if (!text || terms.length === 0) {
    return [{ text, hit: false }];
  }
  const lower = text.toLowerCase();
  const segments: Array<{ text: string; hit: boolean }> = [];
  let cursor = 0;
  while (cursor < text.length) {
    let nextIndex = -1;
    let nextTerm = "";
    for (const term of terms) {
      const index = lower.indexOf(term, cursor);
      if (index !== -1 && (nextIndex === -1 || index < nextIndex)) {
        nextIndex = index;
        nextTerm = term;
      }
    }
    if (nextIndex === -1) {
      segments.push({ text: text.slice(cursor), hit: false });
      break;
    }
    if (nextIndex > cursor) {
      segments.push({ text: text.slice(cursor, nextIndex), hit: false });
    }
    segments.push({
      text: text.slice(nextIndex, nextIndex + nextTerm.length),
      hit: true,
    });
    cursor = nextIndex + nextTerm.length;
  }
  return segments;
}

export function HighlightText({
  text,
  query,
  className,
}: {
  text: string;
  query: string;
  className?: string;
}) {
  const segments = highlightSegments(text, query);
  if (segments.length === 1 && !segments[0].hit) {
    return <>{text}</>;
  }
  return (
    <>
      {segments.map((segment, index) =>
        segment.hit ? (
          <mark
            key={index}
            className={cn(
              "rounded-[3px] bg-action-soft px-px text-inherit",
              className
            )}
          >
            {segment.text}
          </mark>
        ) : (
          <Fragment key={index}>{segment.text}</Fragment>
        )
      )}
    </>
  );
}
