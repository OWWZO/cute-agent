declare global {
  // eslint-disable-next-line @typescript-eslint/no-namespace
  namespace MESSAGE {
    type PlanStatus = 'not_started' | 'in_progress' | 'completed'

    type ToolResult = {
      toolName: string
      toolResult: string
      toolCallId?: string
      toolParam?: {
        query: string
      }
    }

    // 接口数据
    type MsgItem = {
      logId: number
      name: string
      createTime: string
      agentId: string
      deleted: boolean
      sessionId: string
      requestId: string
      question: Question
      answer: Answer
      taskStatus: number
    }

    interface Question {
      query: string
      agentId: number
      sessionId: string
      requestId: string
      file: FileInfo
      files: FileInfo[]
      erp: string
      reAnswer: boolean
      token: string
      /**
       * 记录一些数据类型
       */
      extParams: ExtParams
      type: string
      commandCode: string
      multiAgentReAnswer: boolean
      traceId: string
      nextMessageKey: string
      isStream: string
      callbackUrl: string
    }

    interface ExtParams {
      isMultiAgent: boolean
    }
    interface Answer {
      status: string
      response: string
      responseAll: string
      finished: boolean
      useTimes: number
      useTokens: number
      resultMap: ResultMap
      responseType: string
      voiceUrl: string
      traceId: string
      reqId?: string
      encrypted: boolean
      thinkContent?: string
      thinkStatus?: string
      runningLog: string
      query: string
      messages: string
      packageType: string
      errorMsg: string
      eventSeq?: number
      retryMs?: number
    }

    interface MultiAgent {
      tasks: Task[][]
      plan?: Plan
      /** 后端事件字段为 snake_case，前端保留原始键名。 */
      plan_thought?: string
      plannerRounds?: PlannerRound[]
    }

    interface PlannerRound {
      plannerRoundId: string
      planThought?: string
      planThoughtFinal?: boolean
      planThoughtMessageId?: string
      planThoughtTaskId?: string
      plan?: Plan
      planMessageId?: string
      planTaskId?: string
    }

    interface Plan {
      taskId?: string;
      notes: string[]
      stages: string[]
      title: string
      stepStatus: PlanStatus[]
      steps: string[]
    }

    type ReplayTiming = import("./agentRuntime").ReplayTiming;

    /**
     * 任务行。
     *
     * 业务字段直接挂在任务顶层；不再有 `resultMap` 这一层信封。
     * 字段集合复用 `ResultMap`，保证一次校验、一处类型。
     */
    interface Task extends ResultMap {
      messageTime: string
      task?: string
      taskId?: string
      messageType: string
      artifactRefs?: ArtifactReference[]
      requestId: string
      messageId: string
      finish: boolean
      isFinal: boolean
      toolThought?: string
      /** 原生 CoT：llm_reasoning 事件正文（历史事件也可能落在顶层而非 resultMap） */
      reasoningContent?: string
      digitalEmployee?: string
      plan?: Plan
      result?: string
      taskSummary?: string
      /**
       * agent_stream 全文快照帧专用：true 表示本轮调了工具、循环还会继续，
       * 前端据此把本段发言封口成时间线上独立的助手文本行（对齐 ZCode 行模型）。
       */
      moreRounds?: boolean
      fileList?: FileInfo[]
      /** 工具结果既可能是标准对象，也可能是旧事件里的纯文本或任意 JSON。 */
      toolResult?: ToolResult | string | Record<string, unknown>
      planThought?: string
      plannerRoundId?: string
      id: string
      timing?: ReplayTiming
      durationMs?: number
      /** @deprecated 历史兼容字段；新代码使用 durationMs（毫秒）。 */
      duration_ms?: number
      /** @deprecated 统一使用 durationMs/elapsedMs（均为毫秒）。 */
      elapsedMs?: number
      /** @deprecated 统一使用 elapsedMs（毫秒），保留用于历史结果回放。 */
      subAgentElapsedMs?: number
    }

    interface EventData {
      messageOrder?: number
      messageType: string
      artifactRefs?: ArtifactReference[]
      messageId?: string
      taskId?: string
      taskOrder?: number
      timing?: ReplayTiming
      requestId?: string
      isFinal?: boolean
      planThought?: string
      plannerRoundId?: string
      result?: string
      stage?: Record<string, unknown>
    }

    interface ArtifactReference {
      requestId?: string
      artifactRole?: string
      artifactType?: string
      displayName?: string
      relativePath?: string
      originFileName?: string
      resourceKey?: string
      downloadUrl?: string | null
      previewUrl?: string | null
      fileSize?: number | null
      mimeType?: string | null
      missing?: boolean
      missingReason?: string | null
    }

    interface ResultMap {
      multiAgent?: MultiAgent
      eventResult?: EventResult
      agentType?: number
      searchResult?: SearchResult
      /** 服务端专用卡的阶段载荷（如 deep_search 的 extend/search/report）。 */
      stage?: Record<string, unknown>
       messageType?: string
       requestId?: string
       sessionId?: string
       query?: string
      isFinal?: boolean
      searchFinish?: boolean
      answer?: string
      chapterId?: string
      chapterTitle?: string
      chapterContent?: string
      chapterOrder?: number
      chapterSummary?: string
      chapterStreaming?: boolean
      /** deep_search 分章总结缓存，key 为 chapterId 或章节标题 */
      chapters?: Record<string, DeepSearchChapterState>
      taskSummary?: string
       fileList?: FileInfo[]
       fileInfo?: FileInfo[]
       /** file 事件仅用于会话文件列表，不应自动打开工作区预览 */
       fileListOnly?: boolean
       command?: string
      /** Responses 协议的 function_call item id；用于合并同一工具的分片。 */
      toolItemId?: string
      primaryFileName?: string
      previewUrl?: string
      downloadUrl?: string
      data?: string
      codeOutput?: string
      /** 原生 CoT：llm_reasoning 事件正文 */
      reasoningContent?: string
      requestsId?: string
      resultType?: string;
      eventData?: EventData
      code?: string;
      tip?: string;
      task?: string;
      canvas_id?: string
      seq?: number
      status?: string
      answers?: Record<string, string | true>
      controlId?: string
      streamUrl?: string
      holdUntil?: number
      reason?: string
      toolName?: string
      toolCallId?: string
      toolInvocationId?: string | number
      /** 产出该行事件的模型轮次；实时与回放共用 llm:<id> 作为轮次身份。 */
      llmInvocationId?: number | string | null
      toolProvider?: string
      dispatchIndex?: number
      summary?: string
      /** tool_call 流式阶段的当前累计参数文本，可能尚未形成合法 JSON */
      argumentsText?: string
       /** 累计原始入参（与 argumentsText 同义，优先用于展示） */
      argumentsRaw?: string
      /** 流式 tool_call 卡片稳定键（后端 streamKey，messageId 同源） */
      streamToolKey?: string
      streamToolIndex?: number
      /** 参数流是否仍在增长（tool_call_delta 期间 true；终态 false） */
      argsStreaming?: boolean
      /** 预览因安全截断而省略了尾部内容 */
      truncated?: boolean
      /** MCP 工具执行进度（仅实时展示，不进入历史回放事实） */
      progressText?: string
      progressCurrent?: number
      progressTotal?: number
      progressPercent?: number
      errorMsg?: string
      /** 机器可读工具失败信号，例如 MCP_COOLDOWN */
      errorCode?: string
      input?: Record<string, unknown>
      toolParam?: Record<string, unknown>
       /** 子 Agent 工具事件挂到父 Agent tool_use 下 */
      parentToolUseId?: string
      /** Phase 3 父流摘要帧（subagent_start / subagent_end）用的父 tool_call id */
      parentToolCallId?: string
      /** 子会话内唯一派发标识（等于 agentId） */
      delegationId?: string
      subAgentId?: string
      subAgentType?: string
      subAgentDescription?: string
      /** 后台子 Agent（Dock）；也可出现在 input.run_in_background */
      runInBackground?: boolean
      run_in_background?: boolean
      /**
       * subagent_progress 投影字段（挂在父 Agent 卡片 resultMap 上，不进时间线）。
       * kind: heartbeat | text | line
       */
      subAgentProgressKind?: 'heartbeat' | 'text' | 'line' | string
      subAgentPhase?: string
      durationMs?: number
      /** @deprecated 历史兼容字段；新代码使用 durationMs（毫秒）。 */
      duration_ms?: number
      /** @deprecated 统一使用 durationMs/elapsedMs（均为毫秒）。 */
      elapsedMs?: number
      /** @deprecated 统一使用 elapsedMs（毫秒），保留用于历史结果回放。 */
      subAgentElapsedMs?: number
      subAgentLiveText?: string
      subAgentProgressLines?: string[]
      /** 真实子会话 ID（sub_{agentId}）：父 Agent 卡据此下钻子会话详情面板 */
      childSessionId?: string
      /** 子 Agent 本轮 run 的 requestId：父卡可据此直接订阅子会话实时轨迹 */
      childRequestId?: string
      /** 父流 subagent_end 帧携带的子代理终态摘要（观察结果之前的占位结论） */
      subAgentSummary?: string
      /** 工具流式输出行（未来 tool_output / 现有 codeOutput 归一） */
      toolOutputLines?: string[]
      /** 历史问数卡运行期阶段快照；think 是累计全文，不是增量片段。 */
      dataQuery?: {
        phase?: string
        phaseLabel?: string
        think?: string
        sql?: string
        /** 失败时最后成功进入的阶段，用于把时间线标在正确的节点上。 */
        failedPhase?: string
      }
      artifactRefs?: ArtifactReference[]
      plannerRoundId?: string
      refList?: {
        name: string
        pageContent: string
        sourceUrl: string
      }[],
      steps?: Steps[]
    }

    /** ResultMap 的步骤结构；与 Plan.steps（string[]）不是同一契约。 */
    interface Steps {
      status: string,
      goal: string
    }

    interface SearchResult {
      docs: Doc[][]
      query: string[]
      chapters?: DeepSearchChapterState[]
    }

    interface DeepSearchChapterState {
      chapterId?: string
      chapterTitle?: string
      chapterContent?: string
      chapterOrder?: number
      summary?: string
      streaming?: boolean
      queries?: string[]
      docs?: Doc[][]
      iterations?: DeepSearchIterationState[]
      stopReason?: string
      summaryVersion?: number
    }

    interface DeepSearchIterationState {
      round?: number
      review?: {
        sufficient?: boolean
        gaps?: string[]
      }
      search?: {
        queries?: string[]
        addedSources?: { id?: string; title?: string; url?: string }[]
        droppedSourceIds?: string[]
      }
      edit?: {
        applied?: boolean
        baseVersion?: number
        summaryVersion?: number
        ops?: {
          action?: string
          reason?: string
          before?: string
          after?: string
        }[]
      }
    }

    interface Doc {
      link: string
      doc_type: string
      title: string
      content: string
      publishedDate?: string
      faviconUrl?: string
      author?: string
    }

    interface FileInfo {
      fileName: string
      ossUrl: string
      fileSize: number
      domainUrl: string
      downloadUrl?: string
      missing?: boolean
      missingReason?: string
      resourceKey?: string
      relativePath?: string
      originFileName?: string
    }

    type EventResult = Record<string, unknown>
  }

}
