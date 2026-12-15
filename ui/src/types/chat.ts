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
         * 乐观壳在 POST 返回前是 false，此时 session 行尚未落库，不能建立行流；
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
         * <p>本字段只标记展示来源；控制流不再维护第二套任务树。</p>
         */
        timelineProjected?: boolean;
        /**
         * 历史字段：旧控制流任务签名。新链路由 canonical 行的 seq/watermark
         * 判断增量，不再依赖任务树签名。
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
      /** 当前窗口占用；实测为 prompt + completion，没有实测时使用后端估算值。 */
      used?: number;
      promptTokens?: number;
      completionTokens?: number;
      sys?: number;
      tools?: number;
      history?: number;
      breakdown?: ContextUsageBreakdownItem[];
      method?: string;
      confidence?: string;
      tokenizer?: string;
      /** measured 优先；estimate 只能在没有实测值时兜底。 */
      source?: "estimate" | "measured";
      /** 新一轮开始时沿用上一轮快照的标记；允许被本轮 estimate 帧替换。 */
      carried?: boolean;
    };

    export type ContextUsageBreakdownItem = {
      source: string;
      chars: number;
      tokens: number;
      tokenMethod?: string;
      confidence?: string;
      tokenizer?: string;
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
      /** 工作区文件内容版本；版本变化时预览 URL 也会变化。 */
      version?: string;
      modifiedAt?: number;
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
        /** 实时事件的 `searchResult.docs` 已被拍平为 `Doc[]`。 */
        searchResult?: CuteType.Merge<
          MESSAGE.SearchResult,
          {
            docs: MESSAGE.Doc[];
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
      chat: SessionTurnSummary,
      backTarget?: AgentDetailTarget
    ) => void;

    /**
     * 非展示消费者使用的“一轮 run”摘要。
     *
     * <p>名册、工作区文件、任务预览、输入框任务条只需要轮次身份和任务树，
     * 不需要、也不应该拿到一个完整的 {@link ChatItem}。这里只保留
     * `ChatItem` 的必填字段加消费者实际读取的可选字段：真实 `ChatItem`
     * （历史入口）和 canonical 行投影都满足它，消费者按需读取，不再用
     * `as unknown as` 伪造会话对象。</p>
     */
    export type SessionTurnSummary = {
      sessionId: string;
      requestId: string;
      query: string;
      files: TFile[];
      generatedFiles?: TFile[];
      plan?: MESSAGE.Plan;
      forceStop: boolean;
      tip?: string;
      multiAgent: MESSAGE.MultiAgent;
      conclusion?: Task;
      thought?: string;
      loading: boolean;
      tasks: Task[][];
      metrics?: {
        status?: RunStatus;
      };
      agentType?: MESSAGE.ResultMap["agentType"];
      backgroundWake?: boolean;
      runKind?: "user" | "background_wake" | "continuation";
      runTimingSource?: MESSAGE.ReplayTiming["source"];
      startedAt?: string;
      finishedAt?: string;
      runDurationMs?: number;
      replayLoaded?: boolean;
      replayAvailable?: boolean;
      timelineProjected?: boolean;
      contextUsage?: ContextUsage;
    };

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
      /** 标题来源：default / first_input / generated / delegated / custom */
      titleSource?: import("@/services/agentConversation").SessionTitleSource | null;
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
