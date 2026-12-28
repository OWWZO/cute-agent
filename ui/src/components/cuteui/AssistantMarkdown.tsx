import { useMemo } from 'react';
import MarkdownRenderer from '@/components/ActionPanel/MarkdownRenderer';
import { useStreamingText } from '@/hooks/useStreamingText';

export interface AssistantMarkdownProps {
  content: string;
  streaming?: boolean;
  artifactFiles?: CHAT.TFile[];
  className?: string;
  sessionId?: string;
  messageId?: string;
}

type Segment =
  | { type: 'markdown'; text: string }
  | { type: 'legacy-dsl'; text: string };

const MARKER = /^]]>openui:(content|context|end)(\?.*)?$/;
const FENCE_OPEN = /^\s*`{3,}\s*openui(-lang)?\s*$/i;
const FENCE_CLOSE = /^\s*`{3,}\s*$/;

/**
 * 历史 openui-lang 程序段切分：DSL 链路已退役，程序段只降级呈现，
 * 不再解析/修复/执行。普通 markdown 原样交给 MarkdownRenderer。
 */
export function splitLegacyDslSegments(content: string): Segment[] {
  // 快速路径：绝大多数正文没有历史 DSL 标记（两种标记都含 openui 字样），
  // 直接整段返回，避免流式每帧 split 全文行数组再 join 回新字符串。
  // 块级增量解析在 MarkdownRenderer 内（只重解析变化尾块）。
  if (!/openui/i.test(content)) {
    return content.trim() ? [{ type: 'markdown', text: content }] : [];
  }
  const lines = content.split('\n');
  const segments: Segment[] = [];
  let markdown: string[] = [];
  let dsl: string[] | null = null;
  let inFence = false;
  const flushMarkdown = () => {
    if (markdown.length) {
      segments.push({ type: 'markdown', text: markdown.join('\n') });
      markdown = [];
    }
  };
  const flushDsl = () => {
    if (dsl) {
      segments.push({ type: 'legacy-dsl', text: dsl.join('\n').trim() });
      dsl = null;
    }
  };
  for (const line of lines) {
    const marker = MARKER.exec(line.trim());
    if (marker) {
      if (marker[1] === 'content') {
        flushMarkdown();
        dsl = [];
      } else if (marker[1] === 'end') {
        flushDsl();
      }
      continue;
    }
    if (dsl === null && FENCE_OPEN.test(line)) {
      flushMarkdown();
      dsl = [];
      inFence = true;
      continue;
    }
    if (dsl !== null && inFence && FENCE_CLOSE.test(line)) {
      flushDsl();
      inFence = false;
      continue;
    }
    if (dsl !== null) dsl.push(line);
    else markdown.push(line);
  }
  flushDsl();
  flushMarkdown();
  return segments.filter((segment) => segment.text.trim().length > 0);
}

function StreamingMarkdownSegment({
  text,
  streaming,
  artifactFiles,
  className,
  sessionId,
}: {
  text: string;
  streaming: boolean;
  artifactFiles?: CHAT.TFile[];
  className?: string;
  sessionId?: string;
}) {
  const displayed = useStreamingText(text, streaming);
  const catchingUp = displayed.length < text.length;
  return (
    <MarkdownRenderer
      markDownContent={displayed}
      isStreaming={streaming || catchingUp}
      streamingCursor={streaming || catchingUp}
      artifactFiles={artifactFiles}
      className={className}
      sessionId={sessionId}
    />
  );
}

/** assistant 正文渲染：markdown 正常渲染，历史 openui DSL 块降级为折叠代码。 */
export function AssistantMarkdown({
  content,
  streaming = false,
  artifactFiles,
  className,
  sessionId,
  messageId,
}: AssistantMarkdownProps) {
  const segments = useMemo(() => splitLegacyDslSegments(content), [content]);
  const identity = `${sessionId ?? ''}\0${messageId ?? ''}`;
  return (
    <>
      {segments.map((segment, index) => {
        if (segment.type === 'legacy-dsl') {
          return (
            <div
              key={`dsl-${identity}-${index}`}
              className="my-3 rounded-lg border border-chat-border bg-chat-surface-muted p-3"
              data-legacy-dsl
            >
              <div className="text-ui-sm text-chat-text-soft">
                旧版智能界面（openui DSL 已退役，以下为原始程序）
              </div>
              <details className="mt-2 text-xs text-chat-text-soft">
                <summary className="cursor-pointer select-none">查看原始程序</summary>
                <pre className="mt-2 overflow-auto whitespace-pre-wrap break-words font-mono leading-relaxed">
                  {segment.text}
                </pre>
              </details>
            </div>
          );
        }
        return (
          <StreamingMarkdownSegment
            key={`md-${identity}-${index}`}
            text={segment.text}
            streaming={streaming && index === segments.length - 1}
            artifactFiles={artifactFiles}
            className={className}
            sessionId={sessionId}
          />
        );
      })}
    </>
  );
}
