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
      /**
       * 文件身份 homePath：Home 相对逻辑 POSIX 路径
       * （如 `workspace/reports/a.md`）。relativePath 与它同义，
       * 保留作旧字段兼容；定位文件只认 homePath 精确匹配。
       */
      homePath?: string;
      relativePath?: string;
      /** 本轮 Composer 的稳定附件编号；未发送草稿前由前端分配。 */
      slot?: number;
      /** 附件类型：图片或普通文件。 */
      assetKind?: "image" | "file";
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

    export type OpenFileHandler = (file: TFile) => void;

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
      titleSource?: import("@/types/conversationSession").SessionTitleSource | null;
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
      /** 会话列表展示所需的账本元数据；由服务端摘要直接给出。 */
      status?: string;
      latestQueryText?: string;
      runCount?: number;
      finishedRunCount?: number;
      failedRunCount?: number;
      subSessionCount?: number;
      /** 刷新/切换会话时从后端恢复的 Todo 当前状态。 */
      sessionTasks?: import("@/types/conversationSession").ConversationSessionTaskSnapshot | null;
    };

    export type ConversationSessionItem = import("@/types/conversationSession").ConversationSessionItem;
    export type ConversationHistoryPage = import("@/types/conversationSession").ConversationHistoryPage;
    export type ConversationRunSummary = import("@/types/conversationSession").ConversationRunSummary;
    export type ConversationSessionTaskSnapshot = import("@/types/conversationSession").ConversationSessionTaskSnapshot;
  }
}
