import { memo, type RefObject } from "react";
import { Spinner } from "@/components/ui/spinner";
import MarkdownRenderer from "./MarkdownRenderer";
import DeepSearchSplitLayout from "./DeepSearchSourcesPanel";
import { hasDeepSearchRailData } from "@/utils/deepSearchRail";
import type { DeepSearchChapterWorkspaceModel } from "@/types/deepSearch";
import { deepSearchStopReasonLabel } from "@/utils/deepSearch";

type DeepSearchChapterPanelProps = {
  model: DeepSearchChapterWorkspaceModel;
  /** 正文滚动容器 ref，宿主用它做流式自动跟随。 */
  scrollRef?: RefObject<HTMLDivElement | null>;
};

/**
 * 章节工作区（右侧预览）。
 *
 * 先看结论——标题与章节总结像一篇文章直接读；检索来源与研究过程
 * （搜索 → 证据审查 → 编辑总结）收进右侧分栏的「来源 / 活动」双页签，
 * 点右上角链条按钮在预览区内展开，不再堆在正文下面。
 */
const DeepSearchChapterPanelComponent: CuteType.FC<DeepSearchChapterPanelProps> = ({
  model,
  scrollRef,
}) => {
  const orderLabel =
    typeof model.order === "number" && model.order > 0
      ? `第 ${model.order} 章`
      : "章节";
  const iterations = model.iterations ?? [];
  const stopLabel = deepSearchStopReasonLabel(model.stopReason);
  const hasRail = hasDeepSearchRailData(model.sources, model.activity);

  const metaParts = [
    model.sources.length ? `${model.sources.length} 条来源` : "",
    iterations.length ? `已迭代 ${iterations.length} 轮` : "",
    stopLabel,
  ].filter(Boolean);

  const article = (
    <div className="mx-auto flex w-full max-w-2xl flex-col px-1 pb-10 pt-3">
      <article>
        <p className="text-ui-caption font-semibold uppercase tracking-[0.12em] text-chat-text-soft">
          {orderLabel}
        </p>
        <h3 className="mt-1.5 text-ui-lg font-semibold leading-snug text-chat-text">
          {model.title}
        </h3>
        {metaParts.length ? (
          <p className="mt-2 text-ui-sm tabular-nums text-chat-text-muted">
            {metaParts.join(" · ")}
          </p>
        ) : null}
        <div className="mt-5">
          {model.summary ? (
            <MarkdownRenderer
              markDownContent={model.summary}
              isStreaming={Boolean(model.isStreaming)}
            />
          ) : (
            <div className="flex items-center gap-2.5 text-ui-sm text-chat-text-soft">
              <Spinner className="size-4 shrink-0" />
              <span>
                章节总结生成中
                {hasRail ? "，来源与活动可点右上角按钮查看。" : "。"}
              </span>
            </div>
          )}
        </div>
      </article>
    </div>
  );

  if (!hasRail) {
    return article;
  }
  return (
    <DeepSearchSplitLayout
      sources={model.sources}
      activity={model.activity}
      scrollRef={scrollRef}
      bodyClassName="px-[clamp(24px,6%,64px)]"
    >
      {article}
    </DeepSearchSplitLayout>
  );
};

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
      left.summaryVersion === right.summaryVersion &&
      left.activity?.stage === right.activity?.stage &&
      left.activity?.isStreaming === right.activity?.isStreaming &&
      sameIterations(left.iterations, right.iterations) &&
      sameSources(left.sources, right.sources)
    );
  }
);

DeepSearchChapterPanel.displayName = "DeepSearchChapterPanel";

export default DeepSearchChapterPanel;
