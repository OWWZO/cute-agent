import { useMemo } from "react";
import { Skeleton } from "@/components/ui/skeleton";
import { EmptyState } from "@/components/ui/empty-state";
import { ArrowLeft } from "lucide-react";
import { Link } from "react-router-dom";

import ChatView from "@/components/ChatView";
import type { ConversationProjectionView } from "@/conversation/data/useConversationProjection";
import { ROUTES } from "@/router/routes";
import type { FeaturedConversationDetail } from "@/services/featuredConversation";
import { toConversationHistory } from "@/utils/conversationHistory";

type FeaturedConversationDetailViewProps = {
  embedded?: boolean;
  loading: boolean;
  detail: FeaturedConversationDetail | null;
  /** 当前精品 ID；只读子 Agent 面板按父级精品授权加载子会话行。 */
  featuredId?: string;
  /** 精品会话的 canonical 行投影；由页面层加载，view 只负责渲染。 */
  projection?: ConversationProjectionView | null;
  /** 行快照读取失败：展示只读不可用态，不回退旧 replayFrames。 */
  projectionFailed?: boolean;
  onBack?: () => void;
};

const noopConversationChange = () => {};

const UNAVAILABLE_REASON_LABELS: Record<string, string> = {
  session_history_missing: "这条精品对话的历史记录已不存在",
  session_history_empty: "这条精品对话暂时没有可展示的内容",
};

function resolveUnavailableReason(detail: FeaturedConversationDetail) {
  const code = detail.contentUnavailableReason || "session_history_empty";
  return UNAVAILABLE_REASON_LABELS[code] ?? "这条精品对话暂时无法展示";
}

export function FeaturedConversationDetailView(
  props: FeaturedConversationDetailViewProps
) {
  const history = props.detail?.history;
  const conversation = useMemo(
    () => (history ? toConversationHistory(history) : null),
    [history]
  );
  const inputInfo = useMemo(
    () => ({
      message: "",
      collaborationMode:
        conversation?.collaborationMode === "cluster"
          ? ("cluster" as const)
          : ("normal" as const),
      agentKey: conversation?.mainAgentKey ?? null,
    }),
    [conversation]
  );
  const { projection, projectionFailed: failed = false } = props;
  const hasRenderableContent = Boolean(
    conversation && (conversation.runCount ?? 0) > 0
  );

  const backClassName =
    "inline-flex h-9 items-center gap-2 rounded-full border border-chat-border bg-chat-surface px-3.5 text-ui-caption font-normal text-chat-text-soft shadow-sm transition hover:text-chat-text";

  const backControl =
    props.embedded && props.onBack ? (
      <button type="button" onClick={props.onBack} className={backClassName}>
        <ArrowLeft className="h-4 w-4" />
        <span>返回精品对话</span>
      </button>
    ) : (
      <Link
        to={ROUTES.FEATURED_CONVERSATIONS}
        className={backClassName}
      >
        <ArrowLeft className="h-4 w-4" />
        <span>返回精品对话</span>
      </Link>
    );

  if (props.loading && !props.detail) {
    return (
      <div
        aria-busy="true"
        data-featured-detail-skeleton="true"
        className="h-full w-full overflow-hidden bg-chat-bg px-6 pt-16"
      >
        {/* 首次加载按正文列宽骨架占位；已有详情时切 id 保留旧正文不闪转圈。 */}
        <div aria-hidden="true" className="mx-auto max-w-[var(--container-reading)] space-y-4">
          <Skeleton className="h-8 w-1/2" />
          <Skeleton className="h-4 w-full" />
          <Skeleton className="h-4 w-11/12" />
          <Skeleton className="h-4 w-4/5" />
          <Skeleton className="h-40 w-full rounded-xl" />
          <Skeleton className="h-4 w-3/5" />
        </div>
        <span className="sr-only" role="status">加载中</span>
      </div>
    );
  }

  if (!props.detail) {
    return (
      <div className="flex h-full w-full items-center justify-center bg-chat-bg px-6">
        <EmptyState
          title="未找到对应的精品对话"
          description="这条精品对话可能已被下线或链接有误。"
          action={backControl}
        />
      </div>
    );
  }

  const detail = props.detail;

  return (
    <div className="relative flex h-full w-full flex-col overflow-hidden bg-chat-bg text-chat-text">
      <div className="pointer-events-none absolute left-4 top-4 z-20 sm:left-5 sm:top-5">
        <div className="pointer-events-auto">{backControl}</div>
      </div>

      {!detail.contentAvailable || !hasRenderableContent || failed ? (
        <div className="min-h-0 flex-1 overflow-y-auto [scrollbar-gutter:stable] px-4 pb-8 pt-16 sm:px-6">
          <div className="mx-auto max-w-[var(--container-reading)] rounded-3xl border border-dashed border-chat-border bg-chat-surface px-6 py-10 sm:px-8">
            <div className="text-ui-xl font-semibold text-chat-text">
              正文暂不可用
            </div>
            {detail.summary ? (
              <p className="mt-3 text-ui-base leading-7 text-chat-text-soft">
                {detail.summary}
              </p>
            ) : null}
            <p className="mt-4 text-ui-caption leading-6 text-chat-text-soft">
              {resolveUnavailableReason(detail)}
            </p>
          </div>
        </div>
      ) : (
        <div className="min-h-0 flex-1 overflow-hidden">
          {/* 精品详情直接复用真实历史会话视图，只关闭输入能力，并尽量把空间留给对话正文。 */}
          <ChatView
            inputInfo={inputInfo}
            product={undefined}
            conversation={conversation!}
            featuredId={props.featuredId ?? detail.featuredId}
            readOnlyProjection={projection ?? undefined}
            readOnly
            onConversationChange={noopConversationChange}
          />
        </div>
      )}
    </div>
  );
}
