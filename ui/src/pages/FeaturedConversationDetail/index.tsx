import { useEffect, useState } from "react";
import { useParams } from "react-router-dom";

import {
  featuredConversationApi,
  type FeaturedConversationDetail,
} from "@/services/featuredConversation";
import { buildReplayProjectionView } from "@/conversation/replay/replayProjection";
import { useConversationProjectionStore } from "@/conversation/data/conversationProjectionStore";
import type { ConversationProjectionView } from "@/conversation/data/useConversationProjection";
import { normalizeConversationSnapshot } from "@/conversation/protocol/snapshot";

import { FeaturedConversationDetailView } from "./view";

interface FeaturedConversationDetailPageProps {
  embedded?: boolean;
  featuredId?: string;
  onBack?: () => void;
}

export default function FeaturedConversationDetailPage(
  props: FeaturedConversationDetailPageProps
) {
  const params = useParams();
  const featuredId = props.featuredId || params.featuredId || "";
  const [detail, setDetail] = useState<FeaturedConversationDetail | null>(null);
  const [loading, setLoading] = useState(false);
  const [projection, setProjection] =
    useState<ConversationProjectionView | null>(null);
  const [projectionFailed, setProjectionFailed] = useState(false);

  useEffect(() => {
    // featuredId 同时支持路由参数和嵌入 props；没有 ID 时清空旧详情。
    if (!featuredId) {
      setDetail(null);
      return;
    }

    // 组件卸载或 ID 切换后忽略旧请求，避免详情闪回上一条会话。
    let disposed = false;
    setLoading(true);

    featuredConversationApi
      .detail(featuredId)
      .then((data) => {
        if (disposed) {
          return;
        }
        setDetail(data || null);
      })
      .catch((error) => {
        console.error("加载精品对话详情失败", error);
        if (disposed) {
          return;
        }
        setDetail(null);
      })
      .finally(() => {
        if (!disposed) {
          setLoading(false);
        }
      });

    return () => {
      disposed = true;
    };
  }, [featuredId]);

  /**
   * 精品正文只有一份展示事实：服务端 canonical 行快照。
   *
   * <p>先写入只读投影 store（Agent 详情面板等仍可复用），再把同一份视图
   * 交给 view；不建 SSE、不拼旧 replayFrames。</p>
   */
  useEffect(() => {
    setProjection(null);
    setProjectionFailed(false);
    const sessionId = detail?.history?.sessionId || "";
    if (!featuredId || !sessionId) {
      return;
    }
    let disposed = false;
    featuredConversationApi
      .getRows(featuredId)
      .then((raw) => {
        if (disposed) {
          return;
        }
        const snapshot = normalizeConversationSnapshot(raw);
        if (!snapshot) {
          setProjectionFailed(true);
          return;
        }
        snapshot.sessionId = sessionId;
        useConversationProjectionStore
          .getState()
          .applySnapshot(sessionId, snapshot);
        const state =
          useConversationProjectionStore.getState().sessions[sessionId];
        if (!state) {
          setProjectionFailed(true);
          return;
        }
        setProjection(buildReplayProjectionView(sessionId, state));
      })
      .catch((error) => {
        console.error("加载精品对话展示行失败", error);
        if (!disposed) {
          setProjectionFailed(true);
        }
      });
    return () => {
      disposed = true;
    };
  }, [detail?.history?.sessionId, featuredId]);

  return (
    <FeaturedConversationDetailView
      embedded={props.embedded}
      loading={loading}
      detail={detail}
      projection={projection}
      projectionFailed={projectionFailed}
      onBack={props.onBack}
    />
  );
}
