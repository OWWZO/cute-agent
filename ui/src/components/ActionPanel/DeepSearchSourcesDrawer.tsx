import { memo, useEffect, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { AnimatePresence, motion, useReducedMotion } from "motion/react";
import { Link2, X } from "lucide-react";

import { SearchSiteIcon } from "@/components/SearchSiteIcon";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { cn } from "@/lib/utils";
import {
  DURATION_QUICK,
  SPRING_GENTLE,
  useEnterTransition,
  useSpring,
} from "@/lib/motion";
import type { DeepSearchCardItem } from "@/types/deepSearch";
import { jumpUrl } from "@/utils";
import { isSafeBrowserUrl } from "@/utils/fileUrl";
import { hostnameFromUrl } from "@/utils/hostname";

type DeepSearchSourcesDrawerProps = {
  sources: DeepSearchCardItem[];
  /** 入口行定位微调（如章节页抵消分组间距）；sticky 骨架由组件自带。 */
  className?: string;
};

type SourceGroup = {
  host: string;
  items: Array<{ source: DeepSearchCardItem; index: number }>;
};

/**
 * Deep Research 引用入口 + 来源侧边栏。
 *
 * 入口是报告/章节右上角 sticky 的「来源 · N」按钮；点开从右侧滑入
 * 侧边栏，按域名分组列引用（组头 favicon + 域名，条目保留全局编号，
 * 与正文里的 [1][2] 对应）。侧边栏经 portal 挂到 body，避免祖先
 * transform 让 fixed 定位失效。无来源时整件不渲染，页面零变化。
 */
const DeepSearchSourcesDrawerComponent: CuteType.FC<
  DeepSearchSourcesDrawerProps
> = ({ sources, className }) => {
  const [open, setOpen] = useState(false);
  const entryRef = useRef<HTMLButtonElement>(null);
  const closeRef = useRef<HTMLButtonElement>(null);
  const reduceMotion = useReducedMotion();
  const drawerTransition = useSpring(SPRING_GENTLE);
  const backdropTransition = useEnterTransition(DURATION_QUICK);

  const usable = useMemo(
    () => sources.filter((source) => source.url?.trim() || source.name?.trim()),
    [sources]
  );

  const groups = useMemo<SourceGroup[]>(() => {
    const byHost = new Map<string, SourceGroup>();
    usable.forEach((source, index) => {
      const host = hostnameFromUrl(source.url) || "其他来源";
      let group = byHost.get(host);
      if (!group) {
        group = { host, items: [] };
        byHost.set(host, group);
      }
      group.items.push({ source, index });
    });
    return [...byHost.values()];
  }, [usable]);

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
    const previousOverflow = document.body.style.overflow;
    document.body.style.overflow = "hidden";
    closeRef.current?.focus();
    const entry = entryRef.current;
    return () => {
      document.removeEventListener("keydown", onKeyDown);
      document.body.style.overflow = previousOverflow;
      entry?.focus();
    };
  }, [open]);

  if (!usable.length) {
    return null;
  }

  const drawer = (
    <AnimatePresence>
      {open ? (
        <>
          <motion.div
            key="deep-search-sources-backdrop"
            data-testid="deep-search-sources-backdrop"
            className="apple-overlay-scrim fixed inset-0 z-50"
            initial={{ opacity: 0 }}
            animate={{ opacity: 1 }}
            exit={{ opacity: 0 }}
            transition={backdropTransition}
            onClick={() => setOpen(false)}
            aria-hidden
          />
          <motion.aside
            key="deep-search-sources-drawer"
            data-testid="deep-search-sources-drawer"
            role="dialog"
            aria-modal="true"
            aria-label="来源"
            className="fixed inset-y-0 right-0 z-50 flex w-[min(400px,92vw)] flex-col rounded-l-[22px] border-l border-chat-border/50 bg-chat-surface shadow-xl"
            initial={reduceMotion ? { opacity: 0 } : { x: "100%" }}
            animate={reduceMotion ? { opacity: 1 } : { x: 0 }}
            exit={reduceMotion ? { opacity: 0 } : { x: "100%" }}
            transition={drawerTransition}
          >
            <div className="flex shrink-0 items-center justify-between px-5 pb-2 pt-4">
              <span className="inline-flex items-center rounded-full bg-chat-surface-muted px-3 py-1 text-ui-sm text-chat-text">
                来源
              </span>
              <button
                ref={closeRef}
                type="button"
                aria-label="关闭来源"
                className="flex size-8 items-center justify-center rounded-full text-chat-text-soft transition-colors duration-[var(--duration-feedback)] hover:bg-chat-surface-muted hover:text-chat-text focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]"
                onClick={() => setOpen(false)}
              >
                <X className="size-4" strokeWidth={2} />
              </button>
            </div>
            <div className="min-h-0 flex-1 overflow-y-auto px-5 pb-6">
              <p className="mb-4 mt-2 text-ui-base font-semibold tabular-nums text-chat-text">
                引用 · {usable.length}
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
            </div>
          </motion.aside>
        </>
      ) : null}
    </AnimatePresence>
  );

  return (
    <>
      <div
        className={cn(
          "pointer-events-none sticky top-3 z-10 flex shrink-0 justify-end",
          className
        )}
      >
        <SimpleTooltip label="来源与活动" side="bottom">
          <button
            ref={entryRef}
            type="button"
            data-testid="deep-search-sources-button"
            aria-label="来源与活动"
            aria-haspopup="dialog"
            aria-expanded={open}
            className="pointer-events-auto inline-flex h-9 items-center gap-2 rounded-full border border-chat-border/60 bg-chat-surface px-3 text-ui-sm tabular-nums text-chat-text shadow-sm transition-[background-color,transform] duration-[var(--duration-feedback)] hover:bg-chat-surface-soft active:scale-[0.98] focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)] motion-reduce:transition-none motion-reduce:active:scale-100"
            onClick={() => setOpen(true)}
          >
            <Link2 className="size-4" strokeWidth={1.75} />
            来源 · {usable.length}
          </button>
        </SimpleTooltip>
      </div>
      {typeof document !== "undefined"
        ? createPortal(drawer, document.body)
        : null}
    </>
  );
};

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

const DeepSearchSourcesDrawer = memo(DeepSearchSourcesDrawerComponent);
DeepSearchSourcesDrawer.displayName = "DeepSearchSourcesDrawer";

export default DeepSearchSourcesDrawer;
