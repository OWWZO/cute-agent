export function resolveChannelWatcherBindingId(
  activeChannelSession: { sessionId: string; bindingId: number } | null,
  activeView: string,
  currentSessionId: string | undefined
): number | null {
  if (!activeChannelSession || activeView !== "chat") {
    return null;
  }
  return activeChannelSession.sessionId === currentSessionId
    ? activeChannelSession.bindingId
    : null;
}
