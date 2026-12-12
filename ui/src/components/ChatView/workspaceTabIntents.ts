import { useState } from "react";
import { useMemoizedFn } from "ahooks";

import type {
  OpenAgentTabPayload,
  OpenDesktopTabPayload,
  OpenSessionTabPayload,
  OpenTaskTabPayload,
} from "@/components/ActionView";
import type { ToolPreviewSource } from "@/components/Dialogue/tools/toolPreviewSource";

/**
 * 工作区“待打开”意图。
 *
 * <p>同一时刻只允许一个意图：ActionView 可能尚未挂载，父级先暂存；挂载后
 * 消费一次。旧实现用 8 个并列 state，容易同时写入两个 tab；这里收敛成判别
 * 联合，`open` 天然替换旧意图。</p>
 */
export type WorkspaceOpenIntent =
  | { kind: "file"; file: CHAT.TFile }
  | { kind: "source"; source: ToolPreviewSource }
  | { kind: "agent"; payload: OpenAgentTabPayload }
  | { kind: "agentDirectory" }
  | { kind: "session"; payload: OpenSessionTabPayload }
  | { kind: "workspaceHome" }
  | { kind: "task"; payload: OpenTaskTabPayload }
  | { kind: "desktop"; payload: OpenDesktopTabPayload };

type IntentState = {
  /** 写入意图时的会话 key；切会话后旧意图不再生效。 */
  owner: string;
  intent: WorkspaceOpenIntent | null;
};

export function useWorkspaceTabIntents(sessionKey: string) {
  const [state, setState] = useState<IntentState>({
    owner: "",
    intent: null,
  });

  const reset = useMemoizedFn(() => {
    setState({ owner: "", intent: null });
  });

  const open = useMemoizedFn((intent: WorkspaceOpenIntent) => {
    setState({ owner: sessionKey, intent });
  });

  const active = state.owner === sessionKey ? state.intent : null;

  return {
    active,
    hasActive: active !== null,
    open,
    reset,
  };
}
