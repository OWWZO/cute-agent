import { useRef, useState } from "react";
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
 *
 * <p>每次写入带一个单调递增序号，ActionView 上报 tab 数时回带它见过的
 * pending / 已消费序号，宿主据此只采信消费后的上报（见
 * `resolveWorkspaceTabReport`）。`awaitingSeq` 是 state 而不是 ref：
 * 它变化必须触发宿主重渲染，收起闸门 effect 才能在正确的提交里判定；
 * 用 ref 时闸门读到的可能是上一次渲染的旧值，刚打开的面板会被误收，
 * 表现为工具卡点两下才打开。</p>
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
  /** 当前意图的序号；无意图时保留最近一次序号。 */
  seq: number;
  /** 正在等待 ActionView 消费后上报的序号；0 表示没有在等。 */
  awaitingSeq: number;
};

export function useWorkspaceTabIntents(sessionKey: string) {
  const [state, setState] = useState<IntentState>({
    owner: "",
    intent: null,
    seq: 0,
    awaitingSeq: 0,
  });
  const seqRef = useRef(0);

  /** 写入一个新意图并开始等待消费后上报；返回本次序号。 */
  const open = useMemoizedFn((intent: WorkspaceOpenIntent) => {
    seqRef.current += 1;
    const seq = seqRef.current;
    setState({ owner: sessionKey, intent, seq, awaitingSeq: seq });
    return seq;
  });

  /**
   * ActionView 已消费意图：只清意图本身，继续等它上报消费后的真实
   * tab 数。清 awaiting 只能由带消费序号的上报触发
   * （`confirmTabReport`），否则收起闸门会拿消费前的旧 count 判定。
   */
  const reset = useMemoizedFn(() => {
    setState((previous) =>
      previous.intent === null && previous.owner === ""
        ? previous
        : { ...previous, owner: "", intent: null }
    );
  });

  /** 意图被主动取消（切会话 / 关工作区 / 新一轮）：意图与等待一起清。 */
  const cancel = useMemoizedFn(() => {
    setState((previous) =>
      previous.intent === null &&
      previous.owner === "" &&
      previous.awaitingSeq === 0
        ? previous
        : { owner: "", intent: null, seq: previous.seq, awaitingSeq: 0 }
    );
  });

  /** 收到带消费序号的 tab 上报：序号不旧于等待中的就结束等待。 */
  const confirmTabReport = useMemoizedFn((consumedSeq: number) => {
    setState((previous) =>
      previous.awaitingSeq === 0 || consumedSeq < previous.awaitingSeq
        ? previous
        : { ...previous, awaitingSeq: 0 }
    );
  });

  const active = state.owner === sessionKey ? state.intent : null;

  return {
    active,
    hasActive: active !== null,
    /** 当前 pending 意图的序号；无 pending 时为 0。 */
    activeSeq: active !== null ? state.seq : 0,
    awaitingSeq: state.awaitingSeq,
    open,
    reset,
    cancel,
    confirmTabReport,
  };
}
