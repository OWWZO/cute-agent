package org.wwz.ai.domain.agent.runtime.tool.common.planmode;

/**
 * Todo / Plan Mode 工具名常量。
 * TodoWrite 是唯一的会话 Todo 写入工具。
 */
public final class TaskToolNames {

    public static final String TASK_STOP = "task_stop";
    public static final String SEND_MESSAGE = "send_message";
    public static final String AGENT_LIST = "agent_list";
    public static final String TODO_WRITE = "todo_write";
    public static final String ENTER_PLAN_MODE = "enter_plan_mode";
    public static final String EXIT_PLAN_MODE = "exit_plan_mode";

    /** SSE 消息类型：会话任务列表快照 */
    public static final String SESSION_TASKS_EVENT = "session_tasks";

    private TaskToolNames() {
    }
}
