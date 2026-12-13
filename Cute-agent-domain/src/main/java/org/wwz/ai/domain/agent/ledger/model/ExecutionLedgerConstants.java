package org.wwz.ai.domain.agent.ledger.model;

import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

/**
 * 执行账本常量。
 */
public final class ExecutionLedgerConstants {

    private ExecutionLedgerConstants() {
    }

    public static final int STATUS_RUNNING = 0;
    public static final int STATUS_SUCCESS = 1;
    public static final int STATUS_FAILED = 2;
    public static final int STATUS_TIMEOUT = 3;
    public static final int STATUS_STOPPED = 4;
    /** 执行片段已结束，等待外部输入（AskUserQuestion 等）；不算 RUNNING，不算失败 */
    public static final int STATUS_WAITING_INPUT = 5;

    public static final String FINISH_REASON_TIMEOUT = "timeout";
    public static final String ERROR_CODE_USER_STOP = "USER_STOP";
    public static final String ERROR_CODE_TASK_STOP = "TASK_STOP";
    public static final String ERROR_CODE_USER_CANCELLED = "USER_CANCELLED";
    public static final String ERROR_CODE_SERVER_RESTART = "SERVER_RESTART";
    public static final String ERROR_CODE_MODEL_STREAM_TIMEOUT = "MODEL_STREAM_TIMEOUT";
    public static final String ERROR_CODE_PROVIDER_NO_RESPONSE = "PROVIDER_NO_RESPONSE";

    /** 停止终态的规范用户可见摘要；账本、回放和投影必须共用同一句。 */
    public static final String STOPPED_USER_FACING_SUMMARY = "已停止。你可以继续发送新消息。";

    public static final String CALL_KIND_ASK = "ask";
    public static final String CALL_KIND_ASK_TOOL = "askTool";
    /** 内部会话压缩摘要，不进入 UI 回放主语义。 */
    public static final String CALL_KIND_INTERNAL_COMPACT = "internalCompact";
    /** 工具内部小模型抽取，不进入助手正文或最终回复。 */
    public static final String CALL_KIND_INTERNAL_TOOL_EXTRACT = "internalToolExtract";
    /** 截断终答恢复，不参与主 askTool 的 prompt cache 健康判断。 */
    public static final String CALL_KIND_INTERNAL_ASK_TOOL_RECOVERY = "internalAskToolRecovery";
    /** LTM flush/review fork 的内部 Agent 调用，不参与父会话 prompt cache 健康判断。 */
    public static final String CALL_KIND_INTERNAL_LTM_FORK = "internalLtmFork";

    public static final String ENTRY_AGENT_REACT = "react";
    public static final String ENTRY_AGENT_PLAN_SOLVE = "plan_solve";
    /** 子智能体：挂在子会话自己的 run 上，计数不计入父 run。 */
    public static final String ENTRY_AGENT_SUBAGENT = "subagent";

    public static final String ARTIFACT_ROLE_INPUT = "input";
    public static final String ARTIFACT_ROLE_OUTPUT = "output";

    public static final String VISIBILITY_VISIBLE = "visible";
    public static final String VISIBILITY_INTERNAL = "internal";

    public static final String SOURCE_TYPE_USER_UPLOAD = "user_upload";
    public static final String SOURCE_TYPE_TOOL_OUTPUT = "tool_output";

    public static final String REQUEST_SOURCE_AGENT = "agent";
    public static final String REQUEST_SOURCE_WORKSPACE = "workspace";

    /** 会话无有效标题时的占位标题，读写两侧共用。 */
    public static final String DEFAULT_SESSION_TITLE = "新对话";

    /** 后台任务完成后自动唤醒轮的展示文本；runKind 派生与前端提示共用同一语义。 */
    public static final String BACKGROUND_WAKE_DISPLAY_QUERY = "后台任务已完成，正在继续处理";

    /** 普通用户发起的 run。 */
    public static final String RUN_KIND_USER = "user";

    /** 后台任务完成后自动开启的新 run。 */
    public static final String RUN_KIND_BACKGROUND_WAKE = "background_wake";

    /** run 触发来源：后台任务完成唤醒。 */
    public static final String TRIGGER_SOURCE_BACKGROUND_TASK = "background_task";

    /** run 触发来源：普通用户提交；所有未显式标注的 run 都归一到这里。 */
    public static final String TRIGGER_SOURCE_USER = "user";

    /** run 触发来源：父 Agent 派发的子 Agent。 */
    public static final String TRIGGER_SOURCE_SUBAGENT = "subagent";

    /**
     * 由 run 触发来源派生展示语义。
     *
     * <p>旧数据没有 trigger_source 时保留文案兜底，避免历史唤醒轮被误判成用户轮。
     * 实时链路与冷回放必须共用同一判据，否则刷新前后轮次类型会漂移。</p>
     */
    public static String resolveRunKind(String triggerSource, String queryText) {
        String source = triggerSource == null ? "" : triggerSource.trim();
        if (TRIGGER_SOURCE_BACKGROUND_TASK.equals(source)) {
            return RUN_KIND_BACKGROUND_WAKE;
        }
        if (!source.isEmpty()) {
            return RUN_KIND_USER;
        }
        String query = queryText == null ? "" : queryText.trim();
        return BACKGROUND_WAKE_DISPLAY_QUERY.equals(query)
                ? RUN_KIND_BACKGROUND_WAKE
                : RUN_KIND_USER;
    }

    public static final String TOOL_PROVIDER_LOCAL = "local";
    public static final String TOOL_PROVIDER_MCP = "mcp";

    /**
     * 根据异常推导终态。用户取消不是失败，也不能被超时覆盖成 TIMEOUT。
     */
    public static int resolveFailureStatus(Throwable throwable) {
        boolean timeout = false;
        boolean cancelled = false;
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof TimeoutException) {
                timeout = true;
            }
            if (current instanceof CancellationException || current instanceof InterruptedException) {
                cancelled = true;
            }
            Throwable next = current.getCause();
            current = next == current ? null : next;
        }
        // 用户取消必须无条件优先：底层的 socket 超时等 TimeoutException 可能只是取消的副产物，
        // 不能把用户主动停止改写成超时。
        if (cancelled) {
            return STATUS_STOPPED;
        }
        return timeout ? STATUS_TIMEOUT : STATUS_FAILED;
    }
}
