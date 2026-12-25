import {
  memo,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
  type RefObject,
} from "react";
import { AnimatePresence, motion, useReducedMotion } from "motion/react";
import {
  BookOpen,
  Check,
  Compass,
  FileText,
  Link2,
  ListChecks,
  PencilLine,
  Search,
  X,
} from "lucide-react";

import { SearchSiteIcon } from "@/components/SearchSiteIcon";
import { Spinner } from "@/components/ui/spinner";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";
import { SPRING_GENTLE, useSpring } from "@/lib/motion";
import type {
  DeepSearchActivityChapter,
  DeepSearchActivityModel,
  DeepSearchCardItem,
  DeepSearchIterationView,
} from "@/types/deepSearch";
import { jumpUrl } from "@/utils";
import { deepSearchStopReasonLabel } from "@/utils/deepSearch";
import { isSafeBrowserUrl } from "@/utils/fileUrl";
import { hostnameFromUrl } from "@/utils/hostname";
import {
  activityHasData,
  usableDeepSearchSources,
} from "@/utils/deepSearchRail";

type DeepSearchSplitLayoutProps = {
  sources: DeepSearchCardItem[];
  activity?: DeepSearchActivityModel;
  children: ReactNode;
  /** 正文滚动区额外 class（如阅读内边距）。 */
  bodyClassName?: string;
  /** 正文滚动容器 ref，宿主用它做流式自动跟随。 */
  scrollRef?: RefObject<HTMLDivElement | null>;
};

type RailTab = "sources" | "activity";

type SourceGroup = {
  host: string;
  items: Array<{ source: DeepSearchCardItem; index: number }>;
};

const RAIL_MAX_WIDTH = 400;
const RAIL_MIN_WIDTH = 340;
/** 预览区窄于此值时分栏会把正文挤爆，改为栏覆盖正文右部。 */
const RAIL_OVERLAY_BELOW = 720;
const MAX_DOMAIN_CHIPS = 6;

/**
 * Deep Research 分栏布局：报告/章节正文 + 右侧「来源 / 活动」栏。
 *
 * 栏在右侧预览区内部展开（不是 overlay 抽屉）：打开时正文变窄重排，
 * 两边各有滚动区、互不带动。预览区窄于 720px 时栏改为覆盖正文右部，
 * 免得把正文挤成一条。入口是正文右上角 sticky 的链条按钮，可 toggle。
 * 来源页按域名分组列引用（全局编号与正文 [n] 对应）；活动页是搜索
 * 流程时间线，只画 display 里的真实字段（无耗时字段，不编时长）。
 */
const DeepSearchSplitLayoutComponent: CuteType.FC<
  DeepSearchSplitLayoutProps
> = ({ sources, activity, children, bodyClassName, scrollRef }) => {
  const [open, setOpen] = useState(false);
  const [tab, setTab] = useState<RailTab>("sources");
  const rootRef = useRef<HTMLDivElement>(null);
  const containerWidth = useContainerWidth(rootRef);
  const reduceMotion = useReducedMotion();
  const railTransition = useSpring(SPRING_GENTLE);

  const usable = useMemo(() => usableDeepSearchSources(sources), [sources]);
  const hasActivity = activityHasData(activity);

  useEffect(() => {
    if (!open) {
      return;
    }
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setOpen(false);
      }
    };
    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [open]);

  if (!usable.length && !hasActivity) {
    return <>{children}</>;
  }

  const overlay = containerWidth > 0 && containerWidth < RAIL_OVERLAY_BELOW;
  const railWidth = overlay
    ? Math.min(RAIL_MAX_WIDTH, Math.round(containerWidth * 0.92))
    : Math.max(
        RAIL_MIN_WIDTH,
        Math.min(RAIL_MAX_WIDTH, Math.round(containerWidth * 0.42) || RAIL_MAX_WIDTH)
      );

  const toggle = () => {
    if (!open && !usable.length) {
      setTab("activity");
    }
    setOpen((previous) => !previous);
  };

  return (
    <div
      ref={rootRef}
      data-testid="deep-search-split"
      className="relative flex h-full min-h-0 w-full"
    >
      <div
        ref={scrollRef}
        data-testid="deep-search-split-body"
        className={cn("min-w-0 flex-1 overflow-y-auto", bodyClassName)}
      >
        <div className="pointer-events-none sticky top-3 z-10 flex shrink-0 justify-end">
          <SimpleTooltip label="来源与活动" side="bottom">
            <button
              type="button"
              data-testid="deep-search-sources-button"
              aria-label="来源与活动"
              aria-expanded={open}
              aria-pressed={open}
              className={cn(
                "pointer-events-auto inline-flex h-9 items-center gap-2 rounded-full border border-chat-border/60 px-3 text-ui-sm tabular-nums text-chat-text shadow-sm transition-[background-color,transform] duration-[var(--duration-feedback)] hover:bg-chat-surface-soft active:scale-[0.98] focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)] motion-reduce:transition-none motion-reduce:active:scale-100",
                open ? "bg-chat-surface-muted" : "bg-chat-surface"
              )}
              onClick={toggle}
            >
              <Link2 className="size-4" strokeWidth={1.75} />
              {usable.length ? `来源 · ${usable.length}` : "活动"}
            </button>
          </SimpleTooltip>
        </div>
        {children}
      </div>

      <AnimatePresence initial={false}>
        {open ? (
          <motion.aside
            key="deep-search-rail"
            data-testid="deep-search-sources-panel"
            role="region"
            aria-label="来源与活动"
            className={cn(
              "z-20 flex shrink-0 flex-col overflow-hidden border-l border-chat-border/50 bg-chat-surface",
              overlay && "absolute inset-y-0 right-0 shadow-xl"
            )}
            initial={{ width: 0, opacity: reduceMotion ? 0 : 1 }}
            animate={{ width: railWidth, opacity: 1 }}
            exit={{ width: 0, opacity: reduceMotion ? 0 : 1 }}
            transition={railTransition}
          >
            <div
              className="flex h-full min-h-0 flex-col"
              style={{ width: railWidth }}
            >
              <div className="flex shrink-0 items-center gap-2 border-b border-chat-border/40 px-4 py-3">
                <div
                  role="tablist"
                  aria-label="来源与活动"
                  className="inline-flex items-center gap-1 rounded-full bg-chat-surface-muted p-1"
                >
                  <RailTabButton
                    testId="deep-search-tab-sources"
                    selected={tab === "sources"}
                    onClick={() => setTab("sources")}
                  >
                    来源
                  </RailTabButton>
                  <RailTabButton
                    testId="deep-search-tab-activity"
                    selected={tab === "activity"}
                    onClick={() => setTab("activity")}
                  >
                    活动
                  </RailTabButton>
                </div>
                <button
                  type="button"
                  aria-label="关闭来源与活动"
                  className="ml-auto flex size-8 items-center justify-center rounded-full text-chat-text-soft transition-colors duration-[var(--duration-feedback)] hover:bg-chat-surface-muted hover:text-chat-text focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]"
                  onClick={() => setOpen(false)}
                >
                  <X className="size-4" strokeWidth={2} />
                </button>
              </div>
              <div
                role="tabpanel"
                className="min-h-0 flex-1 overflow-y-auto px-5 pb-6"
              >
                {tab === "sources" ? (
                  <SourcesList sources={usable} />
                ) : (
                  <ActivityTimeline activity={activity} />
                )}
              </div>
            </div>
          </motion.aside>
        ) : null}
      </AnimatePresence>
    </div>
  );
};

function useContainerWidth(ref: RefObject<HTMLDivElement | null>): number {
  const [width, setWidth] = useState(0);
  useEffect(() => {
    const element = ref.current;
    if (!element) {
      return;
    }
    setWidth(element.clientWidth);
    if (typeof ResizeObserver === "undefined") {
      return;
    }
    const observer = new ResizeObserver((entries) => {
      const entry = entries[0];
      if (entry) {
        setWidth(Math.round(entry.contentRect.width));
      }
    });
    observer.observe(element);
    return () => observer.disconnect();
  }, [ref]);
  return width;
}

function RailTabButton({
  testId,
  selected,
  onClick,
  children,
}: {
  testId: string;
  selected: boolean;
  onClick: () => void;
  children: ReactNode;
}) {
  return (
    <button
      type="button"
      role="tab"
      aria-selected={selected}
      data-testid={testId}
      className={cn(
        "rounded-full px-3 py-1 text-ui-sm transition-colors duration-[var(--duration-feedback)] focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]",
        selected
          ? "bg-chat-surface font-semibold text-chat-text shadow-sm"
          : "text-chat-text-soft hover:text-chat-text"
      )}
      onClick={onClick}
    >
      {children}
    </button>
  );
}

function SourcesList({ sources }: { sources: DeepSearchCardItem[] }) {
  const groups = useMemo<SourceGroup[]>(() => {
    const byHost = new Map<string, SourceGroup>();
    sources.forEach((source, index) => {
      const host = hostnameFromUrl(source.url) || "其他来源";
      let group = byHost.get(host);
      if (!group) {
        group = { host, items: [] };
        byHost.set(host, group);
      }
      group.items.push({ source, index });
    });
    return [...byHost.values()];
  }, [sources]);

  if (!sources.length) {
    return (
      <div className="py-10 text-center">
        <p className="text-ui-base text-chat-text">暂无引用来源</p>
        <p className="mt-1 text-ui-sm text-chat-text-soft">
          搜索过程可在「活动」页查看。
        </p>
      </div>
    );
  }

  return (
    <>
      <p className="mb-4 mt-4 text-ui-base font-semibold tabular-nums text-chat-text">
        引用 · {sources.length}
      </p>
      {groups.map((group) => (
        <section key={group.host} className="mb-6">
          <div className="mb-2 flex items-center gap-2">
            <SearchSiteIcon
              domain={group.host === "其他来源" ? "" : group.host}
              className="size-4 rounded-sm"
            />
            <span className="min-w-0 truncate text-ui-sm text-chat-text-soft">
              {group.host}
            </span>
          </div>
          <div className="flex flex-col">
            {group.items.map(({ source, index }) => (
              <SourceItem
                key={`${source.url || source.name}#${index}`}
                source={source}
                index={index}
              />
            ))}
          </div>
        </section>
      ))}
    </>
  );
}

function SourceItem({
  source,
  index,
}: {
  source: DeepSearchCardItem;
  index: number;
}) {
  const clickable = isSafeBrowserUrl(source.url, ["http:", "https:"]);
  const body = (
    <>
      <span
        className="flex size-6 min-w-6 shrink-0 items-center justify-center rounded-full bg-chat-surface-muted px-1 text-ui-sm tabular-nums text-chat-text-soft"
        aria-hidden
      >
        {index + 1}
      </span>
      <span className="min-w-0 flex-1">
        <span className="line-clamp-2 text-ui-base leading-snug text-chat-text">
          {source.name || hostnameFromUrl(source.url) || "未命名来源"}
        </span>
        {source.pageContent?.trim() ? (
          <span className="mt-1 line-clamp-2 text-ui-sm leading-relaxed text-chat-text-soft">
            {source.pageContent.trim()}
          </span>
        ) : null}
      </span>
    </>
  );
  const itemClassName = "flex w-full gap-3 rounded-lg px-2 py-3 text-left";
  if (!clickable) {
    return <div className={itemClassName}>{body}</div>;
  }
  return (
    <button
      type="button"
      className={cn(
        itemClassName,
        "cursor-pointer transition-colors duration-[var(--duration-feedback)] hover:bg-chat-surface-soft active:bg-chat-surface-muted focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]"
      )}
      onClick={() => jumpUrl(source.url)}
    >
      {body}
    </button>
  );
}

/**
 * 研究活动时间线：拆解问题 → 每章（证据审查 → 按建议补搜 → 编辑总结，与后端 Review→Search→Edit 一致）→ 报告。
 * 节点全部由真实字段驱动：queries、addedSources、gaps、ops、stopReason；
 * 没有的数据不出现，不编造耗时与进度。
 */
function ActivityTimeline({ activity }: { activity?: DeepSearchActivityModel }) {
  if (!activityHasData(activity)) {
    return (
      <div className="py-10 text-center">
        <p className="text-ui-base text-chat-text">暂无研究活动</p>
        <p className="mt-1 text-ui-sm text-chat-text-soft">
          搜索开始后，过程会记录在这里。
        </p>
      </div>
    );
  }

  const model = activity as DeepSearchActivityModel;
  const chapters = model.chapters ?? [];
  const streaming = Boolean(model.isStreaming);

  return (
    <>
      <p className="mb-4 mt-4 text-ui-base font-semibold text-chat-text">
        研究活动
      </p>
      <ol className="relative">
        <span
          aria-hidden
          className="absolute bottom-2 left-[7px] top-2 w-px bg-chat-border/60"
        />
        {model.query?.trim() || model.queries?.length ? (
          <TimelineNode
            icon={<Compass className="size-3" strokeWidth={2} />}
            heading={
              streaming && model.stage === "extend"
                ? "正在拆解问题"
                : "拆解问题"
            }
            spinning={streaming && model.stage === "extend"}
          >
            {model.query?.trim() ? (
              <p className="break-words text-ui-sm leading-relaxed text-chat-text-soft">
                {model.query.trim()}
              </p>
            ) : null}
            {model.queries?.length ? (
              <QueryList queries={model.queries} />
            ) : null}
          </TimelineNode>
        ) : null}

        {streaming && model.stage === "search" && !chapters.length ? (
          <TimelineNode
            icon={<Search className="size-3" strokeWidth={2} />}
            heading="正在并行检索"
            spinning
          />
        ) : null}

        {chapters.map((chapter, index) => (
          <ChapterTimeline
            key={`${chapter.title}-${index}`}
            chapter={chapter}
            streaming={streaming}
          />
        ))}

        {model.reportState ? (
          <TimelineNode
            icon={
              model.reportState === "done" ? (
                <Check className="size-3" strokeWidth={2.5} />
              ) : (
                <FileText className="size-3" strokeWidth={2} />
              )
            }
            heading={
              model.reportState === "done" ? "报告已生成" : "正在生成报告"
            }
            spinning={model.reportState === "generating"}
            last
          />
        ) : null}
      </ol>
    </>
  );
}

function ChapterTimeline({
  chapter,
  streaming,
}: {
  chapter: DeepSearchActivityChapter;
  streaming: boolean;
}) {
  const iterations = chapter.iterations ?? [];
  const stopLabel = deepSearchStopReasonLabel(chapter.stopReason);
  const chapterLabel =
    typeof chapter.order === "number" && chapter.order > 0
      ? `第 ${chapter.order} 章 · ${chapter.title}`
      : chapter.title;
  const metaParts = [
    iterations.length ? `迭代 ${iterations.length} 轮` : "",
    chapter.hasSummary ? "总结已完成" : streaming ? "总结生成中" : "",
    stopLabel,
  ].filter(Boolean);

  return (
    <>
      <TimelineNode
        icon={<BookOpen className="size-3" strokeWidth={2} />}
        heading={chapterLabel}
        spinning={streaming && !chapter.hasSummary}
      >
        {metaParts.length ? (
          <p className="text-ui-sm tabular-nums text-chat-text-muted">
            {metaParts.join(" · ")}
          </p>
        ) : null}
      </TimelineNode>
      {iterations.map((iteration) => (
        <IterationTimeline
          key={iteration.round}
          iteration={iteration}
        />
      ))}
    </>
  );
}

function IterationTimeline({
  iteration,
}: {
  iteration: DeepSearchIterationView;
}) {
  const showSearch =
    iteration.queries.length > 0 || iteration.addedSources.length > 0;
  const showReview =
    iteration.sufficient !== undefined ||
    iteration.gaps.length > 0 ||
    iteration.droppedSourceIds.length > 0;
  const showEdit =
    iteration.editApplied !== undefined || iteration.ops.length > 0;

  return (
    <>
      {showReview ? (
        <TimelineNode
          icon={<ListChecks className="size-3" strokeWidth={2} />}
          heading={`第 ${iteration.round} 轮 · 证据审查`}
        >
          <p className="text-ui-sm text-chat-text-soft">
            {iteration.sufficient === true
              ? "证据充分"
              : iteration.gaps.length
                ? `发现 ${iteration.gaps.length} 个缺口`
                : "证据不足"}
            {iteration.droppedSourceIds.length
              ? ` · 筛除 ${iteration.droppedSourceIds.length} 条来源`
              : ""}
          </p>
          {iteration.gaps.length ? (
            <ul className="mt-1 list-disc space-y-1 pl-4 text-ui-sm leading-relaxed text-chat-text-soft">
              {iteration.gaps.map((gap, index) => (
                <li key={`${iteration.round}-gap-${index}`}>{gap}</li>
              ))}
            </ul>
          ) : null}
        </TimelineNode>
      ) : null}
      {showSearch ? (
        <TimelineNode
          icon={<Search className="size-3" strokeWidth={2} />}
          heading={`第 ${iteration.round} 轮 · 按建议补搜`}
        >
          {iteration.queries.length ? (
            <QueryList queries={iteration.queries} />
          ) : null}
          {iteration.addedSources.length ? (
            <DomainChips sources={iteration.addedSources} />
          ) : null}
        </TimelineNode>
      ) : null}
      {showEdit ? (
        <TimelineNode
          icon={<PencilLine className="size-3" strokeWidth={2} />}
          heading={`第 ${iteration.round} 轮 · 编辑总结`}
        >
          <p className="text-ui-sm tabular-nums text-chat-text-soft">
            {iteration.editApplied
              ? `已改写${
                  typeof iteration.summaryVersion === "number"
                    ? `为 v${iteration.summaryVersion}`
                    : ""
                }${iteration.ops.length ? ` · ${iteration.ops.length} 处编辑` : ""}`
              : "本轮未改写"}
          </p>
          {iteration.ops.length ? (
            <ul className="mt-2 space-y-2">
              {iteration.ops.map((op, index) => (
                <li
                  key={`${iteration.round}-op-${index}`}
                  className="rounded-[11px] bg-chat-surface-soft px-3 py-2 text-ui-sm text-chat-text-soft"
                >
                  <p className="text-chat-text">
                    {op.action === "delete" ? "删除" : "替换"}
                    {op.reason ? ` · ${op.reason}` : ""}
                  </p>
                  {op.before ? (
                    <p className="mt-1 line-clamp-3 whitespace-pre-wrap break-words opacity-80">
                      原：{op.before}
                    </p>
                  ) : null}
                  {op.after ? (
                    <p className="mt-1 line-clamp-3 whitespace-pre-wrap break-words">
                      新：{op.after}
                    </p>
                  ) : null}
                </li>
              ))}
            </ul>
          ) : null}
        </TimelineNode>
      ) : null}
    </>
  );
}

function TimelineNode({
  icon,
  heading,
  spinning = false,
  last = false,
  children,
}: {
  icon: ReactNode;
  heading: string;
  spinning?: boolean;
  last?: boolean;
  children?: ReactNode;
}) {
  return (
    <li className={cn("relative pl-7", last ? "pb-1" : "pb-6")}>
      <span
        aria-hidden
        className="absolute left-0 top-1 flex size-[15px] items-center justify-center rounded-full border border-chat-border/60 bg-chat-surface text-chat-text-soft"
      >
        {spinning ? <Spinner className="size-3" /> : icon}
      </span>
      <p className="text-ui-base leading-snug text-chat-text">{heading}</p>
      {children ? <div className="mt-2 flex flex-col gap-2">{children}</div> : null}
    </li>
  );
}

function QueryList({ queries }: { queries: string[] }) {
  return (
    <ul className="space-y-1">
      {queries.map((query, index) => (
        <li
          key={`${query}-${index}`}
          className="flex gap-2 text-ui-sm leading-relaxed text-chat-text-soft"
        >
          <Search className="mt-1 size-3 shrink-0" strokeWidth={2} aria-hidden />
          <span className="min-w-0 break-words">{query}</span>
        </li>
      ))}
    </ul>
  );
}

/** 本轮新增来源的域名 chips：去重、超量折叠，点 chip 打开该域名首条。 */
function DomainChips({
  sources,
}: {
  sources: Array<{ title: string; url: string }>;
}) {
  const [expanded, setExpanded] = useState(false);
  const domains = useMemo(() => {
    const byHost = new Map<string, { host: string; url: string; count: number }>();
    for (const source of sources) {
      const host = hostnameFromUrl(source.url);
      if (!host) {
        continue;
      }
      const existing = byHost.get(host);
      if (existing) {
        existing.count += 1;
      } else {
        byHost.set(host, { host, url: source.url, count: 1 });
      }
    }
    return [...byHost.values()];
  }, [sources]);

  if (!domains.length) {
    return null;
  }
  const visible = expanded ? domains : domains.slice(0, MAX_DOMAIN_CHIPS);
  const hiddenCount = domains.length - visible.length;

  return (
    <div className="flex flex-wrap gap-2">
      {visible.map((domain) => {
        const clickable = isSafeBrowserUrl(domain.url, ["http:", "https:"]);
        const chipClassName =
          "inline-flex max-w-full items-center gap-2 rounded-full bg-chat-surface-muted px-3 py-1 text-ui-sm tabular-nums text-chat-text-soft";
        const body = (
          <>
            <SearchSiteIcon domain={domain.host} className="size-3.5 rounded-sm" />
            <span className="truncate">{domain.host}</span>
            {domain.count > 1 ? (
              <span className="shrink-0 text-chat-text-muted">
                ×{domain.count}
              </span>
            ) : null}
          </>
        );
        return clickable ? (
          <button
            key={domain.host}
            type="button"
            className={cn(
              chipClassName,
              "cursor-pointer transition-colors duration-[var(--duration-feedback)] hover:bg-chat-surface-soft hover:text-chat-text focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]"
            )}
            onClick={() => jumpUrl(domain.url)}
          >
            {body}
          </button>
        ) : (
          <span key={domain.host} className={chipClassName}>
            {body}
          </span>
        );
      })}
      {hiddenCount > 0 ? (
        <button
          type="button"
          className="inline-flex items-center rounded-full px-2 py-1 text-ui-sm tabular-nums text-chat-text-muted transition-colors duration-[var(--duration-feedback)] hover:text-chat-text focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]"
          onClick={() => setExpanded(true)}
        >
          再显示 {hiddenCount} 个
        </button>
      ) : expanded && domains.length > MAX_DOMAIN_CHIPS ? (
        <button
          type="button"
          className="inline-flex items-center rounded-full px-2 py-1 text-ui-sm text-chat-text-muted transition-colors duration-[var(--duration-feedback)] hover:text-chat-text focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]"
          onClick={() => setExpanded(false)}
        >
          收起
        </button>
      ) : null}
    </div>
  );
}

const DeepSearchSplitLayout = memo(DeepSearchSplitLayoutComponent);
DeepSearchSplitLayout.displayName = "DeepSearchSplitLayout";

export default DeepSearchSplitLayout;
