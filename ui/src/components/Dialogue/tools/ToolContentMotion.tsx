import type { CSSProperties } from "react";
import { cn } from "@/lib/utils";
import { FlipMetricValue } from "./FlipMetricValue";

/**
 * 工具内容级动效原语（区别于 ToolRow 的图标级语义动效）。
 *
 * 原则：动画只表达真实数据——行数、条数、百分比、步骤完成数都来自
 * 工具的真实入参/出参，不造假进度、不编造缩略图内容；
 * 没有真实数据时只给中性的「进行中」形态（如 Read 的短横线依次亮起），
 * 不声称具体数值。全部动效在 tool-rows.css 的
 * `prefers-reduced-motion: reduce` 段统一关闭。
 */

/** 逐条入场的延迟序号上限：超过后同帧出现，避免长列表尾部等太久。 */
export const TOOL_STAGGER_CAP = 14;

/** 给逐条入场元素挂延迟序号（CSS 里 `calc(var(--tool-stagger-i) * 28ms)`）。 */
export function toolStaggerStyle(index: number): CSSProperties {
  return {
    "--tool-stagger-i": Math.min(Math.max(index, 0), TOOL_STAGGER_CAP),
  } as CSSProperties;
}

/** 逐条入场 class（淡入 + 轻微上移，延迟由 toolStaggerStyle 给）。 */
export const TOOL_CONTENT_IN_CLASS = "cute-tool-content-in";

/**
 * Read 内容形态：三条短横线代表「正在读的行」依次亮起；
 * 拿到真实片段后横线定格，旁边翻页显示真实行数。
 */
export function ReadLineDashes({
  running,
  lineCount,
}: {
  running: boolean;
  /** 真实读取行数；未知时不传，只显示横线不报数。 */
  lineCount?: number;
}) {
  return (
    <span
      className={cn("cute-read-dashes", running && "is-running")}
      data-testid="read-line-dashes"
      role="text"
      aria-label={
        lineCount != null ? `已读取 ${lineCount} 行` : "正在读取"
      }
    >
      <span className="cute-read-dash" style={toolStaggerStyle(0)} aria-hidden />
      <span className="cute-read-dash" style={toolStaggerStyle(1)} aria-hidden />
      <span className="cute-read-dash" style={toolStaggerStyle(2)} aria-hidden />
      {lineCount != null ? (
        <span className="cute-read-line-count" aria-hidden>
          <FlipMetricValue value={String(lineCount)} /> 行
        </span>
      ) : null}
    </span>
  );
}

/**
 * SendMessage 传递形态：一条轨道 + 一个光点从发送方滑向目标；
 * 运行中光点往复传递，成功后光点停在目标端，失败停在起点变红。
 * 只表达「已发出/传递中」，不声称对方已读。
 */
export function MessageTrack({
  status,
}: {
  status: "running" | "ok" | "error" | "other";
}) {
  return (
    <span
      className={cn("cute-message-track", `is-${status}`)}
      data-testid="send-message-track"
      aria-hidden
    >
      <span className="cute-message-track-dot is-from" />
      <span className="cute-message-track-line" />
      <span className="cute-message-track-pulse" />
      <span className="cute-message-track-dot is-to" />
    </span>
  );
}

/**
 * MCP 节点激活形态：server 节点 → tool 节点，运行中连线上有光点流动、
 * 目标节点呼吸激活；完成时目标节点定格为成功色，失败为危险色。
 * 百分比只在后端给了真实 progressPercent 时才画进度条。
 */
export function McpNodeLink({
  serverLabel,
  toolLabel,
  status,
  progressPercent,
}: {
  serverLabel: string;
  toolLabel: string;
  status: "running" | "ok" | "error" | "other";
  progressPercent?: number;
}) {
  const percent =
    progressPercent != null
      ? Math.min(100, Math.max(0, Math.round(progressPercent)))
      : null;
  return (
    <div className="cute-mcp-nodes" data-testid="mcp-node-link">
      <span className="cute-mcp-node is-server">
        <span className="cute-mcp-node-dot" aria-hidden />
        <span className="cute-mcp-node-label">{serverLabel || "MCP"}</span>
      </span>
      <span
        className={cn("cute-mcp-link", status === "running" && "is-running")}
        aria-hidden
      >
        <span className="cute-mcp-link-pulse" />
      </span>
      <span className={cn("cute-mcp-node is-tool", `is-${status}`)}>
        <span className="cute-mcp-node-dot" aria-hidden />
        <span className="cute-mcp-node-label">{toolLabel}</span>
      </span>
      {percent != null ? (
        <span
          className="cute-mcp-progress"
          role="progressbar"
          aria-valuenow={percent}
          aria-valuemin={0}
          aria-valuemax={100}
          aria-label="调用进度"
        >
          <span
            className="cute-mcp-progress-fill"
            style={{ width: `${percent}%` }}
          />
        </span>
      ) : null}
    </div>
  );
}

/**
 * 浏览器缩略形态：迷你窗口（红黄绿点 + 地址栏）里只放真实数据——
 * 页面标题、URL、步骤完成数。没有截图数据就不画假页面内容，
 * 步骤点按真实完成数逐个点亮。
 */
export function BrowserThumb({
  pageTitle,
  url,
  stepsTotal,
  stepsDone,
  running,
}: {
  pageTitle?: string;
  url?: string;
  stepsTotal: number;
  stepsDone: number;
  running: boolean;
}) {
  if (!pageTitle && !url && stepsTotal === 0) {
    return null;
  }
  return (
    <div
      className={cn("cute-browser-thumb", running && "is-running")}
      data-testid="browser-thumb"
    >
      <div className="cute-browser-thumb-bar" aria-hidden>
        <span className="cute-browser-thumb-dot is-red" />
        <span className="cute-browser-thumb-dot is-yellow" />
        <span className="cute-browser-thumb-dot is-green" />
        <span className="cute-browser-thumb-url">{url || pageTitle || ""}</span>
      </div>
      {pageTitle && url ? (
        <div className="cute-browser-thumb-title">{pageTitle}</div>
      ) : null}
      {stepsTotal > 0 ? (
        <div
          className="cute-browser-thumb-steps"
          role="text"
          aria-label={`步骤 ${stepsDone}/${stepsTotal}`}
        >
          {Array.from({ length: stepsTotal }, (_, index) => (
            <span
              key={index}
              className={cn(
                "cute-browser-thumb-step",
                index < stepsDone && "is-done",
                running && index === stepsDone && "is-active"
              )}
              style={toolStaggerStyle(index)}
              aria-hidden
            />
          ))}
          <span className="cute-browser-thumb-step-count" aria-hidden>
            <FlipMetricValue value={String(stepsDone)} />/{stepsTotal}
          </span>
        </div>
      ) : null}
    </div>
  );
}
