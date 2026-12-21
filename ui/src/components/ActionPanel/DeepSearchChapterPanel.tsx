import { memo, useEffect, useState } from "react";
import {
  BookOpenText,
  ChevronDownIcon,
  ChevronRightIcon,
  ListTree,
  SearchIcon,
  SparklesIcon,
} from "lucide-react";
import MarkdownRenderer from "./MarkdownRenderer";
import SearchListRenderer from "./SearchListRenderer";
import type {
  DeepSearchChapterWorkspaceModel,
  DeepSearchIterationView,
} from "@/types/deepSearch";
import { deepSearchStopReasonLabel } from "@/utils/deepSearch";

type DeepSearchChapterPanelProps = {
  model: DeepSearchChapterWorkspaceModel;
};

/**
 * 章节工作区：上方该章检索来源列表，下方章节总结。
 */
const DeepSearchChapterPanelComponent: CuteType.FC<DeepSearchChapterPanelProps> = ({ model }) => {
  const orderLabel =
    typeof model.order === "number" && model.order > 0
      ? `第 ${model.order} 章`
      : "章节";
  const iterations = model.iterations ?? [];
  const latestRound = iterations.length
    ? iterations[iterations.length - 1].round
    : 0;
  const [openRounds, setOpenRounds] = useState<Set<number>>(
    () => new Set(latestRound ? [latestRound] : [])
  );
  // 新轮次到达时自动展开最新一轮；用户手动收起后不会被历史轮次覆盖。
  useEffect(() => {
    if (!latestRound) {
      return;
    }
    setOpenRounds((previous) => {
      if (previous.has(latestRound)) {
        return previous;
      }
      return new Set([...previous, latestRound]);
    });
  }, [latestRound]);
  const toggleRound = (round: number) => {
    setOpenRounds((previous) => {
      const next = new Set(previous);
      if (next.has(round)) {
        next.delete(round);
      } else {
        next.add(round);
      }
      return next;
    });
  };
  const stopLabel = deepSearchStopReasonLabel(model.stopReason);

  return (
    <div className="mx-auto flex h-full w-full max-w-2xl flex-col gap-6 px-1 pb-8 pt-2">
      <section>
        <div className="mb-3 flex items-center gap-2 px-1">
          <ListTree
            className="h-4 w-4 text-[var(--chat-text-muted)]"
            strokeWidth={1.75}
          />
          <p className="text-ui-sm font-medium text-[var(--chat-text-muted)]">
            本章检索来源
          </p>
        </div>
        <SearchListRenderer
          list={model.sources}
          eyebrow="章节来源"
          title="网页与文档"
          emptyTitle="暂无本章来源"
          emptyDescription="该章节还没有可展示的检索结果。"
        />
      </section>

      {iterations.length > 0 ? (
        <section>
          <div className="mb-3 flex items-center gap-2 px-1">
            <SparklesIcon
              className="h-4 w-4 text-[var(--chat-text-muted)]"
              strokeWidth={1.75}
            />
            <p className="text-ui-sm font-medium text-[var(--chat-text-muted)]">
              研究过程
            </p>
            <span className="rounded-full border border-[var(--chat-border)]/40 bg-[var(--chat-surface-muted)] px-2 py-0.5 text-ui-xs text-[var(--chat-text-muted)]">
              已迭代 {iterations.length} 轮
            </span>
          </div>
          <ol className="flex flex-col gap-2">
            {iterations.map((iteration) => (
              <IterationItem
                key={iteration.round}
                iteration={iteration}
                expanded={openRounds.has(iteration.round)}
                onToggle={() => toggleRound(iteration.round)}
              />
            ))}
          </ol>
          {stopLabel ? (
            <p className="mt-2 px-1 text-ui-xs text-[var(--chat-text-soft)]">
              {stopLabel}
            </p>
          ) : null}
        </section>
      ) : null}

      <section className="rounded-2xl border border-[var(--chat-border)]/50 bg-[var(--chat-surface)] px-4 py-4">
        <div className="mb-3 flex items-start gap-3">
          <div className="mt-0.5 flex h-10 w-10 shrink-0 items-center justify-center rounded-xl border border-[var(--chat-border)]/40 bg-[var(--chat-surface-muted)] text-[var(--chat-text-muted)]">
            <BookOpenText className="h-5 w-5" strokeWidth={1.75} />
          </div>
          <div className="min-w-0 flex-1">
            <p className="text-ui-xs font-semibold uppercase tracking-[0.12em] text-[var(--chat-text-muted)]">
              {orderLabel}
            </p>
            <h3 className="mt-1 text-ui-lg font-semibold leading-snug tracking-[-0.01em] text-[var(--chat-text)]">
              {model.title}
            </h3>
          </div>
        </div>
        {model.summary ? (
          <div className="rounded-xl bg-[var(--chat-surface-soft)] px-3 py-2">
            <MarkdownRenderer
              markDownContent={model.summary}
              isStreaming={Boolean(model.isStreaming)}
            />
          </div>
        ) : (
          <p className="text-ui-caption leading-relaxed text-[var(--chat-text-soft)]">
            章节总结生成中，可先查看上方检索来源。
          </p>
        )}
      </section>
    </div>
  );
};

function iterationSummary(iteration: DeepSearchIterationView): string {
  const parts: string[] = [];
  if (iteration.sufficient === true) {
    parts.push("证据充分");
  } else if (iteration.sufficient === false) {
    parts.push(
      iteration.gaps.length ? `发现 ${iteration.gaps.length} 个缺口` : "证据不足"
    );
  }
  if (iteration.queries.length) {
    parts.push(`补搜 ${iteration.queries.length} 个方向`);
  }
  if (iteration.editApplied === true) {
    parts.push(
      typeof iteration.summaryVersion === "number"
        ? `改写为 v${iteration.summaryVersion}`
        : "已改写"
    );
  } else if (iteration.editApplied === false) {
    parts.push("未改写");
  }
  return parts.join(" · ") || "本轮无新增动作";
}

function IterationItem({
  iteration,
  expanded,
  onToggle,
}: {
  iteration: DeepSearchIterationView;
  expanded: boolean;
  onToggle: () => void;
}) {
  return (
    <li className="overflow-hidden rounded-2xl border border-[var(--chat-border)]/50 bg-[var(--chat-surface)]">
      <button
        type="button"
        className="flex w-full items-center gap-2 px-3 py-2 text-left transition-colors hover:bg-[var(--chat-surface-muted)]"
        onClick={onToggle}
        aria-expanded={expanded}
      >
        {expanded ? (
          <ChevronDownIcon className="size-4 shrink-0 text-[var(--chat-text-muted)]" />
        ) : (
          <ChevronRightIcon className="size-4 shrink-0 text-[var(--chat-text-muted)]" />
        )}
        <span className="shrink-0 text-ui-sm font-medium text-[var(--chat-text)]">
          第 {iteration.round} 轮
        </span>
        <span className="min-w-0 truncate text-ui-xs text-[var(--chat-text-soft)]">
          {iterationSummary(iteration)}
        </span>
      </button>
      {expanded ? (
        <div className="flex flex-col gap-3 border-t border-[var(--chat-border)]/40 px-3 py-3">
          {iteration.gaps.length ? (
            <div>
              <p className="text-ui-xs font-medium text-[var(--chat-text-muted)]">
                待补缺口
              </p>
              <ul className="mt-1 list-disc space-y-0.5 pl-4 text-ui-xs text-[var(--chat-text-soft)]">
                {iteration.gaps.map((gap, index) => (
                  <li key={`${iteration.round}-gap-${index}`}>{gap}</li>
                ))}
              </ul>
            </div>
          ) : null}
          {iteration.queries.length ? (
            <div>
              <p className="text-ui-xs font-medium text-[var(--chat-text-muted)]">
                补搜方向
              </p>
              <ul className="mt-1 space-y-0.5 text-ui-xs text-[var(--chat-text-soft)]">
                {iteration.queries.map((query, index) => (
                  <li key={`${iteration.round}-query-${index}`} className="flex gap-1.5">
                    <SearchIcon className="mt-0.5 size-3 shrink-0" />
                    <span className="min-w-0 break-words">{query}</span>
                  </li>
                ))}
              </ul>
            </div>
          ) : null}
          {iteration.addedSources.length ? (
            <div>
              <p className="text-ui-xs font-medium text-[var(--chat-text-muted)]">
                新增来源
              </p>
              <ul className="mt-1 space-y-0.5 text-ui-xs text-[var(--chat-text-soft)]">
                {iteration.addedSources.map((source, index) => (
                  <li key={`${iteration.round}-source-${index}`} className="truncate">
                    {source.url ? (
                      <a
                        href={source.url}
                        target="_blank"
                        rel="noreferrer"
                        className="hover:underline"
                      >
                        {source.title}
                      </a>
                    ) : (
                      source.title
                    )}
                  </li>
                ))}
              </ul>
            </div>
          ) : null}
          {iteration.ops.length ? (
            <div>
              <p className="text-ui-xs font-medium text-[var(--chat-text-muted)]">
                编辑操作
              </p>
              <ul className="mt-1 space-y-1.5">
                {iteration.ops.map((op, index) => (
                  <li
                    key={`${iteration.round}-op-${index}`}
                    className="rounded-xl bg-[var(--chat-surface-soft)] px-2.5 py-2 text-ui-xs text-[var(--chat-text-soft)]"
                  >
                    <p className="font-medium text-[var(--chat-text)]">
                      {op.action === "delete" ? "删除" : "替换"}
                      {op.reason ? ` · ${op.reason}` : ""}
                    </p>
                    {op.before ? (
                      <p className="mt-1 line-clamp-3 whitespace-pre-wrap break-words opacity-80">
                        原：{op.before}
                      </p>
                    ) : null}
                    {op.after ? (
                      <p className="mt-0.5 line-clamp-3 whitespace-pre-wrap break-words">
                        新：{op.after}
                      </p>
                    ) : null}
                  </li>
                ))}
              </ul>
            </div>
          ) : null}
        </div>
      ) : null}
    </li>
  );
}

const sameSources = (
  left: DeepSearchChapterWorkspaceModel["sources"],
  right: DeepSearchChapterWorkspaceModel["sources"]
) => {
  if (left === right) {
    return true;
  }
  if (left.length !== right.length) {
    return false;
  }
  return left.every((item, index) => {
    const other = right[index];
    return (
      item.name === other.name &&
      item.pageContent === other.pageContent &&
      item.url === other.url &&
      item.kind === other.kind &&
      item.interactive === other.interactive &&
      item.metaLabel === other.metaLabel &&
      item.faviconUrl === other.faviconUrl &&
      item.publishedDate === other.publishedDate
    );
  });
};

/**
 * 迭代数据每帧都会重新归一化成新数组；按内容比较，避免流式时整块面板重渲染。
 */
const sameIterations = (
  left: DeepSearchChapterWorkspaceModel["iterations"],
  right: DeepSearchChapterWorkspaceModel["iterations"]
) => {
  if (left === right) {
    return true;
  }
  const leftItems = left ?? [];
  const rightItems = right ?? [];
  if (leftItems.length !== rightItems.length) {
    return false;
  }
  return leftItems.every((item, index) => {
    const other = rightItems[index];
    return (
      item.round === other.round &&
      item.sufficient === other.sufficient &&
      item.editApplied === other.editApplied &&
      item.summaryVersion === other.summaryVersion &&
      item.gaps.join("\u0001") === other.gaps.join("\u0001") &&
      item.queries.join("\u0001") === other.queries.join("\u0001") &&
      item.addedSources.length === other.addedSources.length &&
      item.ops.length === other.ops.length
    );
  });
};

/**
 * panelResolver 每次解析都会新建 model 对象；默认浅比较会击穿 memo。
 * 这里按真正影响渲染的字段比较，避免流式时整块章节面板重渲染。
 */
const DeepSearchChapterPanel = memo(
  DeepSearchChapterPanelComponent,
  (prev, next) => {
    const left = prev.model;
    const right = next.model;
    if (left === right) {
      return true;
    }
    return (
      left.title === right.title &&
      left.summary === right.summary &&
      left.order === right.order &&
      left.isStreaming === right.isStreaming &&
      left.stopReason === right.stopReason &&
      sameIterations(left.iterations, right.iterations) &&
      sameSources(left.sources, right.sources)
    );
  }
);

DeepSearchChapterPanel.displayName = "DeepSearchChapterPanel";

export default DeepSearchChapterPanel;
