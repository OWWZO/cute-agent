import {
  createContext,
  memo,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from "react";
import { motion } from "motion/react";
import { registerGenUiActionAdapters } from "@/components/genui/genUiActionBus";
import { Spinner } from "@/components/ui/spinner";
import { Expandable } from "@/components/ui/expandable";
import { HeightTransition } from "@/components/ui/height-transition";
import { SPRING_GENTLE } from "@/lib/motion";
import { useDoneHold } from "@/hooks/useDoneHold";
import GeneralInput from "@/components/GeneralInput";
import ActionView, {
} from "@/components/ActionView";
import { readWorkspaceTabState } from "@/components/ActionView/workspaceTabStateCache";
import {
  hasWorkspacePanelState,
  readWorkspacePanelState,
  updateWorkspacePanelState,
} from "@/components/ActionView/workspacePanelStateStorage";
import { subscribeSessionRunSubmitted } from "@/events/sessionEvents";
import { AgentDetailPanel } from "@/components/Dialogue/AgentDetailPanel";
import {
  toAgentToolCardModel,
  toToolCardModel,
  type AgentToolCardModel,
  type ToolCardOpenOptions,
  type ToolCardModel,
} from "@/conversation/render/toolCardModel";
import {
  mergeWorkspaceItems,
  toWorkspaceItem,
  workspaceItemsForTurns,
  type WorkspaceItem,
} from "@/conversation/render/workspaceItem";
import {
  toolPreviewRefFromModel,
  type ToolPreviewRef,
} from "@/conversation/render/toolPreviewRef";
import { SessionTimelinePreview } from "@/components/Dialogue/SessionTimelinePreview";
import {
  buildToolPreviewSource,
  type ToolPreviewIntent,
  type OpenToolPreviewHandler,
} from "@/components/Dialogue/tools/toolPreviewSource";
import { useWorkspaceTabIntents } from "./workspaceTabIntents";
import { MoonSpinner } from "@/components/ui/MoonSpinner";
import SessionTaskComposerBar from "./SessionTaskComposerBar";
import SessionQueueBar from "./SessionQueueBar";
import {
  partitionResidentTail,
  VirtualizedTurnList,
} from "./VirtualizedTurnList";
import {
  createVirtualTurnRowsStore,
  type VirtualTurnRowsStore,
} from "./virtualTurnRowsStore";
import SubAgentsPanel from "./SubAgentsPanel";
import type { AgentsPanelVariant } from "./subAgentsModel";
import {
  collectSubAgentRoster,
  mergeSubAgentProjection,
} from "@/utils/chat/subAgentRoster";
import type { ConversationSessionItem } from "@/services/agentConversation";
import {
  buildAgentPreviewIdentity,
  resolveAgentPreviewFallbackSessionId,
  resolveAgentPreviewIdentity,
} from "@/utils/chat/agentPreviewIdentity";
import FilePreview from "@/components/ActionView/FilePreview";
import type {
  WorkspaceAgentTab,
  WorkspaceSessionTab,
  WorkspaceTaskTab,
  AgentPreviewIdentity,
} from "@/components/ActionView/workspaceFiles";
import PlanComposerBar from "./PlanComposerBar";
import AskUserQuestionCard from "@/components/Dialogue/AskUserQuestionCard";
import DesktopControlCard from "@/components/Dialogue/DesktopControlCard";
import {
  DESKTOP_CONTROL_CLOSE_EVENT,
  DESKTOP_CONTROL_PREVIEW_EVENT,
  type DesktopControlCloseEventDetail,
} from "@/services/desktopControl";
import {
  resolveHitlDockFromRows,
} from "./hitlDockFromRows";
import { getProductByType } from "@/utils/constants";
import { useMemoizedFn } from "ahooks";
import { cn } from "@/lib/utils";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { confirm } from "@/components/ui/confirm-dialog";
import { toast } from "sonner";
import { sessionInboxApi } from "@/services/sessionInbox";
import { agentWorkspaceApi } from "@/services/agentWorkspace";
import ChatWorkspaceLayout from "./ChatWorkspaceLayout";
import {
  Conversation,
  ConversationContent,
  ConversationScrollButton,
  scrollToBottomAfterOwnMessage,
} from "@/components/ai-elements/conversation";
import ConversationTurnNavigator from "@/components/Dialogue/ConversationTurnNavigator";
import type { StickToBottomContext } from "use-stick-to-bottom";
import { Bot, ChartColumn, ClipboardCheck, ChevronUp, FolderOpen, PanelRightClose, PanelRightOpen } from "lucide-react";
import { useConversationStream } from "./useConversationStream";
import {
  isCanvasPublishPreviewTask,
  isPlanTask,
  isRunSqlPanelWorthy,
  isWorkspacePreviewableTask,
  resolveTaskToolName,
} from "./streamState";
import { useWorkspacePanels } from "./useWorkspacePanels";
import {
  hasWorkspaceSurface,
  resolveSessionWorkspaceOpenState,
  isWorkspaceTaskContentReady,
  resolveTaskPrimaryFile,
  resolveTaskWorkspaceTarget,
  resolveWorkspaceTabReport,
  shouldAutoFollowWorkspaceTask,
  shouldCollapseWorkspaceAfterIntent,
} from "./workspaceTabSentinel";
import {
  desktopTabKey,
  resolveWorkspaceFileByPathWithStat,
  taskTabKey,
} from "@/components/ActionView/workspaceFiles";
import {
  resolvePendingTurnQuery,
  shouldShowPendingTurn,
} from "./pendingTurn";
import {
  selectFinalReplyFirstPreviewFile,
  shouldAutoOpenFinalPreview,
} from "@/utils/workspacePreview";
import { finalAssistantRow } from "@/conversation/render/finalAssistantRow";
import {
  useConversationProjection,
  useExistingConversationProjection,
  useReadOnlyConversationProjection,
  type ConversationProjectionView,
} from "@/conversation/data/useConversationProjection";
import { ConversationTurnView } from "@/conversation/render/ConversationTurnView";
import { conversationPlanFromState } from "@/conversation/render/ConversationRowView";
import { TurnReplayContext, useTurnReplayContext } from "@/conversation/replay/TurnReplayContext";
import { TurnReplayControls } from "@/conversation/replay/TurnReplayControls";
import { useTurnReplay } from "@/conversation/replay/useTurnReplay";
import {
  resolveCanonicalRunSettled,
  resolveRunPresenceActive,
  type TurnRenderUnit,
} from "@/conversation/render/buildTurnRenderUnits";
import {
  CONVERSATION_PROTOCOL_VERSION,
  type ConversationRow,
} from "@/conversation/protocol/rows";
import { toConversationTarget } from "@/types/conversation";
import { resolveConversationDisplayTitle } from "@/utils/conversationTitle";
import { toolLabel } from "@/components/Dialogue/tools/toolMeta";
import { resolveDeepSearchReport } from "@/utils/deepSearchReport";

const HITL_KIND_LABEL: Record<string, string> = {
  ask_user: "提问",
  plan_approval: "计划审批",
  desktop_control: "桌面操作",
};

function formatHitlWaiting(createdAt: string, nowMs: number): string {
  const startMs = Date.parse(createdAt);
  if (!Number.isFinite(startMs) || nowMs <= startMs) {
    return "";
  }
  const seconds = Math.floor((nowMs - startMs) / 1000);
  if (seconds < 60) return `已等待 ${seconds} 秒`;
  const minutes = Math.floor(seconds / 60);
  if (minutes < 60) return `已等待 ${minutes} 分钟`;
  return `已等待 ${Math.floor(minutes / 60)} 小时 ${minutes % 60} 分钟`;
}

type ChatViewApi = {
  openFile: (file: CHAT.TFile) => void;
};

/** 试用次数用尽时的业务联系邮箱：集中在此，避免组件里散落硬编码。 */
/**
 * 主会话行投影开关。
 *
 * 生产环境恒为开启；只有单测环境关闭，避免渲染组件时触发真实 SSE。
 * 不再提供运行时关闭开关——旧展示链已经删除，关掉就没有任何渲染源。
 */
/**
 * 会话正文只走 canonical 行投影。
 *
 * <p>以前这里用 `MODE !== "test"` 让测试回退旧任务树，结果测试和线上看的是
 * 两套链路；旧链路删除后这个开关已无意义，保留只会掩盖回归。</p>
 */
const MAIN_SESSION_ROWS_ENABLED = true;

/**
 * 主会话首屏行投影覆盖的 run 数。长会话不再一次拉 100 个 run，
 * 超出的部分由“加载更早记录”按 run 游标逐页补齐。
 */
const MAIN_SESSION_ROWS_TAIL_RUNS = 12;

/**
 * 聊天内容的水平内边距。必须放在滚动容器**内层**（ConversationContent），
 * 而不是外层 Conversation —— use-stick-to-bottom 会在两者之间注入无类名的
 * 滚动 div，滚动条画在它身上；外层一旦有 padding，滚动条就距面板边缘 20px。
 *
 * `lg:` 以下清零沿用原移动端媒体查询规则；显式写 `px-0 md:px-0` 是为了让
 * tailwind-merge 清掉 Content 基类里的 `px-1` / `md:px-2`。
 */
function chatContentClassName(
  hasWorkspaceLayout: boolean,
  isFocusMode: boolean
): string {
  if (!hasWorkspaceLayout) {
    // 单栏与首页 composer 同宽（容器阶梯 --container-composer），
    // 转场中同一输入框不横向收缩；px-4 是窄屏边距，max-w 相应
    // 放宽 2rem 使正文列净宽仍为阶梯值，与 dock/header 左缘同轨。
    return "mx-auto w-full max-w-[calc(var(--container-composer)+2rem)] px-4 pb-6";
  }
  // 双栏与 header/dock 同一 px：普通 20、沉浸 12，三处左缘一条线。
  return isFocusMode ? "px-3" : "px-5";
}

function chatHeaderClassName(
  hasWorkspaceLayout: boolean,
  isFocusMode: boolean
): string {
  if (!hasWorkspaceLayout) {
    return "mx-auto mb-3 min-h-[36px] w-full max-w-[calc(var(--container-composer)+2rem)] px-4";
  }
  return isFocusMode ? "py-3.5 px-3" : "py-3.5 px-5";
}

function composerDockClassName(
  hasWorkspaceLayout: boolean,
  isFocusMode: boolean
): string {
  if (!hasWorkspaceLayout) {
    return "px-4 pb-5 pt-4";
  }
  return isFocusMode ? "pb-4 pt-3 px-3" : "pb-4 pt-3 px-5";
}

type Props = {
  inputInfo: CHAT.TInputInfo;
  inputDraft?: string;
  onInputDraftChange?: (draft: string) => void;
  product?: CHAT.Product;
  conversation: CHAT.ConversationHistory;
  readOnly?: boolean;
  /**
   * 只读外部投影：精品详情等入口直接给 canonical 行视图，不再建 SSE。
   * 传入时本组件只消费它，实时 hook 全部停用。
   */
  readOnlyProjection?: ConversationProjectionView;
  /** 只读入口的父级精品 ID；用于按发布状态授权子会话行读取。 */
  featuredId?: string;
  onConversationChange: (
    conversationId: string,
    nextConversation: CHAT.ConversationHistory
  ) => void;
  onInputConsumed?: () => void;
  /** 会话文件侧栏：只回传真实产物文件。 */
  onTaskListChange?: (files: CHAT.TFile[]) => void;
  sessionWorkspaceFiles?: CHAT.TFile[];
  /** workspace 清单是否已加载；加载后它是侧栏文件列表的唯一事实源。 */
  sessionWorkspaceFilesLoaded?: boolean;
  /** 按需补拉一次会话文件清单：结论卡需要匹配文件路径时触发。 */
  onEnsureSessionFiles?: () => Promise<unknown> | void;
  onTurnSettled?: () => void;
  onWorkspaceFilesSync?: (sessionId: string) => void;
  onSessionTitleChanged?: (
    sessionId: string,
    title: string,
    titleSource: import("@/services/agentConversation").SessionTitleSource
  ) => void;
  onRequestRunReplay?: (requestId: string) => Promise<unknown> | void;
  onRegisterApi?: (api: ChatViewApi | null) => void;
  onOpenTaskFiles?: () => void;
  /** 右侧面板持久化的账号 scope（与左侧文件面板同口径，Home 下发）。 */
  workspacePanelScope?: string;
  /** 沉浸模式变化：Home 用来收起/展开左侧会话栏 */
  onFocusModeChange?: (immersive: boolean) => void;
  /**
   * 首发 FLIP 窗口内的 shared layout 身份（Home 按 sessionId 下发，
   * 窗口结束即收回）。为空时底部输入框不参与 layout 动画，日常
   * 拖拽工作区 / 输入增高不被弹簧追赶。
   */
  composerFlipLayoutId?: string;
  /**
   * 首发 FLIP 落定回调：layout 动画完成即通知 Home 结束窗口
   * （摘 layoutId），不再等定时器。参数为完成 FLIP 的会话 id。
   */
  onComposerFlipComplete?: (sessionId: string) => void;
};

type TaskTabLiveState = {
  /** 当前会话全部 canonical 工具展示项。 */
  items: WorkspaceItem[];
  /** 会话级缓存：summary 隐藏 toolCall 后仍保留最后一次完整任务。 */
  itemsByKey: Map<string, WorkspaceItem>;
};

type WorkspaceSessionSnapshot = {
  files: CHAT.TFile[];
  plan?: CHAT.Plan;
  workspaceCaption: string;
  taskTabLiveState: TaskTabLiveState;
};

const MAX_KEPT_WORKSPACE_SESSIONS = 4;

const TaskTabLiveStateContext = createContext<TaskTabLiveState | null>(null);

const WorkspaceSessionActivity = memo(function WorkspaceSessionActivity({
  active,
  children,
}: {
  active: boolean;
  children: React.ReactNode;
}) {
  return (
    <div
      className={cn("h-full min-h-0 w-full", !active && "hidden")}
      aria-hidden={!active}
    >
      {children}
    </div>
  );
});

const LiveTaskTabView = memo(function LiveTaskTabView({
  tab,
  files,
}: {
  tab: WorkspaceTaskTab;
  files: CHAT.TFile[];
}) {
  const liveState = useContext(TaskTabLiveStateContext);
  const liveItem =
    liveState?.itemsByKey.get(tab.taskKey) ||
    liveState?.items.find((item) => item.key === tab.taskKey) ||
    tab.fallbackItem;
  const peerItems = useMemo(() => {
    if (!liveState) {
      return [liveItem];
    }
    const index = liveState.items.indexOf(liveItem);
    if (index < 0) {
      return [liveItem];
    }
    const start = Math.max(0, index - 4);
    const end = index + 1;
    return liveState.items.slice(start, end);
  }, [liveItem, liveState]);
  return (
    <FilePreview
      key={`task-tab-${tab.taskKey}-${tab.chapterId || "main"}`}
      item={liveItem}
      files={files}
      peerItems={peerItems}
      chapterId={tab.chapterId}
      className="h-full"
    />
  );
});

type AgentPreviewSource = {
  model: AgentToolCardModel;
  ref: ToolPreviewRef;
};

type CanonicalAgentMatch = {
  toolCallId: string;
  model: AgentToolCardModel;
  turnIndex: number;
  turn: TurnRenderUnit;
};

/**
 * Agent tab 只认 canonical `subagent` 行：`toolCallId` 是行自带的稳定身份，
 * 不再经过旧任务树分类器。父卡身份迟到时，下一次投影到达即可自动恢复。
 */
export function findAgentCardByToolCallId(
  turns: TurnRenderUnit[],
  toolCallId: string
): CanonicalAgentMatch | null {
  for (let turnIndex = turns.length - 1; turnIndex >= 0; turnIndex -= 1) {
    const turn = turns[turnIndex];
    for (const row of turn.rows) {
      if (row.kind !== "subagent") {
        continue;
      }
      if (String(row.payload?.toolCallId || "") !== toolCallId) {
        continue;
      }
      const model = toAgentToolCardModel(toToolCardModel(row));
      if (model) {
        return { toolCallId, model, turnIndex, turn };
      }
    }
  }
  return null;
}

function findLatestRunningAgentCard(
  turns: TurnRenderUnit[]
): CanonicalAgentMatch | null {
  for (let turnIndex = turns.length - 1; turnIndex >= 0; turnIndex -= 1) {
    const turn = turns[turnIndex];
    for (let rowIndex = turn.rows.length - 1; rowIndex >= 0; rowIndex -= 1) {
      const row = turn.rows[rowIndex];
      if (row.kind !== "subagent") {
        continue;
      }
      const model = toAgentToolCardModel(toToolCardModel(row));
      if (model && model.presentation.view.status === "running") {
        return {
          toolCallId: String(row.payload.toolCallId),
          model,
          turnIndex,
          turn,
        };
      }
    }
  }
  return null;
}

/**
 * 右侧 Agent tab 的唯一内容入口。
 *
 * tab 的身份来源可能是主会话，也可能是子会话面板里的孙 Agent 卡。后者不在
 * 当前主会话的行集合里，必须按 `previewIdentity.sourceSessionId` 去读
 * 对应会话的时间线；否则只能退回打开瞬间的快照，表现就是「历史身份缺失」。
 */
export const AgentPreviewTab = memo(function AgentPreviewTab({
  tab,
  currentSource,
  currentSessionId,
  readOnly = false,
  featuredId = "",
  scrollScope,
  sessionArtifactFiles,
  onChangeFile,
  onChangeTask,
  onOpenToolDiff,
  onOpenAgent,
  onOpenWorkspaceFiles,
}: {
  tab: WorkspaceAgentTab;
  currentSource: AgentPreviewSource | null;
  currentSessionId: string;
  readOnly?: boolean;
  featuredId?: string;
  scrollScope: string;
  sessionArtifactFiles?: CHAT.TFile[];
  onChangeFile: CHAT.OpenFileHandler;
  onChangeTask: (
    model: ToolCardModel,
    options?: ToolCardOpenOptions
  ) => void;
  onOpenToolDiff: OpenToolPreviewHandler;
  onOpenAgent: (
    ref: ToolPreviewRef,
    model: AgentToolCardModel,
    identity?: AgentPreviewIdentity
  ) => void;
  onOpenWorkspaceFiles?: () => void;
}) {
  const sourceSessionId = tab.previewIdentity?.sourceSessionId || "";
  const externalSource = Boolean(sourceSessionId) && sourceSessionId !== currentSessionId;
  const tabIdentity = resolveAgentPreviewIdentity({ tab });
  const replayContext = useTurnReplayContext();
  const tabSourceRequestId = tab.previewIdentity?.sourceRequestId || "";
  const replaySourceTurnId =
    replayContext?.active && sourceSessionId
      ? replayContext.turnIds[sourceSessionId]
      : undefined;
  const replaySourceRunIds =
    replayContext?.active && sourceSessionId
      ? replayContext.turnRunIds[sourceSessionId] ?? []
      : [];
  // Legacy tabs stored childRequestId as sourceRequestId; accept a match
  // against the child session's own replay turn/run ids as well.
  const tabChildSessionId = tabIdentity.childSessionId || "";
  const replayChildTurnId =
    replayContext?.active && tabChildSessionId
      ? replayContext.turnIds[tabChildSessionId]
      : undefined;
  const replayChildRunIds =
    replayContext?.active && tabChildSessionId
      ? replayContext.turnRunIds[tabChildSessionId] ?? []
      : [];
  const replaySourceMatches = Boolean(
    replaySourceTurnId &&
      (!tabSourceRequestId ||
        replaySourceTurnId === tabSourceRequestId ||
        replaySourceRunIds.includes(tabSourceRequestId) ||
        replayChildTurnId === tabSourceRequestId ||
        replayChildRunIds.includes(tabSourceRequestId))
  );
  const replaySourceProjection =
    replaySourceMatches && sourceSessionId
      ? replayContext?.projections[sourceSessionId]
      : undefined;
  const sourceProjection = useExistingConversationProjection(
    externalSource && !replaySourceProjection ? sourceSessionId : ""
  );
  const effectiveSourceProjection =
    replaySourceProjection ?? sourceProjection;
  const resolvedSource = useMemo<AgentPreviewSource | null>(() => {
    if (!externalSource && !replaySourceProjection) {
      return null;
    }
    const match = findAgentCardByToolCallId(
      effectiveSourceProjection.turns,
      tab.toolCallId
    );
    if (match) {
      return {
        model: match.model,
        ref: toolPreviewRefFromModel(match.model),
      };
    }
    return null;
  }, [
    effectiveSourceProjection.turns,
    externalSource,
    replaySourceProjection,
    tab.toolCallId,
  ]);
  const resolved = resolvedSource
    || currentSource
    || {
      model: tab.fallbackModel,
      ref: tab.previewRef,
    };
  const resolvedIdentity = resolveAgentPreviewIdentity({
    tab,
    resolvedRef: resolved.ref,
  });
  const effectiveChildSessionId =
    resolvedIdentity.childSessionId || tabIdentity.childSessionId || "";
  const readOnlyChildProjection = useReadOnlyConversationProjection(
    readOnly ? effectiveChildSessionId : "",
    Boolean(readOnly && effectiveChildSessionId),
    8,
    "full",
    readOnly ? featuredId : ""
  );

  return (
    <AgentDetailPanel
      key={`agent-tab-${tab.toolCallId}`}
      model={resolved.model}
      previewRef={resolved.ref}
      previewChildSessionId={resolvedIdentity.childSessionId}
      previewChildRequestId={resolvedIdentity.childRequestId}
      previewProjection={readOnly ? readOnlyChildProjection : undefined}
      readOnly={readOnly}
      embedded
      scrollRestoreKey={tab.key}
      scrollScope={scrollScope}
      sessionArtifactFiles={sessionArtifactFiles}
      hostSessionId={sourceSessionId || currentSessionId}
      sourceRequestId={tabSourceRequestId}
      onOpenTaskCard={onChangeTask}
      changeFile={onChangeFile}
      onOpenToolDiff={onOpenToolDiff}
      onOpenAgent={(ref, model) => {
        const agentModel = toAgentToolCardModel(model);
        if (!agentModel) {
          return;
        }
        onOpenAgent(ref, agentModel, {
          previewKind: "agent",
          ...buildAgentPreviewIdentity({
            ref,
            // Nested card: its host is this panel's child session, not the
            // outer source session; sourceRequestId is that host's replay
            // turn when replaying, never the grandchild's requestId.
            sessionId: resolvedIdentity.childSessionId || sourceSessionId,
            requestId: replayContext?.active
              ? replayContext.turnIds[
                  resolvedIdentity.childSessionId || sourceSessionId
                ]
              : undefined,
            // 从子会话面板里继续点孙 Agent 时，当前宿主是子会话，
            // 优先使用当前 tab 解析出的 childSessionId，其次才是来源会话；
            // fallback 用错会让新 tab 回外层主会话扫卡，最终表现成“历史身份缺失”。
            fallbackSessionId: resolveAgentPreviewFallbackSessionId(
              currentSessionId,
              resolvedIdentity.childSessionId || sourceSessionId
            ),
          }),
        });
      }}
      onOpenWorkspaceFiles={onOpenWorkspaceFiles}
    />
  );
});

/**
 * 导航轨包装：虚拟行位置走外部 store，只有这里订阅重渲染，
 * ChatView 根部不再被滚动帧的位置上报拖着整页重渲染。
 */
function TurnNavigatorWithVirtualRows({
  store,
  turns,
  onJumpToIndex,
  onBeforeJump,
}: {
  store: VirtualTurnRowsStore;
  turns: readonly TurnRenderUnit[];
  onJumpToIndex: (index: number) => void;
  onBeforeJump: () => void;
}) {
  const virtualRows = useSyncExternalStore(
    store.subscribe,
    store.getSnapshot,
    store.getSnapshot
  );
  return (
    <ConversationTurnNavigator
      turns={turns}
      virtualRows={virtualRows}
      onJumpToIndex={onJumpToIndex}
      onBeforeJump={onBeforeJump}
    />
  );
}

const ChatView: CuteType.FC<Props> = (props) => {
  const {
    inputInfo: inputInfoProp,
    inputDraft = "",
    onInputDraftChange,
    product,
    conversation,
    readOnly = false,
    readOnlyProjection,
    featuredId = "",
    onConversationChange,
    onInputConsumed,
    onTaskListChange,
    sessionWorkspaceFiles = [],
    sessionWorkspaceFilesLoaded = false,
    onEnsureSessionFiles,
    onTurnSettled,
    onSessionTitleChanged,
    onWorkspaceFilesSync,
    onRequestRunReplay,
    onRegisterApi,
    onOpenTaskFiles,
    workspacePanelScope = "",
    onFocusModeChange,
    composerFlipLayoutId,
    onComposerFlipComplete,
  } = props;

  const isClusterConversation = conversation.collaborationMode === "cluster";
  const mainProjectionSessionId = conversation.sessionId || conversation.id || "";
  const mainRowTailRuns = MAIN_SESSION_ROWS_TAIL_RUNS;
  const liveProjection = useConversationProjection(
    mainProjectionSessionId,
    MAIN_SESSION_ROWS_ENABLED &&
      Boolean(mainProjectionSessionId) &&
      !readOnlyProjection,
    mainRowTailRuns,
    "summary"
  );
  const mainProjection = readOnlyProjection ?? liveProjection;
  const turnReplay = useTurnReplay(mainProjectionSessionId);
  const replayRootTurn = useMemo(
    () =>
      turnReplay.active &&
      turnReplay.rootProjection &&
      turnReplay.turnId
        ? turnReplay.rootProjection.turns.find(
            (unit) => unit.turnId === turnReplay.turnId
          )
        : undefined,
    [turnReplay.active, turnReplay.rootProjection, turnReplay.turnId]
  );
  const handleReplayTurn = useMemoizedFn((turnId: string) => {
    void turnReplay.start(turnId);
  });
  const lastProjectedTurn = mainProjection.turns.at(-1);
  // 消费方只用最后一轮的 requestIds（canonicalRequestIds / 最新轮产物
  // 跟随 / activeMainRequestId）；原实现每帧对全部轮次全部行建 Set，
  // 长会话流式时是纯浪费。只算尾轮，语义不变。
  const lastProjectedTurnRequestIds = useMemo(() => {
    const unit = mainProjection.turns.at(-1);
    if (!unit) {
      return undefined;
    }
    const ids = new Set<string>();
    if (unit.runId) {
      ids.add(unit.runId);
    }
    for (const row of unit.rows) {
      if (row.runId) {
        ids.add(row.runId);
      }
    }
    return [...ids];
  }, [mainProjection.turns]);
  const activeMainRequestId =
    lastProjectedTurn?.runId || lastProjectedTurnRequestIds?.[0] || "";
  // 收口必须看账本 run 状态：工具轮之间“当前行都完成”只是展示态，
  // 不是 run 结束，否则停止按钮会在每段助手正文结束时闪没。
  // 收口只认 canonical 轮次终态，不再等 control.canStop 快照翻假——
  // canStop 迟到正是终答已出、运行态还挂约 0.8 秒的窗口（问题 2）。
  const canonicalRunSettled = resolveCanonicalRunSettled({
    ready: mainProjection.ready,
    lastTurn: lastProjectedTurn,
  });
  /**
   * 终态只由 canonical 轮次表达；这里只做状态映射，
   * 不参与“这一轮是否结束”的判断。
   */
  const canonicalRunStatus: CHAT.RunStatus | undefined = lastProjectedTurn
    ? lastProjectedTurn.status === "RUNNING"
      ? "RUNNING"
      : lastProjectedTurn.outcome === "stopped"
        ? "STOPPED"
        : lastProjectedTurn.outcome === "failed" ||
            lastProjectedTurn.outcome === "incomplete"
          ? "FAILED"
          : lastProjectedTurn.outcome === "waiting_input"
            ? "WAITING_INPUT"
            : "SUCCESS"
    : undefined;
  /**
   * 工具展示项的唯一派生：canonical `toolCall` / `subagent` 行 → `WorkspaceItem`。
   *
   * <p>Agent tab、右侧面板、自动跟随、问数阶段都从这里取，不再有第二套任务树。</p>
   */
  const workspaceItems = useMemo(
    () => workspaceItemsForTurns(mainProjection.turns),
    [mainProjection.turns]
  );
  const workspaceStreamTask = workspaceItems.at(-1);
  /** 当前（最后一）轮的工具行 id：自动跟随只认本轮任务，旧轮不抢面板。 */
  const currentTurnTaskKeys = useMemo(() => {
    const lastTurn = mainProjection.turns.at(-1);
    const keys = new Set<string>();
    for (const row of lastTurn?.rows ?? []) {
      if (row.kind === "toolCall" || row.kind === "subagent") {
        keys.add(row.rowId);
      }
    }
    return keys;
  }, [mainProjection.turns]);
  const plan = useMemo(
    () => conversationPlanFromState(mainProjection.sessionState?.plan),
    [mainProjection.sessionState?.plan]
  );
  const showAction = workspaceItems.some(isWorkspacePreviewableTask);
  const workspaceCaption =
    workspaceStreamTask?.display.kind === "text"
      ? workspaceStreamTask.display.summary || ""
      : workspaceStreamTask?.toolName || "";
  const workspaceSessionKey = conversation.sessionId || conversation.id;
  const [workspaceOpenRequested, setWorkspaceOpenRequested] = useState(false);
  /**
   * 工作区这次是自动跟随打开还是用户显式打开。自动打开不补工作区首页，
   * 内容 tab 关完就收起；显式打开的首页保留。
   */
  const [workspaceOpenOrigin, setWorkspaceOpenOrigin] = useState<
    "auto" | "explicit" | null
  >(null);
  const [workspaceHomeExplicit, setWorkspaceHomeExplicit] = useState(false);
  // 上面三份打开状态属于哪个会话。切会话首帧 effect 还没同步时，
  // 按新会话存档派生有效值，上一会话的 open 不许顶出文件树、
  // 也不许让新会话 ActionView 自动补首页标签盖掉原标签。
  const [workspaceOpenStateSessionKey, setWorkspaceOpenStateSessionKey] =
    useState("");
  const effectiveWorkspaceOpen = resolveSessionWorkspaceOpenState({
    stateSessionKey: workspaceOpenStateSessionKey,
    sessionKey: workspaceSessionKey,
    openRequested: workspaceOpenRequested,
    homeExplicit: workspaceHomeExplicit,
    origin: workspaceOpenOrigin,
    storedOpen:
      workspaceOpenStateSessionKey === workspaceSessionKey
        ? workspaceOpenRequested
        : readWorkspacePanelState(workspacePanelScope, workspaceSessionKey)
            .open,
  });
  /**
   * intent 写入后等 ActionView 在消费后上报一次真实 tab 数再判定收起，
   * 防 tab 还没上报就误收刚打开的面板。等待状态与序号都在
   * `useWorkspaceTabIntents` 的 state 里：上报带序号、只认消费后的，
   * 收起闸门读到的永远是当前提交的值，不再有 ref 竞态。
   */
  const {
    active: workspaceIntent,
    hasActive: hasWorkspaceOpenIntent,
    activeSeq: workspaceIntentSeq,
    awaitingSeq: awaitingWorkspaceTabReportSeq,
    open: openWorkspaceIntent,
    reset: resetWorkspaceIntents,
    cancel: cancelWorkspaceIntents,
    confirmTabReport: confirmWorkspaceTabReport,
  } = useWorkspaceTabIntents(workspaceSessionKey);
  /**
   * 最近使用的工作区实例。ActionView 用会话 ID 作为稳定身份，避免切回同一
   * 会话时重建 HTML iframe；超出上限的旧会话才真正释放内存。
   */
  const [workspaceActivityKeys, setWorkspaceActivityKeys] = useState<string[]>(
    []
  );
  const workspaceSnapshotsRef = useRef<Map<string, WorkspaceSessionSnapshot>>(
    new Map()
  );
  /**
   * 每个会话最后一次上报的真实 tab 数。会话切换时直接读对应的 key，
   * 避免沿用上一会话的 true/false 状态，也能在 ActionView 恢复缓存前就决定布局。
   */
  const [workspaceTabCounts, setWorkspaceTabCounts] = useState<
    Record<string, number>
  >({});
  const [workspaceOnlyHomeTabs, setWorkspaceOnlyHomeTabs] = useState<
    Record<string, boolean>
  >({});
  const workspaceHasTabs = Boolean(
    workspaceTabCounts[workspaceSessionKey] ??
      readWorkspaceTabState(workspaceSessionKey).tabs.length
  );
  /** 流式「自动跟随」已经为哪个任务自动开过 tab：同一个任务只自动开一次 */
  const lastAutoFollowTaskKeyRef = useRef("");
  /**
   * 本轮里用户是否手动关过工作区。
   *
   * 关过之后流式自动跟随不再把工作区弹回来（否则用户刚关掉，下一个工具事件就
   * 又拉开一个面板）；新一轮开始时复位。
   */
  const userClosedWorkspaceRef = useRef(false);
  /** 头部「智能体」面板形态：默认收起为胶囊，避免常驻面板遮挡消息；输入框徽标可强制展开 */
  const [agentsPanelVariant, setAgentsPanelVariant] =
    useState<AgentsPanelVariant>("mini");
  const replayPanelSessionRef = useRef("");
  useEffect(() => {
    if (!turnReplay.active) {
      replayPanelSessionRef.current = "";
      return;
    }
    const replayKey = `${mainProjectionSessionId}:${turnReplay.turnId ?? ""}`;
    if (replayPanelSessionRef.current === replayKey) {
      return;
    }
    replayPanelSessionRef.current = replayKey;
    setAgentsPanelVariant("mini");
  }, [mainProjectionSessionId, turnReplay.active, turnReplay.turnId]);
  /** 已自动开过详情 tab 的子 Agent toolCallId：同一条只自动开一次，不覆盖用户手动关闭 */
  const autoOpenedAgentRef = useRef("");
  const lastAutoOpenedDesktopControlRef = useRef("");
  const [composerDraft, setComposerDraft] = useState<string | null>(null);
  const [selectedHitlIdentity, setSelectedHitlIdentity] = useState<string | null>(null);
  const [hitlNowMs, setHitlNowMs] = useState(() => Date.now());
  /** 已送达指导的本地留痕（注入内容不进 canonical 时间线，这里补回执）。 */
  const [guidanceLines, setGuidanceLines] = useState<
    Array<{ id: number; sessionId: string; text: string; at: number }>
  >([]);
  const [guidanceOpen, setGuidanceOpen] = useState(false);
  const [disconnectSinceMs, setDisconnectSinceMs] = useState<number | null>(null);
  const [reconnectCount, setReconnectCount] = useState(0);
  const [disconnectNowMs, setDisconnectNowMs] = useState(() => Date.now());
  const prevConnectionRef = useRef<string>("idle");
  const guidanceIdRef = useRef(0);
  const addGuidanceLine = useMemoizedFn((text: string) => {
    const trimmed = text.trim();
    if (!trimmed) return;
    guidanceIdRef.current += 1;
    const id = guidanceIdRef.current;
    setGuidanceLines((previous) =>
      [
        ...previous.filter(
          (line) => line.sessionId === conversation.sessionId
        ),
        { id, sessionId: conversation.sessionId, text: trimmed, at: Date.now() },
      ].slice(-5)
    );
  });
  useEffect(() => {
    const connection = mainProjection.connection;
    const previous = prevConnectionRef.current;
    prevConnectionRef.current = connection;
    if (connection === "reconnecting" || connection === "error") {
      setDisconnectSinceMs((value) => value ?? Date.now());
      setDisconnectNowMs(Date.now());
      if (previous !== "reconnecting" && previous !== "error") {
        setReconnectCount((value) => value + 1);
      }
    } else if (connection === "live" || connection === "idle") {
      setDisconnectSinceMs(null);
      setReconnectCount(0);
    }
  }, [mainProjection.connection]);
  useEffect(() => {
    if (disconnectSinceMs === null) {
      return;
    }
    const timer = window.setInterval(
      () => setDisconnectNowMs(Date.now()),
      1_000
    );
    return () => window.clearInterval(timer);
  }, [disconnectSinceMs]);
  const inputDraftRef = useRef(inputDraft);
  inputDraftRef.current = inputDraft;
  /**
   * 没发出去的消息回填输入框；已有草稿时不覆盖，给恢复按钮让用户拍板。
   */
  const handleRestoreDraft = useMemoizedFn((text: string, reason: string) => {
    const trimmed = (text || "").trim();
    if (!trimmed) {
      toast.warning(reason);
      return;
    }
    if (!inputDraftRef.current.trim()) {
      setComposerDraft(trimmed);
      onInputDraftChange?.(trimmed);
      toast.warning(reason);
      return;
    }
    toast.warning(reason, {
      action: {
        label: "恢复到输入框",
        onClick: () => {
          setComposerDraft(trimmed);
          onInputDraftChange?.(trimmed);
        },
      },
    });
  });
  const lastTurnKeyRef = useRef("");
  const [autoSubmitMessage, setAutoSubmitMessage] = useState<{
    id: number;
    text: string;
  } | null>(null);
  const autoSubmitMessageIdRef = useRef(0);
  const {
    isLeftCollapsed,
    isRightCollapsed,
    isFocusMode,
    setIsRightCollapsed,
    toggleLeftPanel,
    collapseRightPanel,
    toggleFocusMode,
    exitFocusMode,
    handleLayoutChange,
    workspaceRef,
    groupRef,
    notifyResizeEnd,
  } = useWorkspacePanels();
  const canOpenConversationFiles = mainProjection.turns.length > 0;
  const openTaskReview = useMemoizedFn(
    (sessionId: string, requestIds: string[]) => {
      if (!sessionId) return;
      const params = new URLSearchParams({ sessionId });
      if (requestIds.length) {
        params.set("requestIds", requestIds.join(","));
      }
      // SPA 内跳转：整页刷新会重下 Home+复盘两块 chunk，看起来像一直加载。
      window.history.pushState(null, "", `/?view=task-review&${params.toString()}`);
      window.dispatchEvent(new PopStateEvent("popstate"));
    }
  );

  // 工作区的打开、任务选择和文件预览与对话流是两套生命周期。这里保留
  // conversation 的最新快照，同时允许 ActionView 尚未挂载时暂存一次文件预览。
  useEffect(() => {
    onFocusModeChange?.(isFocusMode);
  }, [isFocusMode, onFocusModeChange]);
  const actionViewRef = ActionView.useActionView();
  const lastAutoOpenedCanvasPreviewKeyRef = useRef("");
  const lastAutoOpenedSessionPreviewRef = useRef("");
  // 本轮刚流式完成、终态预览还没定位到本次交付的会话 key。
  // 清单刷新滞后时先挂起，文件到齐后由终态 effect 消费；
  // 期间右侧停着旧标签也不挡本次交付定位。
  const [pendingFinalPreviewSessionKey, setPendingFinalPreviewSessionKey] =
    useState("");
  const prevStreamLoadingRef = useRef(false);
  const workspaceFilesLoadRequestedRef = useRef("");
  const switchedDeepSearchReportRef = useRef("");
  const syncedDeepSearchReportRef = useRef("");
  const workspaceItemCacheRef = useRef<{
    sessionId: string;
    items: Map<string, WorkspaceItem>;
  }>({
    sessionId: "",
    items: new Map(),
  });
  const autoOpenedDataQueryTurnRef = useRef<{ turnKey: string; count: number }>({
    turnKey: "",
    count: 0,
  });
  const [replayLoadingIds, setReplayLoadingIds] = useState<Set<string>>(
    () => new Set()
  );
  const {
    setActiveRunState,
    loading: streamLoading,
    pendingSubmitText,
    stopActiveRun,
    stopping,
    injectActiveRun,
    pendingRoutingChoice,
    resolveRoutingChoice,
    sendMessage,
  } = useConversationStream({
    conversation,
    readOnly,
    onConversationChange,
    onPrepareStreamingWorkspace: () => {
      // 新一轮开始：清掉上一轮遗留的「待打开」意图，但**不**动已经开着的 tab
      // （用户的 tab 选择是显式操作，不该被新一轮流式冲掉）。
      // 旧的「工作区恢复自动跟随」已随「动态」伪模式删除 —— 现在只有用户点工具卡
      // 才会开任务预览 tab，新一轮不会再自动抢工作区焦点。
      cancelWorkspaceIntents();
      // 新一轮开始，「用户已关闭工作区」的记忆与自动跟随的去重键都归零 ——
      // 自动跟随按轮生效，上一轮的手动关闭不该管住下一轮。
      userClosedWorkspaceRef.current = false;
      lastAutoFollowTaskKeyRef.current = "";
      lastAutoOpenedCanvasPreviewKeyRef.current = "";
    },
    onTurnSettled: () => {
      if (workspaceSessionKey) {
        onWorkspaceFilesSync?.(workspaceSessionKey);
      }
      onTurnSettled?.();
    },
    onSessionTitleChanged,
    canonicalRunSettled,
    canonicalRunStatus,
    onRestoreDraft: handleRestoreDraft,
    canonicalRequestIds: lastProjectedTurnRequestIds,
  });

  const pendingSubmitQuery = pendingSubmitText(activeMainRequestId).trim();

  /**
   * 用户可见运行态的唯一事实源（动效批次 A）：顶栏状态点、轮次状态行、
   * 月相、停止按钮、发送↔停止、ContextMeter 翻滚全部只认
   * `runPresenceActive`，禁止再直连 streamLoading / canStop 快照。
   * 终答落账的同一帧这里翻假，各声部同帧收口。streamLoading 只保留
   * 给工作区自动跟随等流生命周期副作用，不再冒充展示事实。
   */
  const runPresenceActive = resolveRunPresenceActive({
    lastTurn: lastProjectedTurn,
    canStop: mainProjection.sessionState?.control.canStop === true,
    hasControlSnapshot: Boolean(mainProjection.sessionState?.control),
    streamLoading,
    hasPendingSubmit: pendingSubmitQuery.length > 0,
  });
  const loading = runPresenceActive;

  const requestReplay = useCallback(
    async (requestId: string) => {
      if (!onRequestRunReplay || !requestId || replayLoadingIds.has(requestId)) {
        return;
      }
      setReplayLoadingIds((previous) => {
        const next = new Set(previous);
        next.add(requestId);
        return next;
      });
      try {
        await onRequestRunReplay(requestId);
      } finally {
        setReplayLoadingIds((previous) => {
          const next = new Set(previous);
          next.delete(requestId);
          return next;
        });
      }
    },
    [onRequestRunReplay, replayLoadingIds]
  );

  useEffect(() => subscribeSessionRunSubmitted((detail) => {
    if (detail.sessionId === (conversation.sessionId || conversation.id)) {
      onTurnSettled?.();
    }
  }), [conversation.id, conversation.sessionId, onTurnSettled]);

  useEffect(() => {
    // 会话 ID 变化意味着旧的流式草稿、数据加载状态和工作区展开状态都不再
    // 属于当前会话；这里只重置本组件持有的瞬时状态，历史内容由父状态提供。
    // 右侧面板开关按会话持久化：刷新/切回会话恢复离开时的开关。
    // 无存档（从没打开过）保持关闭且不挡流式自动跟随；存档为关
    // 说明用户关过，本会话不再自动弹回。
    const storedPanel = readWorkspacePanelState(
      workspacePanelScope,
      workspaceSessionKey
    );
    setWorkspaceOpenStateSessionKey(workspaceSessionKey);
    setWorkspaceOpenRequested(storedPanel.open);
    setWorkspaceOpenOrigin(storedPanel.open ? "explicit" : null);
    // 恢复打开等价于显式打开首页：预览 stat 回来前 tab 数为 0，
    // 不能被「无内容收起」闸门误关并把存档改回关闭。
    setWorkspaceHomeExplicit(storedPanel.open);
    setIsRightCollapsed(false);
    // 「待打开」意图都是**瞬时**的，不跨会话 —— 流式自动跟随会写文件意图，
    // 不清掉的话切会话时可能把上一个会话的文件带过来。
    cancelWorkspaceIntents();
    // ActionView 实例会保活；切回已有工作区的会话时，从 tab 缓存恢复面板状态。
    userClosedWorkspaceRef.current =
      hasWorkspacePanelState(workspacePanelScope, workspaceSessionKey) &&
      !storedPanel.open;
    lastAutoFollowTaskKeyRef.current = "";
    lastAutoOpenedCanvasPreviewKeyRef.current = "";
    lastAutoOpenedSessionPreviewRef.current = "";
    lastAutoOpenedDesktopControlRef.current = "";
    autoOpenedDataQueryTurnRef.current = { turnKey: "", count: 0 };
  }, [
    cancelWorkspaceIntents,
    setIsRightCollapsed,
    workspacePanelScope,
    workspaceSessionKey,
  ]);

  useEffect(() => {
    if (!workspaceSessionKey) return;
    setWorkspaceActivityKeys((previous) => {
      if (previous.includes(workspaceSessionKey)) {
        return previous;
      }
      // 保持首次访问顺序稳定。把当前会话移到数组首位会在 DOM 里重排节点，
      // iframe 一旦被移动就会重新加载，恰好抵消保活效果。
      return [...previous, workspaceSessionKey].slice(
        -MAX_KEPT_WORKSPACE_SESSIONS
      );
    });
  }, [workspaceSessionKey]);

  useEffect(() => {
    const retained = new Set(workspaceActivityKeys);
    if (workspaceSessionKey) retained.add(workspaceSessionKey);
    for (const key of workspaceSnapshotsRef.current.keys()) {
      if (!retained.has(key)) {
        workspaceSnapshotsRef.current.delete(key);
      }
    }
  }, [workspaceActivityKeys, workspaceSessionKey]);

  // 任务预览 tab 不需要在这里「刷新快照」：tab 只存 `taskKey`，实时任务由
  // `renderTaskTab` 在渲染时从 canonical `WorkspaceItem` 回找。

  const openRightWorkspace = useMemoizedFn(
    (origin: "auto" | "explicit" = "explicit") => {
      // 用户显式打开 → 解除「本轮已手动关闭」的记忆，自动跟随可以重新生效。
      // 自动跟随打开不解除：它只在没手动关过时才会走到这里。
      if (origin === "explicit") {
        userClosedWorkspaceRef.current = false;
      } else {
        setWorkspaceHomeExplicit(false);
      }
      setWorkspaceOpenStateSessionKey(workspaceSessionKey);
      setWorkspaceOpenOrigin(origin);
      setWorkspaceOpenRequested(true);
      updateWorkspacePanelState(workspacePanelScope, workspaceSessionKey, {
        open: true,
      });
      setIsRightCollapsed(false);
    }
  );

  /**
   * 收起整个工作区（用户点关闭 / 工作区首页成为唯一 tab 后被关闭）。
   *
   * 收起保留已打开的 tab 缓存，重新展开时恢复；同时记下「用户手动关过」，
   * 本轮内流式自动跟随不再把工作区弹回来。
   */
  const collapseWorkspace = useMemoizedFn(() => {
    userClosedWorkspaceRef.current = true;
    updateWorkspacePanelState(workspacePanelScope, workspaceSessionKey, {
      open: false,
    });
    setWorkspaceOpenStateSessionKey(workspaceSessionKey);
    setWorkspaceOpenRequested(false);
    setWorkspaceOpenOrigin(null);
    setWorkspaceHomeExplicit(false);
    cancelWorkspaceIntents();
    collapseRightPanel();
  });

  /**
   * 点工具卡文件名 chip 的统一入口（Stage 4）。
   *
   * 一律在侧栏 ActionView 里**新增 / 切换一个 tab**（patch、文件、子智能体详情
   * 共用同一条 tab 栏，对齐 ZCode），而不是替换右侧单一面板 —— 这样从子智能体
   * 详情里点文件不会再顶掉详情，也不需要「返回子 Agent」这条回退路径。
   */
  const openToolDiffPanel = useMemoizedFn(
    async (
      model: ToolCardModel,
      fileIndex?: number,
      intent: ToolPreviewIntent = "detail"
    ) => {
      const request = buildToolPreviewSource(model, fileIndex, intent);
      if (!request) return;

      setActiveRunState({
        status: canonicalRunStatus,
      });

      // 工具卡上的文件只要能映射到真实会话产物，就打开完整文件 tab。
      // 子 Agent 的源码 tab 没有独立的工作区挂载上下文，曾经表现为点文件后
      // 仍停在子 Agent 预览；统一走文件 tab 后，主/子 Agent 行为一致。
      // 点文件名 chip 才是「打开这个文件」；点内联展开按钮看的是片段 / 差异，
      // 不能并进整文件 tab，否则两类点击又变成同一个结果。
      const wantsFile =
        intent === "file" &&
        (request.source.type === "text" || request.source.type === "file");
      openRightWorkspace();
      // 内存目录没命中不代表文件不存在：按精确路径向服务端 stat，
      // 不再为了点一个文件去刷新整棵工作区文件树。
      const artifact = wantsFile
        ? await resolveWorkspaceFileByPathWithStat(
          sessionArtifactFiles,
          request.path,
          (relativePath) =>
            agentWorkspaceApi.statFile(workspaceSessionKey, relativePath),
          { attempts: 3, retryDelayMs: 180 }
        )
        : undefined;
      if (artifact && !artifact.missing) {
        changeFile(artifact);
        return;
      }

      // `source` 是 file 且能映射到会话产物时，ActionView 会把它并进同 key 的文件
      // tab；否则作为独立 source tab 打开。
      openWorkspaceIntent({ kind: "source", source: request });
    }
  );

  /**
   * 打开一个子智能体的详情 tab（时间线工具卡 / 右上角「智能体」面板 / 目录共用）。
   *
   * 子智能体详情从「独占面板」改为「工作区 tab」：与文件预览同一套挂载机制，
   * 多个子智能体可以并存、可来回切，不会再互相顶掉。
   */
  const openAgentPanel = useMemoizedFn(
    (
      ref: ToolPreviewRef,
      model: ToolCardModel,
      identityOverride?: AgentPreviewIdentity,
      origin: "auto" | "explicit" = "explicit"
    ) => {
      const toolCallId = ref.toolCallId || ref.rowId;
      if (!toolCallId) {
        return;
      }
      const agentModel = toAgentToolCardModel(model);
      if (!agentModel) {
        return;
      }
      const openIdentity = buildAgentPreviewIdentity({
        ref,
        sessionId: conversation.sessionId,
        // sourceRequestId identifies the host turn that dispatched the
        // card. Storing ref.childRequestId here made replay matching fail
        // and the panel fell back to the finished live child session.
        requestId:
          identityOverride?.sourceRequestId ||
          (turnReplay.active ? turnReplay.turnId ?? undefined : undefined),
        fallbackSessionId: conversation.sessionId,
      });
      const display = agentModel.presentation.view;
      const previewIdentity: AgentPreviewIdentity = {
        previewKind: "agent",
        ...openIdentity,
        toolCallId: toolCallId || openIdentity.toolCallId,
        ...identityOverride,
      };
      openWorkspaceIntent({
        kind: "agent",
        payload: {
          toolCallId,
          title: display.description || display.subagentType || "子智能体",
          subagentType: display.subagentType,
          runInBackground: display.runInBackground,
          previewIdentity,
          previewRef: ref,
          fallbackModel: agentModel,
        },
      });
      if (origin === "explicit" && ref.childSessionId) {
        // Clicking a sub-agent card during replay rewinds the shared
        // clock to its dispatch point so the panel streams the child.
        turnReplay.seekToChildStart(ref.childSessionId);
      }
      openRightWorkspace(origin);
      setActiveRunState({
        status: canonicalRunStatus,
      });
    }
  );

  /** 打开子智能体目录 tab（右上角「智能体」面板页脚 / 徽标入口） */
  const openSubAgentDirectory = useMemoizedFn(() => {
    openWorkspaceIntent({ kind: "agentDirectory" });
    openRightWorkspace();
  });

  /** 会话树节点点击：打开独立的会话轨迹 tab，不再伪装成 Agent 派发卡。 */
  const openSessionPreview = useMemoizedFn(
    (session: ConversationSessionItem) => {
      if (!session.sessionId) {
        return;
      }
      openWorkspaceIntent({
        kind: "session",
        payload: {
          sessionId: session.sessionId,
          title: session.title || session.latestQueryText || "会话预览",
        },
      });
      openRightWorkspace();
    }
  );

  /** 头部展开按钮：有旧 tab 就恢复，没有则打开工作区首页。 */
  const openWorkspaceFromHeader = useMemoizedFn(() => {
    const cachedHasTabs =
      readWorkspaceTabState(workspaceSessionKey).tabs.length > 0;
    if (workspaceHasTabs || cachedHasTabs) {
      openRightWorkspace();
      return;
    }
    setWorkspaceHomeExplicit(true);
    openWorkspaceIntent({ kind: "workspaceHome" });
    openRightWorkspace();
  });

  /**
   * 解析任务主产物（artifacts / table / deep_search 报告共用）。
   *
   * deep_search 报告文件不在 item 里，由 `deepSearchReport` 按 rowId
   * 匹配后喂给纯函数；其余链路只认 item 声明的路径经 catalog 归一。
   * `deepSearchReport` 在下方才声明，这里是点击时才执行的闭包引用，
   * 渲染完成前不会被调用。
   */
  const resolvePrimaryFileForItem = useMemoizedFn((item: WorkspaceItem) => {
    const reportFile =
      deepSearchReport?.rowId === item.key
        ? deepSearchReport.file ||
          sessionWorkspaceFiles.find(
            (candidate) =>
              candidate.name === deepSearchReport.fileName ||
              candidate.originFileName === deepSearchReport.fileName ||
              candidate.relativePath === deepSearchReport.fileName
          )
        : undefined;
    return resolveTaskPrimaryFile({
      item,
      catalogFiles: sessionWorkspaceFiles,
      deepSearchReportFile: reportFile,
    });
  });

  /**
   * 点工具卡 → 打开右侧预览，目标判定与流式自动跟随共用
   * `resolveTaskWorkspaceTarget`：
   *
   * - 有可预览的主产物 → 直接开**文件 tab**，与点卡下图片 / 文件走
   *   同一个身份键，天然只有一个 tab（旧实现永远开任务 tab，再点
   *   图片又开文件 tab，同一生成图出现两个标签页）；
   * - 无主产物 / run_sql 问数面板 / 深搜过程与章节 → 任务 tab，
   *   payload 带 `primaryFileKey` 记录主产物身份，之后开同文件 tab
   *   时靠 `upsertWorkspaceTab` 跨类型顶替，不并存。
   *
   * 返回是否真的打开了预览：没有右侧预览内容的工具返回 false，
   * ToolRow 行头回退为展开详情，而不是变成死点击。
   */
  const changeTask = useMemoizedFn((
    model: ToolCardModel,
    options?: ToolCardOpenOptions
  ): boolean => {
    const item = toWorkspaceItem(model);
    // 只允许有真实右侧预览内容的工具打开任务 tab；MCP 原始结果留在工具卡里。
    if (!isWorkspacePreviewableTask(item)) {
      return false;
    }
    const chapterTitle =
      options?.chapterId && model.presentation.kind === "deep_search"
        ? model.presentation.view?.chapters?.find(
            (chapter, index) =>
              (chapter.chapterId ||
                chapter.title ||
                `chapter-${index + 1}`) === options.chapterId
          )?.title
        : undefined;
    const defaultTitle =
      model.presentation.kind === "deep_search"
        ? model.presentation.view?.stage === "report"
          ? "研究报告"
          : "深度研究"
        : toolLabel(item.toolName) || "任务";
    const primary = resolvePrimaryFileForItem(item);
    const target = options?.chapterId
      ? "task"
      : resolveTaskWorkspaceTarget({
          messageType:
            model.presentation.kind === "deep_search"
              ? "deep_search"
              : undefined,
          resultMessageType:
            model.presentation.kind === "deep_search"
              ? model.presentation.view?.stage || primary.deepSearchStage
              : undefined,
          toolName: resolveTaskToolName(item),
          hasPrimaryFile: Boolean(primary.file),
        });
    if (target === "file" && primary.file) {
      changeFile(primary.file);
      return true;
    }
    openWorkspaceIntent({
      kind: "task",
      payload: {
        taskKey: item.key,
        title: options?.chapterId
          ? `章节：${chapterTitle || options.chapterTitle || "详情"}`
          : defaultTitle,
        item,
        // 章节 tab 与报告文件 tab 是两种视图，允许并存，不带主产物身份。
        primaryFileKey: options?.chapterId
          ? undefined
          : primary.primaryFileKey,
        chapterId: options?.chapterId,
      },
    });
    openRightWorkspace();
    return true;
  });

  const changeFile = useMemoizedFn(
    (file: CHAT.TFile, origin: "auto" | "explicit" = "explicit") => {
      // 只打开右侧预览 tab；左侧文件管理仅由「查看当前会话的文件」入口进入
      openRightWorkspace(origin);
      // 只写父级 intent，由当前会话自己的 ActionView 消费。不能在会话切换的
      // 提交间隙直接写 ActionView ref：那一刻 ref 仍可能指向上一个会话的工作区。
      openWorkspaceIntent({ kind: "file", file });
    }
  );

  useEffect(() => {
    if (!streamLoading || !workspaceStreamTask) {
      return;
    }
    if (!isCanvasPublishPreviewTask(workspaceStreamTask)) {
      return;
    }
    const displayPath = workspaceStreamTask.files[0]?.path;
    if (!displayPath) {
      return;
    }
    const key = workspaceStreamTask.key || displayPath;
    if (!key || lastAutoOpenedCanvasPreviewKeyRef.current === key) {
      return;
    }
    lastAutoOpenedCanvasPreviewKeyRef.current = key;
    const file = sessionWorkspaceFiles.find(
      (candidate) =>
        (candidate.relativePath || candidate.name) === displayPath
    );
    if (file) {
      changeFile(file, "auto");
    }
  }, [changeFile, sessionWorkspaceFiles, streamLoading, workspaceStreamTask]);

  // 流式完成边沿：挂起一次终态定位。历史进入（没经历流式）不挂起，
  // 保持「已有标签不抢面板」；本轮刚完成则必须定位本次交付。
  useEffect(() => {
    const wasStreaming = prevStreamLoadingRef.current;
    prevStreamLoadingRef.current = streamLoading;
    if (streamLoading) {
      setPendingFinalPreviewSessionKey("");
    } else if (wasStreaming && workspaceSessionKey) {
      setPendingFinalPreviewSessionKey(workspaceSessionKey);
    }
  }, [streamLoading, workspaceSessionKey]);

  /**
   * 终态 / 历史会话进入时，展开最新一轮最终回复文件块的第一个文件。
   *
   * 没有文件块就不展开，不回退最后一个工具产物。进入会话即定位
   * 该会话交付：存档旧标签保留在标签条、选中落到交付文件，不再
   * 停在存档旧选中；同一会话+轮次只定位一次，用户手动切走不拉
   * 回。用户手动关过工作区或实时流式时不抢，清单未刷新到交付
   * 文件时挂起等下一次清单到达。
   */
  useEffect(() => {
    if (
      !workspaceSessionKey ||
      !sessionWorkspaceFiles.length ||
      !shouldAutoOpenFinalPreview({
        streamLoading,
        hasTabs: workspaceHasTabs,
        userClosedWorkspace: userClosedWorkspaceRef.current,
        justFinishedPending:
          pendingFinalPreviewSessionKey === workspaceSessionKey,
      })
    ) {
      return;
    }
    const finalText = lastProjectedTurn
      ? finalAssistantRow(lastProjectedTurn)?.payload.text
      : undefined;
    const file = selectFinalReplyFirstPreviewFile(
      finalText,
      sessionWorkspaceFiles
    );
    if (!file) {
      return;
    }
    const fileKey =
      file.resourceKey || file.relativePath || file.url || file.name;
    const intentKey = `${workspaceSessionKey}::${lastProjectedTurn?.turnId || ""}::${fileKey}`;
    if (lastAutoOpenedSessionPreviewRef.current === intentKey) {
      return;
    }
    lastAutoOpenedSessionPreviewRef.current = intentKey;
    setPendingFinalPreviewSessionKey("");
    changeFile(file, "auto");
  }, [
    changeFile,
    lastProjectedTurn,
    pendingFinalPreviewSessionKey,
    sessionWorkspaceFiles,
    streamLoading,
    userClosedWorkspaceRef,
    workspaceHasTabs,
    workspaceSessionKey,
  ]);

  useEffect(() => {
    onRegisterApi?.({ openFile: changeFile });
    return () => onRegisterApi?.(null);
  }, [changeFile, onRegisterApi]);

  const closeMobileWorkspace = useMemoizedFn(() => {
    // 手动关闭必须清掉 pending：否则下一次 ActionView 挂载会把这条旧意图
    // 再消费一遍，工作区「自己」又弹回来。
    cancelWorkspaceIntents();
    collapseWorkspace();
    if (isFocusMode) {
      exitFocusMode();
    }
  });

  const closeActionView = useMemoizedFn(() => {
    if (isFocusMode) {
      exitFocusMode();
      return;
    }
    cancelWorkspaceIntents();
    collapseWorkspace();
  });

  useEffect(() => {
    if (readOnly) {
      return;
    }
    if (inputInfoProp.message?.length !== 0) {
      sendMessage(inputInfoProp);
      onInputConsumed?.();
    }
  }, [inputInfoProp, onInputConsumed, readOnly, sendMessage]);

  const handleUndoLastTurn = useMemoizedFn(() => {
    if (loading || !mainProjection.ready) {
      return;
    }
    const lastTurn = mainProjection.turns[mainProjection.turns.length - 1];
    const requestId =
      lastTurn?.userInput?.runId ||
      lastTurn?.header?.runId ||
      lastTurn?.runId;
    const query =
      lastTurn?.userInput?.kind === "userInput"
        ? lastTurn.userInput.payload.text ?? ""
        : "";
    if (!requestId) {
      toast.warning("当前没有可撤销的轮次");
      return;
    }
    confirm({
      title: "撤销上一轮对话？",
      content:
        "将从会话账本中撤销最后一轮，并把你的问题填回输入框；刷新后也不会再出现。",
      okText: "撤销",
      cancelText: "取消",
      onOk: async () => {
        try {
          const result = await sessionInboxApi.rewind(
            conversation.sessionId,
            requestId
          );
          if (result?.rewound !== true) {
            toast.warning(result?.message || "撤销失败，请稍后重试");
            return;
          }
          if (query) {
            setComposerDraft(query);
            onInputDraftChange?.(query);
          }
          mainProjection.reload();
        } catch (error) {
          toast.error(error instanceof Error ? error.message : "撤销失败");
        }
      },
    });
  });

  const clearComposerDraft = useMemoizedFn(() => {
    setComposerDraft(null);
  });

  const currentProduct = useMemo(() => {
    return getProductByType(conversation.productType || product?.type);
  }, [conversation.productType, product?.type]);

  /**
   * 会话文件只来自 workspace 清单（服务端产物索引），不再从任务树里聚合。
   * 清单还没到达时保持空数组，侧栏显示加载态，而不是拿工具卡快照冒充。
   */
  const sessionFileTasks = sessionWorkspaceFiles;
  const sessionArtifactFiles = sessionWorkspaceFiles;

  const deepSearchReportNameRef = useRef<{
    sessionId: string;
    name: string;
  } | null>(null);
  const deepSearchReport = useMemo(
    () =>
      resolveDeepSearchReport({
        rows: mainProjection.rows || [],
        workspaceFiles: sessionWorkspaceFiles,
        sessionId: workspaceSessionKey || "",
        rememberedName:
          deepSearchReportNameRef.current?.sessionId === workspaceSessionKey
            ? deepSearchReportNameRef.current.name
            : undefined,
      }),
    [mainProjection.rows, sessionWorkspaceFiles, workspaceSessionKey]
  );
  useEffect(() => {
    if (!workspaceSessionKey || !deepSearchReport?.fileName) {
      return;
    }
    deepSearchReportNameRef.current = {
      sessionId: workspaceSessionKey,
      name: deepSearchReport.fileName,
    };
  }, [deepSearchReport?.fileName, workspaceSessionKey]);
  const deepSearchReportFileName = deepSearchReport?.fileName;

  useEffect(() => {
    // 侧栏「会话文件」消费会话级产物清单，而非当前轮工具输出
    onTaskListChange?.(sessionFileTasks || []);
  }, [sessionFileTasks, onTaskListChange]);

  useEffect(() => {
    if (
      !workspaceSessionKey ||
      sessionWorkspaceFilesLoaded ||
      !mainProjection.hasRows
    ) {
      return;
    }
    if (workspaceFilesLoadRequestedRef.current === workspaceSessionKey) {
      return;
    }
    workspaceFilesLoadRequestedRef.current = workspaceSessionKey;
    void onEnsureSessionFiles?.();
  }, [
    mainProjection.hasRows,
    onEnsureSessionFiles,
    sessionWorkspaceFilesLoaded,
    workspaceSessionKey,
  ]);

  /**
   * DeepSearch 报告上传成功后，工具行自带产物预览 URL；此时主动把右侧预览
   * 切到最新报告，不完全依赖会话工作区文件清单或用户手动展开轨迹。
   */
  useEffect(() => {
    if (!deepSearchReport || !workspaceSessionKey) {
      return;
    }
    const reportKey = `${workspaceSessionKey}:${deepSearchReport.rowId}:${deepSearchReport.fileName}`;
    const workspaceFile = deepSearchReportFileName
      ? sessionWorkspaceFiles.find(
          (candidate) =>
            candidate.name === deepSearchReportFileName ||
            candidate.originFileName === deepSearchReportFileName ||
            candidate.relativePath === deepSearchReportFileName
        )
      : undefined;
    const file = deepSearchReport.file || workspaceFile;
    if (!file) {
      if (syncedDeepSearchReportRef.current !== reportKey) {
        syncedDeepSearchReportRef.current = reportKey;
        onWorkspaceFilesSync?.(workspaceSessionKey);
      }
      return;
    }
    const fileKey = `${reportKey}:${file.version || file.modifiedAt || file.size || file.url}`;
    if (switchedDeepSearchReportRef.current === fileKey) {
      return;
    }
    switchedDeepSearchReportRef.current = fileKey;
    actionViewRef.current?.closeWorkspaceTab(
      taskTabKey(deepSearchReport.rowId)
    );
    changeFile(file, "auto");
  }, [
    actionViewRef,
    changeFile,
    deepSearchReport,
    deepSearchReportFileName,
    onWorkspaceFilesSync,
    sessionWorkspaceFiles,
    workspaceSessionKey,
  ]);

  /**
   * StickToBottom 的 context：消息导航跳转前要 `stopScroll()` 解锁吸底，
   * 否则跳转后会被吸底逻辑拉回底部（`plans/030` 风险 R1）。
   */
  const conversationContextRef = useRef<StickToBottomContext | null>(null);

  /**
   * 自己发的消息无条件回到底部：发送、注入转新 run、重试、继续四个
   * 入口统一走这里。乐观行追加后的下一帧 instant 滚底并重新吸底，
   * 不再依赖「已贴底才跟随」——上翻看历史时发消息也必须贴底。
   */
  const sendAndScrollToBottom = useMemoizedFn(
    (info: Parameters<typeof sendMessage>[0]) => {
      sendMessage(info);
      const context = conversationContextRef.current;
      if (context) {
        scrollToBottomAfterOwnMessage(context.scrollToBottom);
      }
    }
  );

  /**
   * busy 只认账本派生 `runPresenceActive`；`control.canStop` 降级为
   * 「停止/注入此刻可不可用」的可用性信号。canStop 快照迟到（终答后
   * 仍为 true）时停止按钮必须先随账本终态撤下，不能反过来把 busy
   * 拉回运行态（动效审计问题 2）。
   */
  const authoritativeControl = mainProjection.sessionState?.control;
  const authoritativeCanStop = authoritativeControl?.canStop === true;
  const sessionBusy = runPresenceActive;
  const canStopRun = runPresenceActive && authoritativeCanStop;
  const stopAuthoritativeRun = useMemoizedFn(() => {
    if (!canStopRun) {
      return;
    }
    void stopActiveRun();
  });
  /** 长时间无新进展时「注入指导」：聚焦主输入框；审批期间不允许发消息，不聚焦。 */
  const focusInjectInput = useMemoizedFn(() => {
    if (hitlDockSlot !== "composer") {
      return;
    }
    document
      .querySelector<HTMLTextAreaElement>('[data-composer-dock="true"] textarea')
      ?.focus();
  });
  const requestAutoSubmitMessage = useMemoizedFn((text: string) => {
    setAutoSubmitMessage({
      id: ++autoSubmitMessageIdRef.current,
      text,
    });
  });
  useEffect(() => {
    registerGenUiActionAdapters({
      sendMessage: readOnly
        ? () => {}
        : (payload) => requestAutoSubmitMessage(payload.content),
    });
  }, [readOnly, requestAutoSubmitMessage]);
  const consumeAutoSubmitMessage = useMemoizedFn(() => {
    setAutoSubmitMessage(null);
  });

  /**
   * 子智能体名册（同步 + 后台）。
   *
   * 右上角「智能体」面板、右侧工作区「子智能体目录」tab、输入框徽标三处同源，
   * 保证「面板里有、目录里没有」这类割裂不会出现。
   */
  const subAgentRoster = useMemo(
    () =>
      mergeSubAgentProjection(
        collectSubAgentRoster(mainProjection.turns, mainProjectionSessionId),
        mainProjection.sessionState?.subagents,
        mainProjectionSessionId
      ),
    [
      mainProjection.sessionState?.subagents,
      mainProjection.turns,
      mainProjectionSessionId,
    ]
  );
  const subAgentCount = subAgentRoster.length;
  const subAgentRunningCount = subAgentRoster.filter(
    (item) => item.state === "run"
  ).length;

  /**
   * 子智能体详情 tab 的内容（render prop 给 ActionView）。
   *
   * ActionView 只存身份（toolCallId），**实时父卡在这里解析** —— 流式过程中
   * 父卡每秒在变，把快照存进 tab 会让详情面板停在打开那一刻。
   * 父卡找不到（历史裁剪 / 后台子 Agent 老会话）时回退 tab 里的兜底快照。
   */
  const renderAgentTab = useCallback(
    (tab: WorkspaceAgentTab) => {
      const match = findAgentCardByToolCallId(
        mainProjection.turns,
        tab.toolCallId
      );
      const source: AgentPreviewSource | null =
        match
          ? {
              model: match.model,
              ref: toolPreviewRefFromModel(match.model),
            }
          : null;
      // 身份解析的范围必须覆盖「打开 tab 时的快照 + 当前卡 + 兜底卡」，
      // 不能用「主会话行里扫不到」直接判历史身份缺失：
      // 孙 Agent 的派发卡只存在于子会话，主会话本来就扫不到。
      // 子会话来源的读取在 AgentPreviewTab 内完成，空态由详情面板区分。
      return (
        <AgentPreviewTab
          key={`agent-preview-${tab.toolCallId}`}
          tab={tab}
          currentSource={source}
          currentSessionId={conversation.sessionId}
          readOnly={readOnly}
          featuredId={featuredId}
          scrollScope={conversation.id}
          sessionArtifactFiles={sessionArtifactFiles}
          onChangeFile={changeFile}
          onChangeTask={changeTask}
          onOpenToolDiff={openToolDiffPanel}
          onOpenAgent={openAgentPanel}
          onOpenWorkspaceFiles={onOpenTaskFiles}
        />
      );
    },
    [
      changeFile,
      changeTask,
      conversation.id,
      conversation.sessionId,
      featuredId,
      readOnly,
      mainProjection.turns,
      onOpenTaskFiles,
      openAgentPanel,
      openToolDiffPanel,
      sessionArtifactFiles,
    ]
  );

  const renderSessionTab = useCallback(
    (tab: WorkspaceSessionTab) => (
      <SessionTimelinePreview
        key={`session-tab-${tab.sessionId}`}
        sessionId={tab.sessionId}
        sessionTitle={tab.title}
        scrollRestoreKey={tab.key}
        scrollScope={conversation.id}
        onOpenToolCard={changeTask}
        onOpenAgent={openAgentPanel}
        onOpenToolDiff={openToolDiffPanel}
        onOpenWorkspaceFiles={onOpenTaskFiles}
      />
    ),
    [
      conversation.id,
      changeTask,
      onOpenTaskFiles,
      openAgentPanel,
      openToolDiffPanel,
    ]
  );

  /**
   * 任务预览 tab 的内容（render prop 给 ActionView）。
   *
   * 与 `renderAgentTab` 同一个理由：tab 只存 `taskKey`，**实时任务在这里解析** ——
   * 流式过程中任务的 resultMap / artifactRefs 每秒都在补全，用打开瞬间的快照渲染
   * 会让预览停住。回找顺序：最新 `WorkspaceItem` → tab 自带的兜底快照
   * （历史裁剪后仍不至于白屏）。
   *
   * 渲染复用既有 `FilePreview`（carousel + ActionPanel 路由），**不要**另写一套
   * 工具预览逻辑。
   */
  const taskTabLiveState = useMemo<TaskTabLiveState>(
    () => {
      const cached = workspaceItemCacheRef.current;
      const previous =
        cached.sessionId === workspaceSessionKey ? cached.items : new Map();
      const itemsByKey = mergeWorkspaceItems(previous, workspaceItems);
      workspaceItemCacheRef.current = {
        sessionId: workspaceSessionKey,
        items: itemsByKey,
      };
      return { items: workspaceItems, itemsByKey };
    },
    [workspaceItems, workspaceSessionKey]
  );
  /** tab 框架只依赖会话级文件任务；实时任务经 context 下发，避免任务帧变化时重建整个 ActionView。 */
  const renderTaskTab = useCallback(
    (tab: WorkspaceTaskTab) => (
      <LiveTaskTabView tab={tab} files={sessionFileTasks} />
    ),
    [sessionFileTasks]
  );

  /**
   * 新派发的子 Agent 自动开一次详情 tab（保持旧「自动展开」体验）。
   *
   * 用 toolCallId 记忆而不是「当前有没有开着的详情 tab」：用户手动关掉 tab 后
   * 不该被立刻重新弹开，但下一个新子 Agent 仍应自动展开。
   */
  useEffect(() => {
    if (!streamLoading) {
      return;
    }
    const match = findLatestRunningAgentCard(mainProjection.turns);
    if (!match) {
      return;
    }
    const toolCallId = match.toolCallId;
    if (!toolCallId || autoOpenedAgentRef.current === toolCallId) {
      return;
    }
    autoOpenedAgentRef.current = toolCallId;
    openAgentPanel(
      toolPreviewRefFromModel(match.model),
      match.model,
      undefined,
      "auto"
    );
  }, [
    mainProjection.turns,
    openAgentPanel,
    streamLoading,
  ]);
  const waitingUserInput =
    String(canonicalRunStatus || "").toUpperCase() === "WAITING_INPUT" ||
    (mainProjection.sessionState?.pendingInteractions?.length ?? 0) > 0;
  /**
   * 普通会话只走 canonical 行渲染；旧 `Dialogue` 分支只留给集群模式。
   *
   * 投影还没到时不再切回 `chat.tasks`，而是用本地“待发送轮”占位；
   * 这样新 run 从第一帧起就只有一套展示事实。
   */
  const mainRowsMode =
    MAIN_SESSION_ROWS_ENABLED && Boolean(mainProjectionSessionId);
  type RowTranscriptTurn = {
    key: string;
    unit: TurnRenderUnit;
  };
  const rowTranscriptTurns = useMemo<RowTranscriptTurn[]>(
    () =>
      mainProjection.turns.map((unit) => {
        const displayUnit =
          turnReplay.active &&
          turnReplay.turnId === unit.turnId &&
          replayRootTurn
            ? replayRootTurn
            : unit;
        return {
          key: displayUnit.turnId,
          unit: displayUnit,
        };
      }),
    [
      mainProjection.turns,
      replayRootTurn,
      turnReplay.active,
      turnReplay.turnId,
    ]
  );
  const pendingRowTurn = useMemo<RowTranscriptTurn | undefined>(() => {
    const requestId = String(activeMainRequestId || "");
    const query = resolvePendingTurnQuery(
      pendingSubmitQuery,
      ""
    );
    const lastTurn = mainProjection.turns[mainProjection.turns.length - 1];
    const lastText = String(
      lastTurn?.userInput?.kind === "userInput"
        ? lastTurn.userInput.payload.text
        : ""
    ).trim();
    if (
      !shouldShowPendingTurn({
        mainRowsMode,
        loading,
        requestId,
        query,
        turnIds: mainProjection.turns.map((unit) => unit.turnId),
        lastTurnStatus: lastTurn?.status,
        lastTurnText: lastText,
        isContinuation: false,
      })
    ) {
      return undefined;
    }
    const turnId = requestId || `pending:${mainProjectionSessionId}`;
    const now = new Date().toISOString();
    const userInput: ConversationRow = {
      protocolVersion: CONVERSATION_PROTOCOL_VERSION,
      rowId: `turn:${turnId}`,
      entityId: `turn:${turnId}`,
      sessionId: mainProjectionSessionId,
      runId: requestId,
      turnId,
      kind: "userInput",
      status: "COMPLETED",
      orderKey: Number.MAX_SAFE_INTEGER - 2,
      createdAt: now,
      updatedAt: now,
      payload: { text: query, accepted: true },
    };
    const unit: TurnRenderUnit = {
      key: turnId,
      turnId,
      runId: requestId,
      userInput,
      rows: [],
      runStatus: "RUNNING",
      status: "RUNNING",
      outcome: "running",
      startedAt: now,
      title: query.slice(0, 40),
    };
    return {
      key: turnId,
      unit,
    };
  }, [
    activeMainRequestId,
    loading,
    mainProjection.turns,
    mainProjectionSessionId,
    mainRowsMode,
    pendingSubmitQuery,
  ]);
  const visibleRowTurns = useMemo(
    () => {
      return pendingRowTurn
        ? [...rowTranscriptTurns, pendingRowTurn]
        : rowTranscriptTurns;
    },
    [pendingRowTurn, rowTranscriptTurns]
  );
  const transcriptTurns: RowTranscriptTurn[] = visibleRowTurns;
  // 裸 map 每帧新数组会让导航轨 items 每帧失效全量重建；memo 后
  // 只有轮次集合真变化时才换引用（尾轮 unit 变化仍会换，导航项
  // 本身已按 unit 缓存，见 buildNavigatorItems）。
  const navigatorTurns = useMemo(
    () => visibleRowTurns.map((turn) => turn.unit),
    [visibleRowTurns]
  );
  lastTurnKeyRef.current =
    transcriptTurns[transcriptTurns.length - 1]?.key || "";
  /**
   * 普通会话的 HITL dock 只认 canonical 行；旧任务树只在投影还没到
   * （新会话首帧）或集群模式里兜底。
   */
  const rowHitlDock = useMemo(
    () =>
      mainRowsMode && mainProjection.turns.length > 0
        ? resolveHitlDockFromRows(
            mainProjection.turns,
            mainProjection.sessionState
              ? new Set(
                  mainProjection.sessionState.pendingInteractions.map(
                    (item) => item.rowId
                  )
                )
              : undefined
          )
        : null,
    [mainProjection.sessionState, mainProjection.turns, mainRowsMode]
  );
  const pendingHitlModels = rowHitlDock?.pendingModels ?? [];
  const selectedHitlModel =
    pendingHitlModels.find(
      (model) => model.identity === selectedHitlIdentity
    ) ?? null;
  const effectiveHitlModel =
    selectedHitlModel ??
    rowHitlDock?.desktopModel ??
    rowHitlDock?.askModel ??
    rowHitlDock?.approvalModel ??
    null;
  const hitlDockSlot = effectiveHitlModel
    ? effectiveHitlModel.kind === "desktop_control"
      ? "desktop"
      : effectiveHitlModel.kind === "ask_user"
        ? "ask"
        : "approval"
    : "composer";
  // 首发 FLIP 落点后把焦点交给底部输入框，空间连续也包括键盘连续：
  // 欢迎页 textarea 随退场卸载，不接焦点用户打字会落到 body。
  // 审批 / 提问 / 桌面操作占 dock 时不抢焦点（审批期间不许发消息的
  // 既有逻辑不变），且每个 flip 只接一次，之后不跟用户抢。
  const composerFlipFocusRef = useRef<string | null>(null);
  // 同一 FLIP 只回调一次落定，窗口内后续 layout 变化不重复通知。
  const composerFlipCompletedRef = useRef<string | null>(null);
  useEffect(() => {
    if (!composerFlipLayoutId || readOnly) {
      return;
    }
    if (composerFlipFocusRef.current === composerFlipLayoutId) {
      return;
    }
    composerFlipFocusRef.current = composerFlipLayoutId;
    if (hitlDockSlot !== "composer") {
      return;
    }
    document
      .querySelector<HTMLTextAreaElement>(
        '[data-composer-dock="true"] textarea'
      )
      ?.focus({ preventScroll: true });
  }, [composerFlipLayoutId, hitlDockSlot, readOnly]);
  const pendingAskModel =
    effectiveHitlModel?.kind === "ask_user" ? effectiveHitlModel : undefined;
  const pendingDesktopModel =
    effectiveHitlModel?.kind === "desktop_control"
      ? effectiveHitlModel
      : undefined;
  const effectiveApprovalModel =
    effectiveHitlModel?.kind === "plan_approval"
      ? effectiveHitlModel
      : rowHitlDock?.approvalModel;
  useEffect(() => {
    if (!pendingHitlModels.length) {
      return;
    }
    setHitlNowMs(Date.now());
    const timer = window.setInterval(() => setHitlNowMs(Date.now()), 15_000);
    return () => window.clearInterval(timer);
  }, [pendingHitlModels.length]);
  const pendingDesktopStreamUrl = pendingDesktopModel?.streamUrl || "";
  const pendingDesktopPreviewKey = pendingDesktopStreamUrl
    ? pendingDesktopModel?.identity || pendingDesktopStreamUrl
    : "";

  const openDesktopPreview = useMemoizedFn(() => {
    if (!pendingDesktopStreamUrl) return;
    openWorkspaceIntent({
      kind: "desktop",
      payload: {
        taskKey: pendingDesktopPreviewKey,
        title: "桌面预览",
        streamUrl: pendingDesktopStreamUrl,
      },
    });
    openRightWorkspace("auto");
  });

  const closeDesktopPreview = useMemoizedFn((event?: Event) => {
    const detail = (
      event as CustomEvent<DesktopControlCloseEventDetail> | undefined
    )?.detail;
    const taskKey = detail?.taskKey || pendingDesktopPreviewKey;
    if (!taskKey) return;
    actionViewRef.current?.closeWorkspaceTab(desktopTabKey(taskKey));
  });

  useEffect(() => {
    if (!pendingDesktopPreviewKey) {
      lastAutoOpenedDesktopControlRef.current = "";
      return;
    }
    if (lastAutoOpenedDesktopControlRef.current === pendingDesktopPreviewKey) {
      return;
    }
    lastAutoOpenedDesktopControlRef.current = pendingDesktopPreviewKey;
    openDesktopPreview();
  }, [openDesktopPreview, pendingDesktopPreviewKey]);

  useEffect(() => {
    if (!pendingDesktopStreamUrl) return;
    window.addEventListener(DESKTOP_CONTROL_PREVIEW_EVENT, openDesktopPreview);
    return () =>
      window.removeEventListener(
        DESKTOP_CONTROL_PREVIEW_EVENT,
        openDesktopPreview
      );
  }, [openDesktopPreview, pendingDesktopStreamUrl]);

  useEffect(() => {
    window.addEventListener(
      DESKTOP_CONTROL_CLOSE_EVENT,
      closeDesktopPreview as EventListener
    );
    return () =>
      window.removeEventListener(
        DESKTOP_CONTROL_CLOSE_EVENT,
        closeDesktopPreview as EventListener
      );
  }, [closeDesktopPreview]);

  /**
   * 工作区何时占位。
   *
   * - `workspaceOpenRequested`：用户显式打开过（点工具卡 / 文件 / 子智能体 / 思考块）；
   * - `workspaceHasTabs`：还有真实 tab → 工作区必须在，不能因为流结束就消失；
   * - 待打开意图：内容马上就有。
   *
   * 注意**不包含** `showAction`：它只表示「流式里有值得看的任务」，而工作区现在
   * 「有 tab 才有内容」—— 直接拿它当展开条件就会得到一张空白面板（旧「动态」空态
   * 卡出现的情形）。流式自动跟随改由下面的 effect 负责：展开的同时**一定**会开一个
   * 真实任务 tab。
   */
  const hasWorkspaceContent = hasWorkspaceSurface({
    workspaceHasTabs,
    hasPendingOpenIntent: hasWorkspaceOpenIntent,
    workspaceOpenRequested: effectiveWorkspaceOpen.openRequested,
    hasOpenRequestedPlan:
      effectiveWorkspaceOpen.openRequested && Boolean(plan),
  });
  /** 工作区此刻是否真的占着右侧（收起 / 无内容都算「不可见」）。等价于渲染时的 `hasWorkspaceLayout`。 */
  const workspaceVisible = hasWorkspaceContent && !isRightCollapsed;
  /**
   * 流式「自动跟随」（原「动态」模式）现在落成一个**真实 tab**。
   *
   * 旧 follow 的行为是：`showAction`（最新任务里有值得看的产物）让工作区自动展开，
   * 内容区固定渲染当前流式任务。现在内容区必须有 tab，所以这个 effect 负责
   * 「把工作区拉起来，并给它一个真实 tab」—— 只展开不给 tab 就会退化成空白面板。
   *
   * **开哪种 tab 取决于这个任务在展示什么**：
   * - 有可预览的主产物（工具写出的文件）→ 开**文件 tab**：tab 上是文件名 + 文件类型
   *   角标，内容与任务 tab 完全一致（`openFileInTab` 的 `task` 就是产它的那个任务），
   *   而且正是用户点「打开文件」会得到的那一个 —— 身份键一致，天然不会出现两个一样的
   *   预览；tab 标题也才是用户认的那个「文件名」，而不是工具名。
   * - 没有产物（纯工具输出 / 深搜阶段面板）→ 退回**任务 tab**，标题用工具名。
   *
   * 三条闸门，缺一不可：
   * - 工作区已经可见（用户开的 / 上次自动跟随开的）→ 一概不动：不抢用户正在看的
   *   tab，也不会每个工具事件都堆一个新 tab；
   * - 本轮用户手动关过工作区 → 不再自动弹回（`userClosedWorkspaceRef`）；
   * - 同一个任务只自动开一次（`lastAutoFollowTaskKeyRef`）。
   */
  useEffect(() => {
    if (!workspaceStreamTask) {
      return;
    }
    const taskKey = workspaceStreamTask.key;
    if (!taskKey) {
      return;
    }
    // 计划正文由时间线计划卡承载，右侧面板只在用户显式点「查看完整计划」时打开。
    if (isPlanTask(workspaceStreamTask)) {
      return;
    }
    if (!isWorkspacePreviewableTask(workspaceStreamTask)) {
      return;
    }
    // 内容就绪才开：主产物已进 catalog，或任务成功且 display 有内容；
    // 深搜 / 浏览器过程面板运行中有内容即可（见 sentinel 判定）。
    // 没就绪时不标记已跟随，等内容到达后 effect 重跑再开，不开空面板。
    const primary = resolvePrimaryFileForItem(workspaceStreamTask);
    const primaryFile = primary.file;
    // 去重键带主产物身份：同一生图任务先开过任务 tab、新图文件随后
    // 到达时，仍能再跟随一次切到新图，而不是被 taskKey 一次性挡死。
    const followKey = primary.primaryFileKey
      ? `${taskKey}::${primary.primaryFileKey}`
      : taskKey;
    if (lastAutoFollowTaskKeyRef.current === followKey) {
      return;
    }
    const display = workspaceStreamTask.display;
    const hasDisplayContent =
      display.kind === "deep_search"
        ? Boolean(
            display.query ||
              display.answer ||
              display.chapters?.length ||
              display.sources?.length
          )
        : display.kind === "browser"
          ? Boolean(display.url || display.title || display.steps?.length)
          : display.kind === "artifacts"
            ? Boolean(display.files?.length)
            : display.kind === "text"
              ? Boolean(display.summary?.trim() || display.text?.trim())
              : Boolean(workspaceStreamTask.outputText.trim());
    const contentReady = isWorkspaceTaskContentReady({
      status: workspaceStreamTask.status,
      kind: workspaceStreamTask.kind,
      displayKind: display.kind,
      hasPrimaryFile: Boolean(primaryFile),
      hasDisplayContent,
    });
    const isCurrentTurn = currentTurnTaskKeys.has(taskKey);
    const taskToolName = resolveTaskToolName(workspaceStreamTask);
    const isDataQuery = taskToolName === "run_sql";
    const switchToNewImage =
      taskToolName === "image_generation" && Boolean(primaryFile);
    // 运行中只允许视觉抢切与过程面板自动展开；普通工具文件不跟随，
    // 终态由最终回复文件块第一个文件决定展开什么。
    const allowDuringStream =
      switchToNewImage ||
      display.kind === "deep_search" ||
      display.kind === "browser";
    const shouldFollow = isDataQuery
      ? isRunSqlPanelWorthy(workspaceStreamTask) &&
        !userClosedWorkspaceRef.current &&
        streamLoading &&
        isCurrentTurn &&
        contentReady
      : shouldAutoFollowWorkspaceTask({
          workspaceVisible,
          showAction,
          hasLiveTask: true,
          userClosedWorkspace: userClosedWorkspaceRef.current,
          hasTabs: workspaceHasTabs,
          streamLoading,
          isCurrentTurn,
          contentReady,
          switchToNewImage,
          allowDuringStream,
        });
    if (!shouldFollow) {
      return;
    }
    lastAutoFollowTaskKeyRef.current = followKey;

    // 单轮最多自动开 3 个问数面板；只有第一个抢焦点，后续只新增 tab。
    let dataQueryActivate = true;
    if (isDataQuery) {
      const turnKey = workspaceSessionKey;
      const auto = autoOpenedDataQueryTurnRef.current;
      if (auto.turnKey !== turnKey) {
        auto.turnKey = turnKey;
        auto.count = 0;
      }
      if (auto.count >= 3) {
        return;
      }
      dataQueryActivate = auto.count === 0;
      auto.count += 1;
    }

    // 「跟随」跟的是这个任务**在展示什么**：目标判定与点击工具卡共用
    // `resolveTaskWorkspaceTarget` —— 有可预览主产物开文件 tab；
    // run_sql 问数与深搜过程阶段即使有文件也保持任务 tab，payload
    // 带 primaryFileKey，之后开同文件 tab 时跨类型去重不并存。
    const target = resolveTaskWorkspaceTarget({
      messageType:
        workspaceStreamTask.kind === "deep_search" ? "deep_search" : undefined,
      resultMessageType: primary.deepSearchStage,
      toolName: resolveTaskToolName(workspaceStreamTask),
      hasPrimaryFile: Boolean(primaryFile),
    });
    if (target === "file" && primaryFile) {
      changeFile(primaryFile, "auto");
      return;
    }

    openWorkspaceIntent({
      kind: "task",
      payload: {
        taskKey,
        title: toolLabel(workspaceStreamTask.toolName) || "任务",
        item: workspaceStreamTask,
        primaryFileKey: primary.primaryFileKey,
        activate: dataQueryActivate,
      },
    });
    openRightWorkspace("auto");
  }, [
    changeFile,
    currentTurnTaskKeys,
    openWorkspaceIntent,
    openRightWorkspace,
    resolvePrimaryFileForItem,
    sessionWorkspaceFiles,
    showAction,
    streamLoading,
    workspaceHasTabs,
    workspaceSessionKey,
    workspaceStreamTask,
    workspaceVisible,
  ]);

  /**
   * ActionView 上报 tab 数量：同步会话快照，并确认 intent 消费后的真实 tab 数。
   *
   * 上报带 intent 序号，只采信消费后的那份（见
   * `resolveWorkspaceTabReport`）：消费前的旧 count（通常是 0）若被
   * 采信并清掉等待，收起闸门会把刚打开的面板收起，表现为工具卡
   * 点两下才打开。过期序号的上报整份忽略，不覆盖已采信的 count。
   * 消费后上报的 0 / 只剩首页才是「没有内容」，由下面的 effect 清
   * 粘性打开标志并收起，避免空面板或首页占着右侧横移主区。
   */
  const handleWorkspaceTabsChange = useMemoizedFn(
    (
      count: number,
      onlyHomeTab: boolean,
      report: { pendingIntentSeq: number; consumedIntentSeq: number }
    ) => {
      const verdict = resolveWorkspaceTabReport({
        awaitingSeq: awaitingWorkspaceTabReportSeq,
        pendingIntentSeq: report.pendingIntentSeq,
        consumedIntentSeq: report.consumedIntentSeq,
      });
      if (verdict === "pending" || verdict === "stale") {
        return;
      }
      if (verdict === "consumed") {
        confirmWorkspaceTabReport(report.consumedIntentSeq);
      }
      // 从有 tab 掉到 0 / 只剩首页是用户关掉了内容：本轮不再自动弹回。
      // intent 消费后一直是 0 则是打开没落成，不惩罚后续自动跟随。
      const previousCount = workspaceTabCounts[workspaceSessionKey];
      if (
        effectiveWorkspaceOpen.openRequested &&
        !effectiveWorkspaceOpen.homeExplicit &&
        previousCount !== undefined &&
        previousCount > 0 &&
        (count === 0 || onlyHomeTab)
      ) {
        userClosedWorkspaceRef.current = true;
      }
      setWorkspaceTabCounts((previous) =>
        previous[workspaceSessionKey] === count
          ? previous
          : { ...previous, [workspaceSessionKey]: count }
      );
      setWorkspaceOnlyHomeTabs((previous) =>
        previous[workspaceSessionKey] === onlyHomeTab
          ? previous
          : { ...previous, [workspaceSessionKey]: onlyHomeTab }
      );
    }
  );

  useEffect(() => {
    const reportedTabCount = workspaceTabCounts[workspaceSessionKey];
    const onlyHomeTab = workspaceOnlyHomeTabs[workspaceSessionKey] ?? false;
    if (
      !shouldCollapseWorkspaceAfterIntent({
        hasPendingOpenIntent: hasWorkspaceOpenIntent,
        workspaceOpenRequested: effectiveWorkspaceOpen.openRequested,
        explicitHome: effectiveWorkspaceOpen.homeExplicit,
        awaitingTabReport: awaitingWorkspaceTabReportSeq !== 0,
        reportedTabCount: reportedTabCount ?? null,
        onlyHomeTab,
      })
    ) {
      return;
    }
    // 只剩首页说明用户关掉了内容 tab：本轮不再自动弹回。
    // tab 为 0 是打开没落成内容，不惩罚后续自动跟随。
    if (onlyHomeTab) {
      userClosedWorkspaceRef.current = true;
    }
    setWorkspaceOpenStateSessionKey(workspaceSessionKey);
    setWorkspaceOpenRequested(false);
    updateWorkspacePanelState(workspacePanelScope, workspaceSessionKey, {
      open: false,
    });
    setWorkspaceOpenOrigin(null);
    setWorkspaceHomeExplicit(false);
    collapseRightPanel();
  }, [
    awaitingWorkspaceTabReportSeq,
    collapseRightPanel,
    effectiveWorkspaceOpen.homeExplicit,
    effectiveWorkspaceOpen.openRequested,
    hasWorkspaceOpenIntent,
    workspaceOnlyHomeTabs,
    workspacePanelScope,
    workspaceSessionKey,
    workspaceTabCounts,
  ]);

  const renderWorkspaceReopenTrigger = () =>
    !workspaceVisible ? (
      <SimpleTooltip label="展开工作区" side="bottom">
        <button
          type="button"
          onClick={openWorkspaceFromHeader}
          className="flex h-8 w-8 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
          aria-label="展开工作区"
        >
          <PanelRightOpen className="h-4 w-4" />
        </button>
      </SimpleTooltip>
    ) : null;

  // 顶栏声部收敛（问题 3，保守取舍）：运行中只留静态状态点 + 会话标题，
  // 不再用 shimmer 文案与轮次状态行重复播报同一件事；「正在推进任务…」
  // 保留为读屏 status 标签，信息不丢。等待用户是不同事实，仍明示文案。
  const headerWaiting = waitingUserInput;
  const headerRunning = loading && !waitingUserInput;

  // 运行结束绿停一拍：状态点不从橙直接瞬灭回灰。
  const headerDoneHold = useDoneHold(loading);

  const headerTitle = useMemo(() => {
    const title = resolveConversationDisplayTitle(conversation).trim();
    if (title && title !== "新对话") {
      return title;
    }
    return currentProduct?.name || "新任务";
  }, [
    conversation.chatTitle,
    conversation.title,
    conversation.titleSource,
    currentProduct?.name,
  ]);

  const hasReviewEntry = useMemo(
    () =>
      mainProjection.turns.some(
        (unit) => unit.runId || unit.rows.some((row) => row.runId)
      ),
    [mainProjection.turns]
  );

  const buildMessageInput = useMemoizedFn((text: string): CHAT.TInputInfo => {
    const collaborationMode = conversation.collaborationMode || "normal";
    return {
      message: text,
      collaborationMode,
      agentKey: conversation.mainAgentKey,
      target: toConversationTarget({
        id: conversation.id,
        sessionId: conversation.sessionId,
        productType: conversation.productType,
        collaborationMode,
        mainAgentKey: conversation.mainAgentKey,
      }),
    };
  });

  /**
   * 失败卡只保留一个入口：没有服务端续跑接口，走正常发送路径发一条
   * 新消息让 Agent 基于已完成结果接着做。只对最后一轮开放，
   * 历史失败轮不绑当前原因。
   */
  const handleContinueFailedTurn = useMemoizedFn(() => {
    if (readOnly || loading || sessionBusy) {
      return;
    }
    sendAndScrollToBottom(
      buildMessageInput(
        "上一轮执行失败了。请基于已经完成的结果继续完成刚才的任务，不要重复已经做完的步骤；如果信息不足，先说明卡在哪里。"
      )
    );
  });

  /** Composer 堆栈：任务条常驻；pending HITL 替换 Composer，审批期间不允许发消息。 */
  const renderComposerStack = (inputKey: string) => (
    <>
      {guidanceLines.some(
        (line) => line.sessionId === conversation.sessionId
      ) ? (
        <div className="mb-2 px-1" data-testid="guidance-lines">
          <button
            type="button"
            aria-expanded={guidanceOpen}
            onClick={() => setGuidanceOpen((value) => !value)}
            className="text-ui-sm text-foreground-subtle transition-colors hover:text-foreground"
          >
            已发送指导{" "}
            {
              guidanceLines.filter(
                (line) => line.sessionId === conversation.sessionId
              ).length
            }{" "}
            条{guidanceOpen ? " · 收起" : " · 展开"}
          </button>
          <Expandable open={guidanceOpen}>
            <ul className="mt-1 space-y-1">
              {guidanceLines
                .filter((line) => line.sessionId === conversation.sessionId)
                .map((line) => (
                  <li
                    key={line.id}
                    className="flex items-baseline gap-2 text-ui-sm text-foreground-subtle"
                  >
                    <span className="shrink-0 tabular-nums">
                      {new Date(line.at).toLocaleTimeString([], {
                        hour: "2-digit",
                        minute: "2-digit",
                      })}
                    </span>
                    <span className="min-w-0 flex-1 break-words text-foreground">
                      {line.text}
                    </span>
                  </li>
                ))}
            </ul>
          </Expandable>
        </div>
      ) : null}
      <SessionQueueBar
        sessionId={conversation.sessionId}
        queue={mainProjection.sessionState?.queue}
        onEdit={(text) => {
          setComposerDraft(text);
          onInputDraftChange?.(text);
        }}
      />
      <SessionTaskComposerBar
        turns={mainProjection.turns}
        sessionTasks={conversation.sessionTasks}
      />
      {pendingRoutingChoice ? (
        <div
          className="mb-2 rounded-xl border border-border bg-popover px-3 py-2"
          data-testid="routing-choice-bar"
          role="alertdialog"
          aria-label="队列里还有已暂停的消息"
        >
          <p className="text-ui-base text-foreground">
            队列里还有 {pendingRoutingChoice.queueSize} 条已暂停的消息，发送前请选择如何处理。
          </p>
          <p className="mt-1 line-clamp-2 text-ui-sm text-foreground-subtle">
            待发送：{pendingRoutingChoice.messagePreview}
          </p>
          <div className="mt-2 flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() => resolveRoutingChoice("keep")}
              className="rounded-full bg-brand px-3 py-1 text-ui-base text-foreground-inverse transition-colors hover:bg-brand/80"
            >
              保留并发送
            </button>
            <button
              type="button"
              onClick={() => resolveRoutingChoice("clear")}
              className="rounded-full border border-destructive/40 px-3 py-1 text-ui-base text-destructive transition-colors hover:bg-destructive hover:text-destructive-foreground"
            >
              清空已暂停消息后发送
            </button>
            <button
              type="button"
              onClick={() => resolveRoutingChoice("cancel")}
              className="rounded-full px-3 py-1 text-ui-base text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
            >
              取消发送
            </button>
          </div>
        </div>
      ) : null}
      {/* HITL 与 composer 互换：高度过渡底边锚定 + 交叉淡入。
          审批时 composer 立刻卸载不许发消息，旧 composer 不留
          快照（keepExiting 拒绝），只过渡高度并淡入 HITL。 */}
      <HeightTransition
        contentKey={
          hitlDockSlot === "composer"
            ? "composer"
            : `${hitlDockSlot}:${effectiveHitlModel?.identity ?? ""}`
        }
        keepExiting={(previousKey) => previousKey !== "composer"}
      >
      <>
      {effectiveHitlModel ? (
        <div
          className="mb-1 flex flex-wrap items-center gap-2 px-1"
          data-testid="hitl-dock-header"
        >
          <span className="text-ui-sm font-semibold text-foreground">
            {pendingHitlModels.length > 1
              ? `还有 ${pendingHitlModels.length} 个待处理`
              : "待处理"}
          </span>
          {formatHitlWaiting(effectiveHitlModel.createdAt, hitlNowMs) ? (
            <span className="text-ui-sm tabular-nums text-foreground-subtle">
              {formatHitlWaiting(effectiveHitlModel.createdAt, hitlNowMs)}
            </span>
          ) : null}
          {pendingHitlModels.length > 1
            ? pendingHitlModels.map((model, index) => (
                <button
                  key={model.identity}
                  type="button"
                  aria-pressed={model.identity === effectiveHitlModel.identity}
                  onClick={() => setSelectedHitlIdentity(model.identity)}
                  className={
                    model.identity === effectiveHitlModel.identity
                      ? "rounded-full bg-brand px-2 py-1 text-ui-sm text-foreground-inverse"
                      : "rounded-full border border-border px-2 py-1 text-ui-sm text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
                  }
                >
                  {index + 1}. {HITL_KIND_LABEL[model.kind] || model.kind}
                  {formatHitlWaiting(model.createdAt, hitlNowMs)
                    ? ` · ${formatHitlWaiting(model.createdAt, hitlNowMs).replace("已等待 ", "")}`
                    : ""}
                </button>
              ))
            : null}
        </div>
      ) : null}
      {hitlDockSlot === "desktop" && pendingDesktopModel ? (
        <div className="cute-approval-enter mb-1" data-testid="hitl-dock-desktop">
          <DesktopControlCard model={pendingDesktopModel} />
        </div>
      ) : hitlDockSlot === "ask" && pendingAskModel ? (
        <div className="cute-approval-enter mb-1" data-testid="hitl-dock-ask">
          <AskUserQuestionCard model={pendingAskModel} />
        </div>
      ) : hitlDockSlot === "approval" ? (
        <div className="cute-approval-enter mb-1" data-testid="hitl-dock-approval">
          <PlanComposerBar
            approval={effectiveApprovalModel}
            structuredPlan={plan}
            loading={loading}
          />
        </div>
      ) : (
        <>
          <PlanComposerBar
            approval={effectiveApprovalModel}
            structuredPlan={plan}
            loading={loading}
          />
          {/* Shared Layout lead：首发窗口内与欢迎页居中输入框同
              layoutId，两侧都只动画位置（layout="position"）沉到
              dock，不做尺寸 morph 拉伸；落定即回调 Home 结束窗口。
              窗口外 layoutId 为 undefined，完全不参与 layout 动画。
              工具栏按钮保持全展开，本层不收拢任何按钮。 */}
          <motion.div
            layout={composerFlipLayoutId ? "position" : undefined}
            layoutId={composerFlipLayoutId}
            transition={{ layout: SPRING_GENTLE }}
            data-composer-layout-id={composerFlipLayoutId}
            onLayoutAnimationComplete={() => {
              if (
                composerFlipLayoutId &&
                composerFlipCompletedRef.current !== composerFlipLayoutId
              ) {
                composerFlipCompletedRef.current = composerFlipLayoutId;
                onComposerFlipComplete?.(conversation.sessionId);
              }
            }}
          >
          <GeneralInput
            key={inputKey}
            sessionId={conversation.sessionId}
            contextUsage={
              mainProjection.sessionState?.contextUsage ?? null
            }
            placeholder={sessionBusy ? "任务进行中，可发送指导…" : "希望 Cute 为你做哪些任务呢？"}
            showBtn={false}
            size="medium"
            busy={sessionBusy}
            disabled={false}
            onStop={canStopRun ? stopAuthoritativeRun : undefined}
            stopping={stopping}
            onInject={
              canStopRun
                ? async (text) => {
                    const outcome = await injectActiveRun(text);
                    if (outcome === "new_run") {
                      sendAndScrollToBottom(buildMessageInput(text));
                      return true;
                    }
                    return outcome;
                  }
                : undefined
            }
            onGuidanceSent={addGuidanceLine}
            draftMessage={composerDraft}
            onDraftConsumed={clearComposerDraft}
            draftValue={inputDraft}
            onDraftChange={onInputDraftChange}
            autoSubmitMessage={autoSubmitMessage}
            onAutoSubmitConsumed={consumeAutoSubmitMessage}
            product={currentProduct}
            collaborationMode={conversation.collaborationMode || "normal"}
            agentKey={conversation.mainAgentKey}
            collaborationLocked
            sessionModel={conversation.sessionModel}
            sessionThinking={conversation.sessionThinking}
            sessionThinkingEffort={conversation.sessionThinkingEffort}
            subAgentCount={subAgentCount}
            subAgentRunningCount={subAgentRunningCount}
            onOpenSubAgents={() => setAgentsPanelVariant("panel")}
            send={(info) =>
              sendAndScrollToBottom({
                ...info,
                collaborationMode: conversation.collaborationMode || "normal",
                agentKey: conversation.mainAgentKey,
              })
            }
          />
          </motion.div>
        </>
      )}
      </>
      </HeightTransition>
    </>
  );

  const renderHeaderStatus = (opts?: { showModeBadge?: boolean; badge?: string }) => (
    <div
      className="flex min-w-0 items-center gap-2.5"
      role={headerRunning || headerWaiting ? "status" : undefined}
      aria-label={
        headerRunning ? "正在推进任务…" : headerWaiting ? "需要你的帮助" : undefined
      }
    >
      <span
        className={cn(
          "cute-status-dot shrink-0",
          (headerRunning || headerWaiting) && "is-running",
          !loading && headerDoneHold && "is-done"
        )}
        aria-hidden="true"
      />
      {headerWaiting ? (
        <div className="truncate text-ui-base font-semibold text-foreground-subtle">
          需要你的帮助
        </div>
      ) : (
        <div className="min-w-0 truncate text-ui-base font-semibold text-foreground">
          {headerTitle}
        </div>
      )}
      {opts?.showModeBadge ? (
        <div className="flex shrink-0 items-center gap-1.5 rounded-xs border border-border px-2 py-1 text-ui-sm leading-none text-foreground-subtle">
          <Bot aria-hidden="true" className="size-3" />
          <span>
            {isClusterConversation
              ? "协调者"
              : conversation.mainAgentDisplayName ||
                conversation.mainAgentKey ||
                "通用助手"}
          </span>
        </div>
      ) : null}
      {opts?.badge ? (
        <div className="flex shrink-0 items-center gap-1.5 rounded-xs border border-border px-2 py-1 text-ui-sm leading-none text-foreground-subtle">
          <ChartColumn aria-hidden="true" className="size-3" />
          <span>{opts.badge}</span>
        </div>
      ) : null}
    </div>
  );

  /**
   * `Dialogue` 的 memo 比较器是**逐 prop 引用比较**，任何内联箭头函数都会让它失效：
   * 流式时 `ChatView` 每次渲染都重建这些回调，等于每来一个 token 就重渲染全部轮次。
   * 所以回调必须在这里用 `useMemoizedFn` 固定引用，再传给 `Dialogue`。
   */
  /**
   * 虚拟列表上报的行位置 + 命令式滚动句柄。
   *
   * 导航轨要按行位置算活跃项、跳到指定轮次，而离屏行没有 DOM，只能靠这两个桥接。
   */
  const virtualTurnRowsStoreRef = useRef<VirtualTurnRowsStore | null>(null);
  if (virtualTurnRowsStoreRef.current === null) {
    virtualTurnRowsStoreRef.current = createVirtualTurnRowsStore();
  }
  const virtualTurnRowsStore = virtualTurnRowsStoreRef.current;
  const handleVirtualItemsChange = useMemoizedFn(
    (rows: readonly { index: number; start: number; size: number }[]) => {
      virtualTurnRowsStore.set(rows);
    }
  );
  const virtualizerScrollRef = useRef<((index: number) => void) | null>(null);

  const handleVirtualizerReady = useMemoizedFn(
    (api: { scrollToIndex: (index: number) => void }) => {
      virtualizerScrollRef.current = api.scrollToIndex;
    }
  );

  const jumpToTurnIndex = useMemoizedFn((index: number) => {
    if (index >= Math.max(0, transcriptTurns.length - 1)) {
      void conversationContextRef.current?.scrollToBottom({ animation: "instant" });
      return;
    }
    virtualizerScrollRef.current?.(index);
  });

  type ChatTurn = (typeof transcriptTurns)[number];

  /**
   * 虚拟列表的行 key：turn 的 requestId 跨渲染稳定，可作测高缓存索引。
   *
   * ⚠️ 必须 `useMemoizedFn`：tanstack 的 `getMeasurementOptions` memo 依赖数组里
   * **直接含 `getItemKey` 本身**，身份一变就 `pendingMin = null` 从第 0 行重建
   * 全部 N 行测量，`getVirtualItems()` 因此每次返回新数组 → 触发上报 effect →
   * `setVirtualTurnRows` → 重渲染。每次渲染新建箭头函数会让流式期间每帧走一遍，
   * 形成无界重渲染循环，正是虚拟化要消除的开销。
   */
  const getTurnKey = useMemoizedFn((turn: ChatTurn) => turn.key);

  /**
   * 单轮渲染。
   *
   * 必须保持引用稳定：虚拟列表会在流式期间反复取行高，任何内联回调都会让
   * `ConversationTurnView` 的 memo 失效。
   */
  const renderTurn = (turn: ChatTurn, lastTurnKey: string | undefined) => {
    const replayActiveForTurn =
      turnReplay.active && turnReplay.turnId === turn.unit.turnId;
    const replayControls =
      turnReplay.status !== "idle" &&
      turnReplay.turnId === turn.unit.turnId ? (
        <TurnReplayControls
          status={turnReplay.status}
          elapsedMs={turnReplay.elapsedMs}
          durationMs={turnReplay.durationMs}
          error={turnReplay.error}
          onPause={turnReplay.pause}
          onResume={turnReplay.resume}
          onRestart={turnReplay.restart}
          onSkip={turnReplay.skip}
          onClose={turnReplay.close}
          speed={turnReplay.speed}
          markers={turnReplay.markers}
          realDurationMs={turnReplay.realDurationMs}
          hasNextAnomaly={turnReplay.hasNextAnomaly}
          onSeek={turnReplay.seek}
          onSpeedChange={turnReplay.setSpeed}
          onJumpToNextAnomaly={turnReplay.jumpToNextAnomaly}
        />
      ) : undefined;
    return (
      <ConversationTurnView
        unit={turn.unit}
        sessionId={mainProjectionSessionId}
        streaming={
          mainProjection.streaming &&
          (turn.key === lastTurnKey || turn.unit.status === "RUNNING")
        }
        connectionInterrupted={
          mainProjection.connection === "error" ||
          mainProjection.connection === "reconnecting"
        }
        sessionArtifactFiles={sessionArtifactFiles}
        onChangeFile={changeFile}
        onOpenToolCard={changeTask}
        onOpenToolDiff={openToolDiffPanel}
        onOpenAgent={openAgentPanel}
        onUndo={
          !replayActiveForTurn &&
          !readOnly &&
          !loading &&
          turn.key === lastTurnKey
            ? handleUndoLastTurn
            : undefined
        }
        fallbackUserText={
          loading && turn.key === lastTurnKey
            ? resolvePendingTurnQuery(pendingSubmitQuery, "")
            : undefined
        }
        failureReason={
          turn.key === lastTurnKey &&
          turn.unit.status === "FAILED" &&
          authoritativeControl?.phase === "failed"
            ? authoritativeControl.lastError
            : undefined
        }
        onContinueFailedTurn={
          !replayActiveForTurn &&
          !readOnly &&
          !loading &&
          !sessionBusy &&
          turn.key === lastTurnKey &&
          turn.unit.status === "FAILED"
            ? handleContinueFailedTurn
            : undefined
        }
        onStopRun={
          !readOnly && canStopRun && hitlDockSlot === "composer" && turn.key === lastTurnKey
            ? stopAuthoritativeRun
            : undefined
        }
        stopping={stopping}
        onInjectFocus={
          !readOnly && canStopRun && hitlDockSlot === "composer" && turn.key === lastTurnKey
            ? focusInjectInput
            : undefined
        }
        onReview={
          readOnly || turn.unit.status === "RUNNING"
            ? undefined
            : openTaskReview
        }
        onReplayTurn={handleReplayTurn}
        replayInstanceId={
          replayActiveForTurn ? turnReplay.instanceId ?? undefined : undefined
        }
        replayControls={replayControls}
        onRequestReplay={onRequestRunReplay ? requestReplay : undefined}
        replayLoading={replayLoadingIds.has(turn.unit.runId)}
        onLoadTrajectory={mainProjection.loadTurnRows}
        onOpenWorkspaceFiles={onOpenTaskFiles}
      />
    );
  };

  const renderChatDialogues = () => {
    const lastTurnKey =
      transcriptTurns[transcriptTurns.length - 1]?.key;
    if (transcriptTurns.length === 0) {
      const emptyText =
        mainProjection.connection === "error"
          ? `会话轨迹读取失败：${mainProjection.error || "请稍后重试"}`
          : mainProjection.connection === "reconnecting"
            ? "正在重新连接会话轨迹…"
            : !mainProjection.ready
              ? "正在加载会话轨迹…"
              : loading
                ? "正在等待本轮回复…"
              : "这个会话还没有可展示的工作轨迹";
      return (
        <>
          {loading ? null : (
            <div className="flex min-h-[200px] items-center justify-center px-4 py-10 text-ui-sm text-foreground-subtle">
              {emptyText}
            </div>
          )}
          {/* 月相等待位（王指定个人印记，不删不换普通 Spinner）：
              只在首帧无轮次时出现，传 thinking 让月球相位转起来；
              有轮次运行中时由轮次状态条的 MoonLoader 承担（按阶段
              呼吸/慢转/快转），尾部不再尾随第二颗球（2026-12-28
              王定版消双球，执行界面彩球一并抹去）。 */}
          {loading ? (
            <div
              className="mt-3 flex items-center gap-2 pl-1 text-text-muted"
              role="status"
              aria-live="polite"
              data-testid="moon-spinner-waiting"
            >
              <MoonSpinner label="正在等待回复…" state="thinking" />
            </div>
          ) : null}
        </>
      );
    }
    // sessionId 在“本地快照 → 远端完整回放”替换时保持不变，conversation.id 可能重建。
    // 渲染源切换时一并换 key，避免虚拟列表复用另一套行高的测高缓存。
    const sessionKey = `${conversation.sessionId || conversation.id}:rows`;

    const loadMoreSlot = mainRowsMode ? (
      mainProjection.hasOlder ? (
        <div className="flex justify-center py-2">
          <button
            type="button"
            onClick={mainProjection.loadOlder}
            disabled={mainProjection.loadingOlder}
            className="inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-ui-sm text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground disabled:cursor-wait disabled:opacity-60"
            data-testid="load-older-projection"
          >
            {mainProjection.loadingOlder ? (
              <Spinner className="h-3.5 w-3.5" />
            ) : (
              <ChevronUp className="h-3.5 w-3.5" />
            )}
            <span>
              {mainProjection.loadingOlder ? "加载中..." : "加载更早记录"}
            </span>
          </button>
        </div>
      ) : null
    ) : null;

    /**
     * 最新一轮常驻挂载，不进入虚拟列表：既避开流式测高，也保证收尾时
     * 同一轮不会换父节点重挂，智能界面不会整块闪回占位。
     */
    const { virtualTurns, residentTurns } =
      partitionResidentTail(transcriptTurns);

    return (
      <>
        <VirtualizedTurnList
          items={virtualTurns}
          sessionKey={sessionKey}
          dataReady={mainProjection.ready}
          totalCount={transcriptTurns.length}
          getItemKey={getTurnKey}
          headerSlot={loadMoreSlot}
          onVirtualItemsChange={handleVirtualItemsChange}
          preservePrependAnchor={mainProjection.hasOlder}
          onReady={handleVirtualizerReady}
           renderItem={(turn) => renderTurn(turn, lastTurnKey)}
          liveTail={residentTurns.map((residentTurn) => (
            <div
              key={`${sessionKey}\0${residentTurn.key}`}
              data-live-tail="true"
              data-resident-turn-key={residentTurn.key}
            >
              {renderTurn(residentTurn, lastTurnKey)}
            </div>
          ))}
        />
      </>
    );
  };

  workspaceSnapshotsRef.current.set(workspaceSessionKey, {
    files: sessionFileTasks,
    plan,
    workspaceCaption: workspaceCaption || "",
    taskTabLiveState,
  });

  const workspaceRenderKeys = workspaceSessionKey
    ? (
        workspaceActivityKeys.includes(workspaceSessionKey)
          ? workspaceActivityKeys
          : [...workspaceActivityKeys, workspaceSessionKey]
      ).slice(-MAX_KEPT_WORKSPACE_SESSIONS)
    : workspaceActivityKeys;

  const renderWorkspaceActivities = () =>
    workspaceRenderKeys.map((key) => {
      const active = key === workspaceSessionKey;
      const intent = active ? workspaceIntent : null;
      const snapshot = workspaceSnapshotsRef.current.get(key);
      if (!snapshot) return null;
      return (
        <WorkspaceSessionActivity key={key} active={active}>
          <TaskTabLiveStateContext.Provider value={snapshot.taskTabLiveState}>
            <ActionView
              key={key}
              pendingIntentSeq={active ? workspaceIntentSeq : 0}
              pendingPreviewFile={
                intent?.kind === "file" ? intent.file : undefined
              }
              onPendingPreviewFileConsumed={
                active ? resetWorkspaceIntents : undefined
              }
              pendingSourceTab={intent?.kind === "source" ? intent.source : null}
              onPendingSourceTabConsumed={
                active ? resetWorkspaceIntents : undefined
              }
              pendingAgentTab={intent?.kind === "agent" ? intent.payload : null}
              onPendingAgentTabConsumed={
                active ? resetWorkspaceIntents : undefined
              }
              pendingAgentDirectoryTab={
                intent?.kind === "agentDirectory"
              }
              onPendingAgentDirectoryTabConsumed={
                active ? resetWorkspaceIntents : undefined
              }
              pendingSessionTab={intent?.kind === "session" ? intent.payload : null}
              onPendingSessionTabConsumed={
                active ? resetWorkspaceIntents : undefined
              }
              pendingWorkspaceHome={intent?.kind === "workspaceHome"}
              onPendingWorkspaceHomeConsumed={
                active ? resetWorkspaceIntents : undefined
              }
              pendingTaskTab={intent?.kind === "task" ? intent.payload : null}
              onPendingTaskTabConsumed={
                active ? resetWorkspaceIntents : undefined
              }
              pendingDesktopTab={intent?.kind === "desktop" ? intent.payload : null}
              onPendingDesktopTabConsumed={
                active ? resetWorkspaceIntents : undefined
              }
              workspaceStateKey={key}
              workspacePanelScope={workspacePanelScope}
              workspaceSessionId={key}
              active={active && workspaceVisible}
              agentTreeSessionId={active ? key : undefined}
              onOpenAgentSession={active ? openSessionPreview : undefined}
              renderAgentTab={active ? renderAgentTab : undefined}
              renderSessionTab={active ? renderSessionTab : undefined}
              renderTaskTab={active ? renderTaskTab : undefined}
              onTabsChange={active ? handleWorkspaceTabsChange : undefined}
              suppressAutoHomeTab={effectiveWorkspaceOpen.origin === "auto"}
              workspaceCaption={snapshot.workspaceCaption}
              files={snapshot.files}
              plan={snapshot.plan}
              isFocusMode={active ? isFocusMode : false}
              onToggleFocusMode={active ? toggleFocusMode : undefined}
              ref={active ? actionViewRef : undefined}
              onClose={active ? closeActionView : undefined}
            />
          </TaskTabLiveStateContext.Provider>
        </WorkspaceSessionActivity>
      );
    });

  const renderMultAgent = () => {
    // 右侧关闭后回到居中单栏；仅展开时才占用双栏布局，避免留下窄条把主会话拉长。
    const hasWorkspaceLayout = hasWorkspaceContent && !isRightCollapsed;
    const workspaceKeepAliveMounted = workspaceRenderKeys.length > 0;

    // 左栏内容。单栏 / 双栏共用，但外层容器不同：
    // 双栏交给 `react-resizable-panels` 的 Panel，单栏必须用普通 div ——
    // Panel 的外层会硬编码 `flexBasis: 0`、内层带 `maxWidth: 100%`，
    // 单栏时会把居中列（外壳 980 / 正文阶梯 920）的布局压坏。
    const chatColumn = (
      <div
        className={
          hasWorkspaceLayout
            ? "flex h-full min-h-0 w-full flex-col overflow-hidden"
            : "flex h-full min-h-0 w-full max-w-[980px] flex-col overflow-hidden"
        }
        id="chat-view"
      >
        {isLeftCollapsed && !isFocusMode ? (
        // 折叠状态
          <div className="flex h-full flex-col items-center py-4">
            <SimpleTooltip label="展开聊天区" side="right">
              <button
                type="button"
                onClick={toggleLeftPanel}
                className="flex h-10 w-10 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
                aria-label="展开聊天区"
              >
                <PanelRightClose className="h-5 w-5" />
              </button>
            </SimpleTooltip>
          </div>
        ) : (
          <>
            <div
              className={cn(
                "cute-chat-header flex items-center justify-between",
                // 头部不再画横线：面板本身已经是带框的卡片，内部再画一条会把
                // 标题框成「卡里套卡」。层级交给间距表达。
                chatHeaderClassName(hasWorkspaceLayout, isFocusMode)
              )}
            >
              {renderHeaderStatus({showModeBadge: hasWorkspaceLayout ? !isFocusMode : true,})}
              {(!hasWorkspaceLayout || !isFocusMode) ? (
                <div className="flex shrink-0 items-center gap-1">
                  {!readOnly && hasReviewEntry ? (
                    <SimpleTooltip label="选择要复盘的请求" side="bottom">
                      <button
                        type="button"
                        onClick={() =>
                          openTaskReview(conversation.sessionId || conversation.id, [])
                        }
                        className="flex h-8 items-center gap-1 rounded-full px-2 text-ui-sm text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
                        aria-label="选择要复盘的请求"
                      >
                        <ClipboardCheck className="h-4 w-4" />
                        <span>复盘</span>
                      </button>
                    </SimpleTooltip>
                  ) : null}
                  {/* 智能体入口与文件夹按钮并列；展开面板从头部向下浮出，避免盖住消息。 */}
                  <SubAgentsPanel
                    turns={mainProjection.turns}
                    hostSessionId={mainProjectionSessionId}
                    subagents={mainProjection.sessionState?.subagents}
                    variant={agentsPanelVariant}
                    onVariantChange={setAgentsPanelVariant}
                    onOpenAgent={openAgentPanel}
                    onOpenDirectory={openSubAgentDirectory}
                    onRetryRoster={mainProjection.reload}
                  />
                  {canOpenConversationFiles ? (
                    <SimpleTooltip label="查看当前会话的文件" side="bottom">
                      <button
                        type="button"
                        onClick={() => onOpenTaskFiles?.()}
                        className="flex h-8 w-8 items-center justify-center rounded-full text-foreground-subtle transition-colors hover:bg-hover hover:text-foreground"
                        aria-label="查看当前会话的文件"
                      >
                        <FolderOpen className="h-4 w-4" />
                      </button>
                    </SimpleTooltip>
                  ) : null}
                  {renderWorkspaceReopenTrigger()}
                </div>
              ) : null}
            </div>

            {disconnectSinceMs !== null ? (
              <div
                className={cn(
                  "shrink-0 pb-2",
                  hasWorkspaceLayout
                    ? isFocusMode
                      ? "px-3"
                      : "px-5"
                    : "mx-auto w-full max-w-[calc(var(--container-composer)+2rem)] px-4"
                )}
              >
                <div
                  className="flex flex-wrap items-center gap-2 rounded-lg border border-destructive/30 bg-destructive/5 px-3 py-2"
                  data-testid="connection-banner"
                  role="status"
                  aria-live="polite"
                >
                  <span className="min-w-0 flex-1 text-ui-sm tabular-nums text-foreground">
                    连接已断开{" "}
                    {Math.max(
                      0,
                      Math.floor((disconnectNowMs - disconnectSinceMs) / 1000)
                    )}{" "}
                    秒
                    {reconnectCount > 0
                      ? ` · 第 ${reconnectCount} 次重连`
                      : ""}
                    {" · 显示的是上次内容"}
                  </span>
                  <button
                    type="button"
                    onClick={mainProjection.reload}
                    className="shrink-0 rounded-full border border-border bg-popover px-3 py-1 text-ui-sm text-foreground transition-colors hover:bg-hover"
                  >
                    立即重试
                  </button>
                </div>
              </div>
            ) : null}

            <div className="relative flex min-h-0 flex-1 flex-col overflow-hidden">
              <Conversation
                contextRef={conversationContextRef}
                className={cn(
                  "chat-fade-bottom min-h-0 flex-1 overflow-hidden",
                  hasWorkspaceLayout && "pt-5"
                  // ⚠️ 水平内边距不能加在这里：use-stick-to-bottom 会在
                  // Conversation 与 Content 之间注入无类名的滚动 div，
                  // 滚动条画在它身上 —— 外层一旦有 padding，滚动条就
                  // 距面板边缘 20px。内边距一律放到 Content 上（见下）。
                )}
              >
                <ConversationContent
                  // scrollClassName 直接命中真正的滚动容器（库的 scrollRef div），
                  // 4px 极细滚动条 + 紧贴面板右缘。
                  scrollClassName="scrollbar-thin"
                  className={chatContentClassName(
                    hasWorkspaceLayout,
                    isFocusMode
                  )}
                >
                  {renderChatDialogues()}
                </ConversationContent>
                <ConversationScrollButton />
              </Conversation>

              <TurnNavigatorWithVirtualRows
                store={virtualTurnRowsStore}
                turns={navigatorTurns}
                onJumpToIndex={jumpToTurnIndex}
                onBeforeJump={() =>
                  conversationContextRef.current?.stopScroll()
                }
              />

              {!readOnly ? (
                <motion.div
                  // 首发 FLIP 时 dock 本身不再做入场位移：输入框由
                  // shared layout 从欢迎页居中位置沉到这里，dock 再
                  // 叠一层 y/opacity 只会让落点发飘。非首发进入
                  // （打开历史会话）保留原来的下方轻轻就位。
                  // reduced-motion 由 CSS 的 motion-reduce 兜底（见 className），
                  // 不在这里读 hook，避免测试环境的 motion mock 缺 useReducedMotion。
                  initial={
                    composerFlipLayoutId
                      ? false
                      : {
                          y: 12,
                          opacity: 0,
                        }
                  }
                  animate={{
                    y: 0,
                    opacity: 1,
                  }}
                  transition={SPRING_GENTLE}
                  className={cn(
                    "shrink-0 bg-cute-bg motion-reduce:translate-none",
                    composerDockClassName(hasWorkspaceLayout, isFocusMode)
                  )}
                  data-composer-dock="true"
                >
                  <div
                    className={cn(
                      "mx-auto w-full",
                      !hasWorkspaceLayout && "max-w-[var(--container-composer)]"
                    )}
                  >
                    {renderComposerStack(`input-${conversation.sessionId}-main`)}
                  </div>
                </motion.div>
              ) : null}
            </div>
          </>
        )}
      </div>
    );

    return (
      <ChatWorkspaceLayout
        chatColumn={chatColumn}
        workspaceContent={renderWorkspaceActivities()}
        workspaceKeepAliveMounted={workspaceKeepAliveMounted}
        hasWorkspaceLayout={hasWorkspaceLayout}
        hasWorkspaceContent={hasWorkspaceContent}
        readOnly={readOnly}
        isFocusMode={isFocusMode}
        isLeftCollapsed={isLeftCollapsed}
        workspaceRef={workspaceRef}
        groupRef={groupRef}
        onLayoutChange={handleLayoutChange}
        onLayoutChanged={notifyResizeEnd}
        onCloseMobileWorkspace={closeMobileWorkspace}
      />
    );
  };

  return (
    <TurnReplayContext.Provider value={turnReplay.contextValue}>
      <div className="flex h-full w-full justify-center">
        {renderMultAgent()}
      </div>
    </TurnReplayContext.Provider>
  );
};

// memo：Home 因草稿落盘 / 侧栏等状态重渲染时，props 未变的 ChatView 整页跳过；
// 流式更新走内部 projection store 订阅，不依赖父级重渲染。
export default memo(ChatView);
