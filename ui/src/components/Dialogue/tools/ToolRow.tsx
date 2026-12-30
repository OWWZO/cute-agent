import {
  createContext,
  useContext,
  useEffect,
  useRef,
  useState,
  type KeyboardEvent,
  type ReactNode,
} from "react";
import {
  CheckIcon,
  ChevronRightIcon,
  CirclePauseIcon,
  CircleHelpIcon,
  MinusIcon,
  XIcon,
} from "lucide-react";
import { formatToolDuration } from "./toolMeta";
import { cn } from "@/lib/utils";
import { usePinScrollOnToggle } from "@/hooks/usePinScrollOnToggle";
import { QueuedSummaryContent } from "./QueuedSummaryContent";
import { ToolFailureTip } from "./ToolFailureTip";

export type ToolRowStackPosition = "single" | "first" | "middle" | "last";

/**
 * 每步耗时统一供给（王 2026-12-28 定版）：ToolCallView 把
 * model.durationMs 放进 context，最外层 ToolRow 认领后在行尾
 * 右对齐渲染「约 0.9 秒」；嵌套子行（浏览器步骤、多文件子卡）
 * 不重复认领。已有 trailing 的行（服务端实测耗时）
 * 优先用自己的 trailing，不双显。
 */
type ToolRowDurationSlot = {
  durationMs?: number;
  claimedBy: object | null;
};
const ToolRowDurationContext = createContext<ToolRowDurationSlot | null>(null);

export function ToolRowDurationProvider({
  durationMs,
  children,
}: {
  durationMs?: number;
  children: ReactNode;
}) {
  const slotRef = useRef<ToolRowDurationSlot>({ durationMs, claimedBy: null });
  slotRef.current.durationMs = durationMs;
  return (
    <ToolRowDurationContext.Provider value={slotRef.current}>
      {children}
    </ToolRowDurationContext.Provider>
  );
}

/** 工具类别 → 专属运行动效（语义动画：看图形就知道在干什么）。 */
export type ToolMotionKind =
  | "read" | "write" | "edit" | "search" | "browser" | "terminal"
  | "mcp" | "skill" | "todo" | "subagent" | "message" | "generic";

export function resolveToolMotionKind(name: string): ToolMotionKind {
  const n = name.toLowerCase();
  if (/子|subagent|agent/.test(n)) return "subagent";
  if (/消息|sendmessage|send_message/.test(n)) return "message";
  if (/任务|todo|计划|plan/.test(n)) return "todo";
  if (/技能|skill/.test(n)) return "skill";
  if (/mcp/.test(n)) return "mcp";
  if (/浏览器|browser|网页|web|抓取|fetch/.test(n)) return "browser";
  if (/终端|terminal|shell|命令|exec|bash|运行/.test(n)) return "terminal";
  if (/搜索|search|grep|glob|查找/.test(n)) return "search";
  if (/编辑|edit|修改|patch/.test(n)) return "edit";
  if (/写入|write|创建|生成文件/.test(n)) return "write";
  if (/读取|read|查看|列出|list/.test(n)) return "read";
  return "generic";
}

export type ToolRowStatus =
  | "running"
  | "approval"
  | "ok"
  | "error"
  | "suspended"
  | "unknown";

/**
 * 状态三重编码（王 2026-12-30 复原信息轨）：工具图标作左锚点，
 * 状态标记勾/点/叉一眼判读，等待批准 / 失败 / 停止再加人话词；
 * 失败词悬停仍弹出富提示卡展示报错原文。Moon 动效不变。
 */
const STATUS_WORD: Partial<Record<ToolRowStatus, string>> = {
  approval: "等待批准",
  error: "执行失败",
  suspended: "已停止",
  unknown: "结果未知",
};

const STATUS_LABEL: Record<ToolRowStatus, string> = {
  running: "运行中",
  approval: "等待批准",
  ok: "已完成",
  error: "执行失败",
  suspended: "已停止",
  unknown: "结果未知",
};

function ToolStatusMark({ status }: { status: ToolRowStatus }) {
  if (status === "running") {
    return (
      <span className="cute-tool-row-mark is-running" role="img" aria-label={STATUS_LABEL[status]} />
    );
  }
  const Icon =
    status === "ok" ? CheckIcon
    : status === "error" ? XIcon
    : status === "approval" ? CirclePauseIcon
    : status === "unknown" ? CircleHelpIcon
    : MinusIcon;
  return (
    <span className={`cute-tool-row-mark is-${status}`} role="img" aria-label={STATUS_LABEL[status]}>
      <Icon aria-hidden />
    </span>
  );
}

/**
 * 收起详情时的延迟卸载窗口（对齐 ZCode `ToolLayout.TOOL_CONTENT_COLLAPSE_UNMOUNT_DELAY_MS`）。
 * 高度动画还在跑的时候先卸载子内容，0fr 目标高度会瞬间落地，
 * 详情区会短暂撑成一块空白。300ms 覆盖完整的高度过渡时长。
 */
const TOOL_CONTENT_COLLAPSE_UNMOUNT_DELAY_MS = 300;

type ToolRowProps = {
  status: ToolRowStatus;
  /** 工具专属图标：行头左锚点（王 2026-12-30 复原）。 */
  icon?: ReactNode;
  /** 类别标签（ZCode `kindLabel`）：Read / Edit / MCP … */
  name: string;
  /**
   * 类别标签后的补充说明（ZCode `kindDetail`）：MCP 的 server 名这类。
   * 排在类别标签与主文本之间，用次一档的 `foreground-subtle`，比类别标签略实一点。
   */
  kindDetail?: ReactNode;
  /** 主文本（ZCode `primaryText`）：文件名 / 命令 / 摘要 */
  arg?: string;
  /**
   * 主文本前的分隔符（ZCode `summaryContentSeparator`）：
   * MCP 用 `·` 把 `server` 与工具名隔开，避免两个文本节点直接粘连。
   */
  separator?: string;
  /**
   * arg 的富节点形态（对齐 ZCode `renderFileChip`）：文件名 chip 要能点击打开右侧预览，
   * 纯字符串塞不进 button。给了 argNode 就优先渲染它，arg 字符串退为兜底。
   */
  argNode?: ReactNode;
  /**
   * 次级文本（ZCode `secondaryText`）：目录路径这类补充信息。
   * 与主文本同色（最浅一档），在窄屏可被隐藏，所以放在主文本之后、计数之前。
   */
  secondary?: ReactNode;
  chip?: string;
  /**
   * chip 的富节点形态（对齐 ZCode）：`+A −B` 这类计数需要逐字符翻页动画，
   * 纯字符串塞不进 FlipMetricValue。给了 chipNode 就优先渲染它，chip 字符串退为兜底。
   */
  chipNode?: ReactNode;
  /** 失败 / 停止的提示原文；存在时状态词改挂富提示卡（对齐 ZCode `statusTooltip`） */
  statusTitle?: string;
  /**
   * 摘要文案上滚（对齐 ZCode `animateSummaryContent`）：
   * 流式期间主文本频繁刷新时，旧文案上移淡出、新文案自下方升起，而不是硬切。
   * 展开态不播动画（ZCode `enabled={animateContent && !isExpanded}`）。
   */
  animateSummary?: boolean;
  open?: boolean;
  expandable?: boolean;
  stacked?: boolean;
  stackPosition?: ToolRowStackPosition;
  trailing?: ReactNode;
  /** chip 贴右与耗时同列（diff +A/-B）；缺省跟在主文本后。 */
  chipAlign?: "inline" | "trailing";
  children?: ReactNode;
  onToggle?: () => void;
  /**
   * 行头点击打开右侧工作区。返回 `false` 表示这个工具没有右侧预览
   * 内容、没有打开，行头回退为展开详情；返回 void / true 视为已打开。
   */
  onOpenWorkspace?: () => boolean | void;
  /** 根节点上的稳定测试/身份属性；E2E 不再按可见文字猜 DOM。 */
  rootData?: Record<string, string | undefined>;
};

export function ToolRow({
  status,
  icon,
  name,
  kindDetail,
  arg = "",
  argNode,
  separator,
  secondary,
  chip = "",
  chipNode,
  statusTitle,
  animateSummary = false,
  open = false,
  expandable = false,
  stacked = false,
  stackPosition = "single",
  trailing,
  chipAlign = "inline",
  children,
  onToggle,
  onOpenWorkspace,
  rootData,
}: ToolRowProps) {
  const [headRef, pinScroll] = usePinScrollOnToggle<HTMLElement>();
  /**
   * argNode 里可能嵌套可点击的 button（文件名 chip）。
   * HTML 不允许 button 套 button，因此有 argNode 时行头退化成一个 div + role="button"，
   * 键盘可达性由内部 chip 自己承担；无 argNode 时保持原生的 <button>。
   */
  const headInteractive = !argNode;

  /**
   * 收起时的延迟卸载：高度动画期间 children 必须还在 DOM 里，
   * 否则 grid-template-rows 的 0fr 目标会立刻落地，详情区闪出一块空白。
   */
  const [shouldRenderContent, setShouldRenderContent] = useState(open);
  const contentUnmountTimerRef = useRef<number | null>(null);

  useEffect(() => {
    if (open) {
      if (contentUnmountTimerRef.current !== null) {
        window.clearTimeout(contentUnmountTimerRef.current);
        contentUnmountTimerRef.current = null;
      }
      setShouldRenderContent(true);
      return;
    }

    if (!shouldRenderContent) {
      return;
    }

    contentUnmountTimerRef.current = window.setTimeout(() => {
      setShouldRenderContent(false);
      contentUnmountTimerRef.current = null;
    }, TOOL_CONTENT_COLLAPSE_UNMOUNT_DELAY_MS);

    return () => {
      if (contentUnmountTimerRef.current !== null) {
        window.clearTimeout(contentUnmountTimerRef.current);
        contentUnmountTimerRef.current = null;
      }
    };
  }, [open, shouldRenderContent]);

  const handleHeadClick = () => {
    // 打开工作区优先；宿主明确说没打开（无预览内容）时回退展开，
    // 不能让行头变成点了没反应的死点击。
    if (onOpenWorkspace && onOpenWorkspace() !== false) {
      return;
    }
    if (expandable) {
      onToggle?.();
      pinScroll({ expanding: !open });
    }
  };

  const handleToggleClick = (event: { stopPropagation: () => void }) => {
    event.stopPropagation();
    onToggle?.();
    pinScroll({ expanding: !open });
  };

  const statusWord = STATUS_WORD[status];
  const durationSlot = useContext(ToolRowDurationContext);
  const [claimToken] = useState(() => ({}));
  const claimedDuration =
    durationSlot !== null &&
    (durationSlot.claimedBy === null || durationSlot.claimedBy === claimToken);
  if (claimedDuration && durationSlot) {
    durationSlot.claimedBy = claimToken;
  }
  useEffect(
    () => () => {
      if (durationSlot && durationSlot.claimedBy === claimToken) {
        durationSlot.claimedBy = null;
      }
    },
    [durationSlot, claimToken]
  );
  const contextDuration =
    claimedDuration && !trailing
      ? formatToolDuration(durationSlot?.durationMs, true)
      : "";
  const trailingContent = trailing ?? (contextDuration || undefined);
  const trailingChip =
    chipAlign === "trailing" ? (chipNode ?? (chip || undefined)) : undefined;

  return (
    <div
      className={cn(
        "cute-tool-row",
        open && "is-open",
        stacked && "is-stacked",
        // 运行态：类别标签走 ZCode 的扫光渐变（见 global.css .cute-tool-row.is-running）
        status === "running" && "is-running",
        status === "error" && "is-error",
        status === "approval" && "is-approval",
        status === "ok" && "is-ok",
        status === "suspended" && "is-suspended",
        stackPosition === "first" && "is-stack-first",
        stackPosition === "middle" && "is-stack-middle",
        stackPosition === "last" && "is-stack-last"
      )}
      {...rootData}
      data-tool-motion={resolveToolMotionKind(name)}
    >
      <div className="cute-tool-row-head">
        {headInteractive ? (
          <button
            // 与 div 分支共用 `HTMLElement` 宽的 ref，靠回调收窄类型（不能强转）。
            ref={(el) => {
              headRef.current = el;
            }}
            type="button"
            className="cute-tool-row-head-main"
            onClick={handleHeadClick}
          >
            <ToolRowHeadContent
              icon={icon}
              status={status}
              name={name}
              kindDetail={kindDetail}
              arg={arg}
              argNode={argNode}
              separator={separator}
              secondary={secondary}
              chip={chipAlign === "trailing" ? "" : chip}
              chipNode={chipAlign === "trailing" ? undefined : chipNode}
              statusWord={statusWord}
              statusTitle={statusTitle}
              animateSummary={animateSummary}
              open={open}
            />
          </button>
        ) : (
          <div
            ref={(el) => {
              headRef.current = el;
            }}
            role={onOpenWorkspace ? "button" : undefined}
            tabIndex={onOpenWorkspace ? 0 : undefined}
            className="cute-tool-row-head-main"
            onClick={handleHeadClick}
            onKeyDown={
              onOpenWorkspace
                ? (event: KeyboardEvent<HTMLDivElement>) => {
                  if (event.key === "Enter" || event.key === " ") {
                    event.preventDefault();
                    handleHeadClick();
                  }
                }
                : undefined
            }
          >
            <ToolRowHeadContent
              icon={icon}
              status={status}
              name={name}
              kindDetail={kindDetail}
              arg={arg}
              argNode={argNode}
              separator={separator}
              secondary={secondary}
              chip={chipAlign === "trailing" ? "" : chip}
              chipNode={chipAlign === "trailing" ? undefined : chipNode}
              statusWord={statusWord}
              statusTitle={statusTitle}
              animateSummary={animateSummary}
              open={open}
            />
          </div>
        )}
        {expandable ? (
          <button
            type="button"
            className="cute-tool-row-toggle"
            aria-expanded={open}
            aria-label={open ? "收起工具详情" : "展开工具详情"}
            onClick={handleToggleClick}
          >
            {/* 单一右箭头，展开时旋转 90° —— 与 ZCode 的 ChevronRight + rotate-90 一致 */}
            <ChevronRightIcon
              className={cn(
                "cute-tool-row-chevron size-4 shrink-0",
                open ? "rotate-90" : "rotate-0"
              )}
            />
          </button>
        ) : null}
        {trailingChip || trailingContent ? (
          <span className="cute-tool-row-trailing">
            {trailingChip}
            {trailingContent ? <span>{trailingContent}</span> : null}
          </span>
        ) : null}
      </div>
      <div
        className={cn("cute-tool-row-body", open && "is-open")}
        inert={!open ? true : undefined}
      >
        <div className="cute-tool-row-body-pad">
          {/* 展开当帧就必须挂载 children（对齐 ZCode `isExpanded || shouldRenderContent`），
              否则 0fr → 1fr 动画首帧是空白，下一帧内容才弹出来，视觉上会闪一下。 */}
          {open || shouldRenderContent ? children : null}
        </div>
      </div>
    </div>
  );
}

/**
 * 行头内容：工具图标 → 类别标签 → 主文本 → 次级文本 → 变更计数 →
 * 状态标记 → 状态词；diff 计数可经 chipAlign="trailing" 贴右与耗时同列。
 */
function ToolRowHeadContent({
  icon,
  status,
  name,
  kindDetail,
  arg,
  argNode,
  separator,
  secondary,
  chip,
  chipNode,
  statusWord,
  statusTitle,
  animateSummary,
  open,
}: {
  icon?: ReactNode;
  status: ToolRowStatus;
  name: string;
  kindDetail?: ReactNode;
  arg: string;
  argNode?: ReactNode;
  separator?: string;
  secondary?: ReactNode;
  chip: string;
  chipNode?: ReactNode;
  statusWord?: string;
  statusTitle?: string;
  animateSummary: boolean;
  open: boolean;
}) {
  const primaryContent =
    argNode ?? (arg ? <span className="cute-tool-row-arg" title={arg}>{arg}</span> : null);

  return (
    <>
      {icon ? <span className="cute-tool-row-glyph">{icon}</span> : null}
      {name ? <span className="cute-tool-row-name">{name}</span> : null}
      {kindDetail ? (
        <span className="cute-tool-row-kind-detail">{kindDetail}</span>
      ) : null}
      {separator ? (
        <span className="cute-tool-row-separator">{separator}</span>
      ) : null}
      {/* 摘要文案上滚：主文本是滚动的部分，次级文本与计数留在快照外（ZCode 同构）。 */}
      <QueuedSummaryContent
        contentKey={arg}
        primaryText={primaryContent}
        enabled={animateSummary && !open}
      />
      {secondary}
      {chipNode ?? (chip ? <span className="cute-tool-row-chip">{chip}</span> : null)}
      <ToolStatusMark status={status} />
      {statusWord ? (
        statusTitle ? (
          <ToolFailureTip label={statusWord} text={statusTitle} />
        ) : (
          <span className="cute-tool-row-status">{statusWord}</span>
        )
      ) : null}
    </>
  );
}
