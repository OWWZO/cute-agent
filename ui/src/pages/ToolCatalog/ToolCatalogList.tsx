import { AnimatePresence, motion } from "motion/react";
import { useListItemMotion } from "@/components/ui/content-swap";
import { SearchField } from "@/components/ui/search-field";
import { HighlightText } from "@/components/ui/highlight-text";
import { SPRING_SOFT } from "@/lib/motion";
import { usePrefersReducedMotion } from "@/hooks/usePrefersReducedMotion";
import { handleTablistKeyDown } from "@/lib/tablistKeyboard";

import type { ToolCatalogItem, ToolCategory } from "./toolCatalog";
import type { ToolCatalogFilterCategory } from "./toolCatalogModel";
import { getToolFunctionCount } from "./toolCatalogModel";
import { getToolCatalogIcon } from "./toolCatalogIcons";

const categories: Array<{ value: ToolCatalogFilterCategory; label: string }> = [
  {
    value: "all",
    label: "全部",
  },
  {
    value: "social",
    label: "社交媒体",
  },
  {
    value: "research",
    label: "搜索与研究",
  },
  {
    value: "data",
    label: "数据分析",
  },
  {
    value: "document",
    label: "文档处理",
  },
  {
    value: "browser",
    label: "浏览器",
  },
  {
    value: "creation",
    label: "内容创作",
  },
  {
    value: "media",
    label: "音视频",
  },
  {
    value: "news",
    label: "新闻资讯",
  },
  {
    value: "commerce",
    label: "购物与游戏",
  },
  {
    value: "finance",
    label: "财经",
  },
];

const categoryLabels: Record<ToolCategory, string> = {
  social: "社交媒体",
  research: "搜索与研究",
  data: "数据分析",
  document: "文档处理",
  browser: "浏览器",
  creation: "内容创作",
  media: "音视频",
  news: "新闻资讯",
  commerce: "购物与游戏",
  finance: "财经",
};

export type ToolCatalogListProps = {
  items: readonly ToolCatalogItem[];
  category: ToolCatalogFilterCategory;
  query: string;
  onCategoryChange: (category: ToolCatalogFilterCategory) => void;
  onQueryChange: (query: string) => void;
  onSelectTool: (tool: ToolCatalogItem) => void;
};

export default function ToolCatalogList({
  items,
  category,
  query,
  onCategoryChange,
  onQueryChange,
  onSelectTool,
}: ToolCatalogListProps) {
  const reduce = usePrefersReducedMotion();
  const listItem = useListItemMotion();
  const focusSearchField = () => {
    // 清筛选按钮随零结果消失，焦点回搜索框不落 body。
    requestAnimationFrame(() =>
      document
        .querySelector<HTMLInputElement>('input[aria-label="搜索工具"]')
        ?.focus()
    );
  };
  return (
    <div className="space-y-5">
      <section aria-label="工具筛选" className="space-y-3">
        <SearchField
          wrapperClassName="max-w-xl"
          value={query}
          onValueChange={onQueryChange}
          placeholder="搜索工具、功能或命令"
          aria-label="搜索工具"
          resultCount={query.trim() ? items.length : undefined}
          className="border-line bg-surface-raised focus-visible:border-action focus-visible:shadow-[var(--focus-ring)]"
        />
        <div className="flex flex-wrap gap-1.5" role="tablist" aria-label="工具分类">
          {categories.map((entry, entryIndex) => (
            <button
              key={entry.value}
              type="button"
              role="tab"
              aria-selected={category === entry.value}
              data-active={category === entry.value}
              tabIndex={category === entry.value ? 0 : -1}
              onClick={() => onCategoryChange(entry.value)}
              onKeyDown={(event) =>
                handleTablistKeyDown(event, {
                  currentIndex: entryIndex,
                  tabCount: categories.length,
                  onSelect: (index) =>
                    onCategoryChange(categories[index].value),
                })
              }
              className="workspace-admin-tab workspace-admin-tab-slider"
            >
              {category === entry.value ? (
                <motion.span
                  layoutId={reduce ? undefined : "tool-catalog-tab-indicator"}
                  className="workspace-admin-tab-indicator"
                  transition={reduce ? { duration: 0 } : SPRING_SOFT}
                  aria-hidden="true"
                />
              ) : null}
              <span className="workspace-admin-tab-content">{entry.label}</span>
            </button>
          ))}
        </div>
      </section>

      <section aria-label="工具列表">
        <div className="mb-3 flex items-center justify-between gap-3">
          <h2 className="workspace-admin-section-title">可用工具</h2>
          <span className="workspace-admin-section-meta">{items.length} 项</span>
        </div>
        {items.length > 0 ? (
          <div className="grid grid-cols-[repeat(auto-fill,minmax(min(100%,250px),1fr))] gap-3">
            <AnimatePresence initial={false} mode="popLayout">
            {items.map((tool) => {
              const Icon = getToolCatalogIcon(tool.iconKey);
              return (
                <motion.button
                  key={tool.id}
                  {...listItem()}
                  type="button"
                  aria-label={`打开工具 ${tool.title}${tool.requiresLogin === false ? "，无需登录" : ""}`}
                  onClick={() => onSelectTool(tool)}
                  className="group flex min-h-[148px] min-w-0 flex-col items-start rounded-md border border-line bg-surface-raised p-4 text-left transition-[border-color,background-color,box-shadow,transform] duration-[var(--duration-base)] hover:border-line-strong hover:bg-surface hover:-translate-y-0.5 hover:shadow-md motion-reduce:translate-none focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]"
                >
                  <span className="mb-3 inline-flex h-9 w-9 items-center justify-center rounded-md border border-action-bd bg-action-soft text-action">
                    <Icon aria-hidden="true" className="h-[18px] w-[18px]" />
                  </span>
                  <span className="flex w-full min-w-0 items-center justify-between gap-2">
                    <span className="min-w-0 truncate text-sm font-normal text-text">
                      <HighlightText text={tool.title} query={query} />
                    </span>
                    {tool.requiresLogin === false ? (
                      <span className="shrink-0 rounded-full border border-line bg-status-success-bg px-1.5 py-0.5 text-ui-xs font-normal leading-4 text-status-success-text">
                        无需登录
                      </span>
                    ) : null}
                  </span>
                  <span className="mt-1 line-clamp-2 min-h-10 w-full text-left text-ui-sm leading-5 text-text-muted">
                    <HighlightText text={tool.description} query={query} />
                  </span>
                  <span className="mt-auto flex w-full items-center justify-between gap-2 pt-3 text-ui-sm text-text-muted">
                    <span>{categoryLabels[tool.category]}</span>
                    <span>{getToolFunctionCount(tool)} 项功能</span>
                  </span>
                </motion.button>
              );
            })}
            </AnimatePresence>
          </div>
        ) : (
          <div className="workspace-admin-dashed-empty cute-empty-enter">
            <p>没有匹配的工具</p>
            {query.trim() || category !== "all" ? (
              <button
                type="button"
                onClick={() => {
                  onQueryChange("");
                  onCategoryChange("all");
                  focusSearchField();
                }}
                className="mt-2 rounded-md px-2 py-1 text-ui-sm font-normal text-chat-accent transition-colors hover:bg-fill-2"
              >
                清除筛选
              </button>
            ) : null}
          </div>
        )}
      </section>
    </div>
  );
}
