declare global {
  // eslint-disable-next-line @typescript-eslint/no-namespace
  namespace CHAT {
    /**
     * 单轮 run 的生命周期状态，与后端执行账本的终态一一对应。
     *
     * `UNKNOWN` 是前端兜底：后端若出现未枚举的新状态，归入这里以保持
     * 「非运行、非等待、非终态」的既有比较语义，同时避免把任意字符串当成契约。
     */
    export type RunStatus =
      | "RUNNING"
      | "SUCCESS"
      | "FAILED"
      | "STOPPED"
      | "TIMEOUT"
      | "WAITING_INPUT"
      | "UNKNOWN";

    export type ChatItem = CuteType.Merge<
      Pick<MESSAGE.Question, "sessionId" | "query" | "requestId">,
      {
        files: TFile[];
        generatedFiles?: TFile[];
        plan?: MESSAGE.Plan;
        forceStop: boolean;
        tip?: string;
        multiAgent: MESSAGE.MultiAgent;
        agentType?: MESSAGE.ResultMap["agentType"];
        conclusion?: Task;
        responseType?: string;
        loading: boolean;
        /**
         * POST 已确认、run 行已落库。
         *
         * 乐观壳在 POST 返回前是 false，此时不能建立 run timeline 流；
         * 历史回放/旧数据没有该字段时按 true 处理。
         */
        requestAccepted?: boolean;
        tasks: Task[][];
        thought?: string;
        response?: string;
        taskStatus?: MESSAGE.MsgItem["taskStatus"];
        planList?: PlanItem[];
        timeline?: TimelineEntry[];
        metrics?: {
          status?: RunStatus;
        };
        /** 上下文占用（SSE context_usage） */
        contextUsage?: ContextUsage;
        startedAt?: string;
        finishedAt?: string;
        runDurationMs?: number;
        runTimingSource?: MESSAGE.ReplayTiming["source"];
        /** 当前 chat 是否已经用单 run replay 补齐过过程事件。 */
        replayLoaded?: boolean;
        /**
         * 该 chat 的可见过程/conclusion 已由 canonical timeline 投影生成。
         *
         * <p>控制流仍可能保留 `multiAgent.tasks` 供重连、HITL、工作区选择使用；
         * 展示层必须认这个标记，不能再从 `multiAgent` 派生第二套 `tasks`。</p>
         */
        timelineProjected?: boolean;
        /**
         * 投影时控制流任务事实的签名。
         *
         * <p>实时事件会继续原地改 `multiAgent.tasks`；签名一旦变化，说明
         * 当前展示已经落后于控制事实，必须重新投影或暂时回退派生层。</p>
         */
        timelineProjectedFactsSignature?: string;
        /** 后端是否允许从该摘要进入单 run replay。 */
        replayAvailable?: boolean;
        /** 后台任务唤醒轮：不渲染用户气泡，只展示「后台任务已完成」系统条。 */
        backgroundWake?: boolean;
        /** run 的显式来源；continuation 只由协议字段决定，不再靠空 query 猜。 */
        runKind?: "user" | "background_wake" | "continuation";
      }
    >;

    export type ContextUsage = {
      max: number;
      promptTokens?: number;
      sys?: number;
      tools?: number;
      history?: number;
    };

    export type TimelineEntry = {
      seq: number;
      type: string;
      subType?: string;
      area: string;
      title: string;
      content?: string;
      taskId?: string;
      taskOrder?: number;
      messageIdExt?: string;
      isFinal: boolean;
      status?: string;
      payload?: Record<string, unknown>;
    };

    type PlanItem = {
      name: string;
      list: string[];
    };

    export type TFile = {
      name: string;
      url: string;
      type: string;
      size: number;
      requestId?: string;
      artifactRole?: string;
      previewUrl?: string;
      downloadUrl?: string;
      missing?: boolean;
      missingReason?: string;
      resourceKey?: string;
      mimeType?: string | null;
      originFileName?: string;
      relativePath?: string;
    };

    export type TInputInfo = {
      files?: TFile[];
      message: string;
      /**
       * 本次提交的不可变会话身份快照。
       *
       * 首条消息必须携带它；缺失时调用方只能回退到“当前会话”，并记录警告。
       */
      target?: import("@/types/conversation").ConversationTarget;
      collaborationMode: import("@/utils/agentMode").CollaborationMode;
      /** 普通模式选中的 Agent；集群模式为空。 */
      agentKey?: string | null;
      /** 本轮模型 modelId 或上游 modelName；空=后端默认 */
      model?: string;
      /** 深度思考（本轮） */
      thinking?: boolean;
      /** low | medium | high */
      thinkingEffort?: string;
      /** 本轮强制进入 plan mode（PlanExecute 会话的计划按钮） */
      forcePlanMode?: boolean;
    };

    export type Task = CuteType.Merge<
      MESSAGE.Task,
      {
        resultMap: CuteType.Merge<
          MESSAGE.ResultMap,
          {
            searchResult?: CuteType.Merge<
              MESSAGE.SearchResult,
              {
                docs: MESSAGE.Doc[];
              }
            >;
            code?: string;
          }
        >;
        id: string;
        children?: Task[];
      }
    >;

    export type AgentDetailTarget = {
      tool: Task;
      chat: ChatItem;
    };

    export type OpenTaskHandler = (
      task: Task,
      chat: ChatItem,
      backTarget?: AgentDetailTarget
    ) => void;

    export type OpenFileHandler = (
      file: TFile,
      chat: ChatItem,
      backTarget?: AgentDetailTarget
    ) => void;

    export type FileList = MESSAGE.FileInfo;

    type PlanStatus = MESSAGE.PlanStatus;

    export type Plan = MESSAGE.Plan;
    export type PlannerRound = MESSAGE.PlannerRound;

    export type Product = {
      name: string;
      img: string;
      type: string;
      placeholder: string;
      color: string;
    };

    export type ConversationHistory = {
      id: string;
      sessionId: string;
      title: string;
      productType: string;
      collaborationMode: import("@/utils/agentMode").CollaborationMode;
      /** 普通模式绑定的 Agent；集群模式为空。 */
      mainAgentKey?: string | null;
      mainAgentDisplayName?: string | null;
      /** 会话级模型标识（库值）；null/undefined 表示用户从未显式选择过。 */
      sessionModel?: string | null;
      /** 会话级深度思考开关（库值）；null/undefined 表示未显式选择。 */
      sessionThinking?: boolean | null;
      /** 会话级思考强度（库值）；null/undefined 表示用默认。 */
      sessionThinkingEffort?: string | null;
      createdAt: number;
      updatedAt: number;
      chatTitle: string;
      chatList: ChatItem[];
      historyNextCursor?: string | null;
      historyHasMore?: boolean;
      /** 刷新/切换会话时从后端恢复的 Todo 当前状态。 */
      sessionTasks?: import("@/services/agentConversation").ConversationSessionTaskSnapshot | null;
    };

    export type ConversationSessionItem = import("@/services/agentConversation").ConversationSessionItem;
    export type ConversationHistoryDetail = import("@/services/agentConversation").ConversationHistoryDetail;
    export type ConversationHistoryPage = import("@/services/agentConversation").ConversationHistoryPage;
    export type ConversationRunSummary = import("@/services/agentConversation").ConversationRunSummary;
    export type ConversationRunReplay = import("@/services/agentConversation").ConversationRunReplay;
    export type ConversationHistoryRunDetail = import("@/services/agentConversation").ConversationHistoryRunDetail;
    export type ConversationReplayFrame = import("@/services/agentConversation").ConversationReplayFrame;
    export type ConversationSessionTaskSnapshot = import("@/services/agentConversation").ConversationSessionTaskSnapshot;
  }
}
