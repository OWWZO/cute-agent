import { useEffect, useId, useRef, useState, type ReactNode } from "react";
import { ChevronRightIcon } from "lucide-react";
import { cn } from "@/lib/utils";
import { FlipMetricValue } from "./FlipMetricValue";
import { ToolArgStreamPreview } from "./ToolArgStreamPreview";
import {
  clampToolStreamChipMetric,
  formatToolStreamChipMetric,
  resolveToolStreamStaleLabel,
  type ToolStreamChipMetric,
} from "./toolStreamPreview";
import { getToolCardOpen } from "./toolCardOpenState";
import { useToolCardOpen } from "./useToolCardOpen";

type ToolArgStreamCardProps = {
  icon: ReactNode;
  /** 类别标签（ZCode `kindLabel`）：Bash / Read / Edit … */
  name: string;
  /** 摘要行补充说明：路径 / 命令前缀 / 已生成的查询词 */
  summary?: string;
  /** 摘要行尾部的生成计数（已生成 N 行 / N 字），数字走 FlipMetricValue 跳动 */
  chipMetric?: ToolStreamChipMetric;
  /** 展开预览正文：调用方已解码的 content，或解码不出时的累计入参原文回退 */
  text: string;
  /** text 是否为解码后的正文（是则标签报「内容」且不再按 JSON 格式化） */
  textIsDecodedBody?: boolean;
  /** 入参是否仍在流式生成 */
  streaming: boolean;
  /** 参数是否被安全截断 */
  truncated?: boolean;
  testId?: string;
  /**
   * 开合持久键：调用方传行 id，与终态卡共用同一条开合状态，
   * 流式半展开切到 diff 卡时高度不跳；手动折叠也靠它跨重挂保留。
   * 不传时退回 testId（独立使用 / 单测）。
   */
  openKey?: string;
  /** 第一档工具默认半展开；用户手动折叠后不再强行展开。 */
  defaultOpen?: boolean;
  /** 受控开合：父卡持有状态时传，手动点击经 onOpenChange 回报。 */
  open?: boolean;
  onOpenChange?: (open: boolean) => void;
  /** 第二档工具只报摘要行：不可展开、不挂预览。 */
  expandable?: boolean;
};
/**
 * 工具入参流卡：工具执行期间铺在时间线里的入参预览。
 *
 * 分档口径（第 4 批）：第一档（write/edit/code/多行命令/子 Agent
 * prompt/plan/生图 prompt）默认**半展开**盯着正文长，预览高度封顶
 * 并与终态 diff 卡共用开合状态，切换不跳高；其余工具默认折叠，
 * 靠 chip 计数报进度；第二档（search/fetch/read）只报摘要行。
 * 用户手动折叠后同轮内不强行再展开。
 *
 * provider 整包缓冲没增量时报「生成中」类降级文案（等待首帧 /
 * 长时间无增量两档，阈值见 toolStreamPreview），不误报卡死。
 */
export function ToolArgStreamCard({
  icon,
  name,
  summary = "",
  chipMetric,
  text,
  textIsDecodedBody = false,
  streaming,
  truncated = false,
  testId,
  openKey,
  defaultOpen = false,
  open: controlledOpen,
  onOpenChange,
  expandable = true,
}: ToolArgStreamCardProps) {
  const persistKey = openKey ?? testId ?? "";
  const controlled = controlledOpen !== undefined;
  // 受控时开合归父卡持有，这里不重复注册同一持久键。
  const [uncontrolledOpen, setUncontrolledOpen] = useToolCardOpen(
    controlled ? "" : persistKey,
    defaultOpen
  );
  const open = expandable && (controlledOpen ?? uncontrolledOpen);
  // 持久表里已有值 = 用户（或上一阶段）明确开合过，自动展开不再插手。
  const [userToggled, setUserToggled] = useState(
    () => persistKey.trim().length > 0 && getToolCardOpen(persistKey) !== undefined
  );
  // 第一档中途才成立（命令生成到第二行）时自动半展开；
  // 受控模式由父卡按同一口径处理，这里只管非受控。
  useEffect(() => {
    if (controlled || !expandable || userToggled || !defaultOpen || open) {
      return;
    }
    setUncontrolledOpen(true);
  }, [controlled, defaultOpen, expandable, open, setUncontrolledOpen, userToggled]);

  const toggle = () => {
    setUserToggled(true);
    if (controlled) {
      onOpenChange?.(!open);
    } else {
      setUncontrolledOpen(!open);
    }
  };

  // 展开过就保留预览挂载：折叠走高度过渡时内容不瞬间消失。
  const [hasOpened, setHasOpened] = useState(open);
  useEffect(() => {
    if (open) {
      setHasOpened(true);
    }
  }, [open ]);

  // aria-controls 指向展开区的 id：只在展开时挂，收起时不引用不存在的节点。
  const bodyId = useId();
  // 计数钳制：同单位只增不减。渲染期更新 ref 是幂等的 max，
  // 保证这一帧就不回退（effect 里补钳会先闪一帧小数字）。
  const clampedMetricRef = useRef<ToolStreamChipMetric | null>(null);
  if (chipMetric) {
    clampedMetricRef.current = clampToolStreamChipMetric(
      clampedMetricRef.current,
      chipMetric
    );
  }
  const clampedMetric = chipMetric ? clampedMetricRef.current : null;

  // 降级文案：以「内容签名」最后变化的时刻算无增量时长。
  // 签名含正文与计数，窗口封顶后正文尾部仍在变、计数仍在跳，
  // 任一变化都算有增量；整包缓冲时两者都不动，文案按阈值升级。
  const signature = `${text}\u0001${clampedMetric?.kind ?? ""}:${clampedMetric?.value ?? 0}\u0001${summary}`;
  const lastChangeRef = useRef<{ signature: string; at: number }>({
    signature,
    at: Date.now(),
  });
  if (lastChangeRef.current.signature !== signature) {
    lastChangeRef.current = { signature, at: Date.now() };
  }
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (!streaming) {
      return;
    }
    const timer = window.setInterval(() => setNow(Date.now()), 1000);
    return () => window.clearInterval(timer);
  }, [streaming]);
  const hasContent = Boolean(
    text.trim() ||
      (clampedMetric && clampedMetric.kind !== "pending" && clampedMetric.value > 0)
  );
  const staleLabel = streaming
    ? resolveToolStreamStaleLabel(hasContent, now - lastChangeRef.current.at)
    : null;
  // 等待首帧时 chip 本身就是「生成中…」，长等待文案直接顶替 chip，
  // 不在同一行堆两句生成中；已有内容时降级文案跟在计数后面。
  const pendingLabel =
    clampedMetric?.kind === "pending" ? staleLabel : null;
  const trailingStaleLabel =
    clampedMetric?.kind === "pending" ? null : staleLabel;

  const headContent = (
    <>
      <span className="cute-tool-arg-stream-glyph">{icon}</span>
      <span className="cute-tool-arg-stream-name">{name}</span>
      {summary ? (
        <span className="cute-tool-arg-stream-meta" title={summary}>
          {summary}
        </span>
      ) : null}
      {clampedMetric ? (
        <span
          className="cute-tool-arg-stream-chip"
          data-testid="tool-arg-stream-chip"
          title={pendingLabel ?? formatToolStreamChipMetric(clampedMetric)}
        >
          {clampedMetric.kind === "pending" ? (
            (pendingLabel ?? formatToolStreamChipMetric(clampedMetric))
          ) : (
            <>
              已生成{" "}
              <FlipMetricValue value={String(clampedMetric.value)} />{" "}
              {clampedMetric.kind === "lines" ? "行" : "字"}
            </>
          )}
        </span>
      ) : null}
      {trailingStaleLabel ? (
        <span
          className="cute-tool-arg-stream-stale"
          data-testid="tool-arg-stream-stale"
          role="status"
        >
          {trailingStaleLabel}
        </span>
      ) : null}
      {expandable ? (
        <ChevronRightIcon
          className={cn(
            "cute-tool-arg-stream-chevron size-3.5 shrink-0 transition-transform duration-[var(--duration-base)] ease-out",
            open ? "rotate-90" : "rotate-0"
          )}
        />
      ) : null}
    </>
  );

  return (
    <div
      className={cn("cute-tool-arg-stream", open && "is-open")}
      data-testid={testId}
    >
      {expandable ? (
        <button
          type="button"
          className="cute-tool-arg-stream-head"
          aria-expanded={open}
          aria-controls={open ? bodyId : undefined}
          aria-label={open ? "收起工具入参" : "展开工具入参"}
          onClick={toggle}
        >
          {headContent}
        </button>
      ) : (
        <div className="cute-tool-arg-stream-head">{headContent}</div>
      )}
      {expandable && (open || hasOpened) ? (
        <div
          id={open ? bodyId : undefined}
          className={cn("cute-tool-arg-stream-body", open && "is-open")}
          inert={!open ? true : undefined}
        >
          <div className="cute-tool-arg-stream-body-inner">
            <ToolArgStreamPreview
              text={text}
              label={textIsDecodedBody ? "内容" : "参数"}
              streaming={streaming}
              truncated={truncated}
              formatJson={!textIsDecodedBody}
              prominent
              className={defaultOpen ? "is-half-expanded" : undefined}
            />
          </div>
        </div>
      ) : null}
    </div>
  );
}
