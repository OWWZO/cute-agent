import { useEffect, useRef } from "react";

import {
  agentWorkspaceApi,
  HOME_VERSION_PROBE_INTERVAL_MS,
} from "@/services/agentWorkspace";

/**
 * 预览文件新鲜度探针（阶段5，替代 workspace.watch 实时链）：
 * 预览开着时每 4 秒探 home_version，变了才通知刷新当前文件
 * （刷新时 stat 比对文件版本，没变保留 URL 命中缓存）。
 * 子 Agent 改文件同样汇总进版本号，不订阅任何 Agent 的流；
 * 关预览/页面隐藏停探针。
 */
export function useWorkspaceFilePreviewProbe(params: {
  sessionId?: string;
  relativePath?: string;
  enabled?: boolean;
  onFileChanged: (info: { invalidated: boolean }) => void;
}) {
  const sessionId = params.sessionId?.trim() || "";
  const relativePath = (params.relativePath || "").trim();
  const enabled =
    params.enabled !== false && Boolean(sessionId) && Boolean(relativePath);
  const onFileChangedRef = useRef(params.onFileChanged);
  onFileChangedRef.current = params.onFileChanged;

  useEffect(() => {
    if (!enabled) {
      return;
    }
    let cancelled = false;
    let knownVersion: number | null = null;
    const tick = async () => {
      if (cancelled || document.hidden) {
        return;
      }
      let version: number | null;
      try {
        version = await agentWorkspaceApi.probeHomeVersion(
          sessionId,
          knownVersion ?? undefined
        );
      } catch {
        return;
      }
      if (cancelled || version === null) {
        return;
      }
      const changed = knownVersion !== null && version !== knownVersion;
      knownVersion = version;
      if (changed) {
        onFileChangedRef.current({ invalidated: false });
      }
    };
    // 先拿基线，之后每 4 秒探一次。
    void tick();
    const timer = window.setInterval(() => {
      void tick();
    }, HOME_VERSION_PROBE_INTERVAL_MS);
    return () => {
      cancelled = true;
      window.clearInterval(timer);
    };
  }, [enabled, relativePath, sessionId]);
}
