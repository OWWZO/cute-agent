import type { SessionTitleSource } from "@/services/agentConversation";

export type SessionTitleSourceLike = SessionTitleSource | string | null | undefined;

export type TitleAdoption = {
  title: string;
  titleSource: SessionTitleSource;
  adopt: boolean;
};

const TITLE_SOURCE_RANK: Record<SessionTitleSource, number> = {
  default: 0,
  first_input: 1,
  generated: 2,
  delegated: 3,
  custom: 4,
};

export function normalizeSessionTitleSource(
  source?: SessionTitleSourceLike
): SessionTitleSource {
  if (
    typeof source === "string" &&
    Object.prototype.hasOwnProperty.call(TITLE_SOURCE_RANK, source)
  ) {
    return source as SessionTitleSource;
  }
  return "default";
}

export function titleSourceRank(source?: SessionTitleSourceLike): number {
  return TITLE_SOURCE_RANK[normalizeSessionTitleSource(source)];
}

export function isPlaceholderSessionTitle(title?: string | null): boolean {
  const normalized = (title || "").trim();
  return !normalized || normalized === "新对话";
}

/**
 * 远端标题合并的唯一判定：
 * - 远端为空或仍为占位标题时永不采用，哪怕来源 rank 更高；
 * - 其余按来源 rank 高者胜；
 * - rank 相同只有本地仍是占位标题时才采用远端。
 */
export function resolveTitleAdoption(
  localTitle?: string | null,
  localSource?: SessionTitleSourceLike,
  remoteTitle?: string | null,
  remoteSource?: SessionTitleSourceLike
): TitleAdoption {
  const normalizedLocalSource = normalizeSessionTitleSource(localSource);
  const normalizedRemoteSource = normalizeSessionTitleSource(remoteSource);
  const remote = (remoteTitle || "").trim();
  if (isPlaceholderSessionTitle(remote)) {
    return {
      title: localTitle ?? "",
      titleSource: normalizedLocalSource,
      adopt: false,
    };
  }
  const adopt =
    titleSourceRank(normalizedRemoteSource) > titleSourceRank(normalizedLocalSource) ||
    (titleSourceRank(normalizedRemoteSource) ===
      titleSourceRank(normalizedLocalSource) &&
      isPlaceholderSessionTitle(localTitle));
  if (!adopt) {
    return {
      title: localTitle ?? "",
      titleSource: normalizedLocalSource,
      adopt: false,
    };
  }
  return {
    title: remote,
    titleSource: normalizedRemoteSource,
    adopt: true,
  };
}

export function shouldAdoptRemoteTitle(
  localTitle?: string | null,
  localSource?: SessionTitleSourceLike,
  remoteTitle?: string | null,
  remoteSource?: SessionTitleSourceLike
): boolean {
  return resolveTitleAdoption(localTitle, localSource, remoteTitle, remoteSource).adopt;
}

/**
 * 会话对象当前应展示的有效标题（不含产品名兜底）。
 * 生成/委派/自定义标题优先取服务端 title，其余取 chatTitle，避免旧 chatTitle 回流。
 */
export function resolveConversationDisplayTitle(conversation: {
  title?: string | null;
  chatTitle?: string | null;
  titleSource?: SessionTitleSourceLike;
}): string {
  const source = normalizeSessionTitleSource(conversation.titleSource);
  const preferServerTitle =
    source === "generated" || source === "delegated" || source === "custom";
  return preferServerTitle
    ? conversation.title || conversation.chatTitle || ""
    : conversation.chatTitle || conversation.title || "";
}
