package org.wwz.ai.domain.agent.runtime.planmode;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.BaseAgent;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.prompt.PlanSolvePrompt;

/**
 * Plan Mode 提示注入。
 *
 * <p>完整规则和周期提醒都放在消息上下文中，不能改写运行期 system prompt，
 * 否则会话稳定前缀和提示词快照会失效。</p>
 */
public final class PlanModePromptInjector {

    public static final String PLAN_MODE_INSTRUCTIONS_MARKER = "PLAN_MODE_INSTRUCTIONS_V2";
    public static final String PLAN_MODE_SPARSE_MARKER = "PLAN_MODE_SPARSE_V2";
    public static final String PLAN_MODE_EXIT_MARKER = "PLAN_MODE_EXIT_V1";

    /** 每 N 步注入一次 sparse/full 提醒。 */
    public static final int STEPS_BETWEEN_ATTACHMENTS = 10;
    /** 每 N 次附件用一次完整指引，其余 sparse */
    public static final int FULL_EVERY_N_ATTACHMENTS = 5;

    /**
     * 进入 plan 后硬只读，覆盖其它指令。
     */
    public static final String PLAN_MODE_INSTRUCTIONS = """
            Plan mode is active. The user indicated that they do not want you to execute yet -- you MUST NOT make any edits (with the exception of the plan file mentioned below), run any non-readonly tools (including changing configs or making commits), or otherwise make any changes to the system. This supercedes any other instructions you have received. (%s)

            ## Plan File
            - Write/edit ONLY `.cute/plan.md` (workspace_write path=.cute/plan.md). This is a logical path backed by session-state DB, not a workspace file; it is the only plan storage.
            - Build the plan incrementally in that file. Prefer editing the existing plan over rewriting from scratch when it already exists.

            ## Hard constraints
            - NO business code/config/data edits. NO report/image/script side effects.
              - Read-only tools OK: workspace_read/list/glob/grep, skill_view/skills_search, and external search (web_search / deep_search / web_fetch). Reading is never restricted; only writes and local commands are.
              - Plan mode constrains only the main agent. Agent subagents keep their own tool pool and may search or write files.
            - Clarify with ask_user_question when needed. NEVER use ask_user_question to ask "is the plan OK?" — that is exit_plan_mode's job.
            - When the plan is ready, call exit_plan_mode with the complete plan Markdown in the required `plan` parameter. The tool saves the plan to session-state DB (logical path `.cute/plan.md`); do not rely on a file as an implicit input. The system will WAIT for user approval; you cannot self-approve.

            ## Workflow
             1. Understand the request (read-only exploration; use an Agent subtask if helpful)
            2. Design approach and note critical files
             3. ask_user_question only for real requirement ambiguities
             4. Prepare the final plan Markdown
             5. Call exit_plan_mode with the complete plan in `plan` — the tool saves it to session-state DB; implement only after approval

            Pure Q&A with no implementation: you may answer in natural language without tools, still without editing files.
            """.formatted(PLAN_MODE_INSTRUCTIONS_MARKER);

    public static final String PLAN_MODE_SPARSE = """
            <system-reminder>
            (%s) Plan mode still active. Read-only except plan file (.cute/plan.md). End turns with ask_user_question (clarifications) or exit_plan_mode (plan approval). Never self-approve. Never edit business files.
            </system-reminder>
            """.formatted(PLAN_MODE_SPARSE_MARKER);

    public static final String PLAN_MODE_EXIT = """
            <system-reminder>
            (%s) You have exited plan mode. You can now make edits, run tools, and implement.
            If the existing todo list does not already reflect the approved plan, update it once with todo_write before implementation. Do not call todo_write repeatedly unless the task list changes.
            The approved plan text is in the previous exit_plan_mode tool result (## Approved Plan).
            </system-reminder>
            """.formatted(PLAN_MODE_EXIT_MARKER);

    private PlanModePromptInjector() {
    }

    public static String ensurePlanModeInstructions(String systemPrompt) {
        String base = systemPrompt == null ? "" : systemPrompt.replace("\r\n", "\n").replace('\r', '\n');
        // 已有当前标记时直接返回，避免重复追加。
        if (base.contains(PLAN_MODE_INSTRUCTIONS_MARKER)) {
            return base;
        }
        String block = PLAN_MODE_INSTRUCTIONS.trim();
        if (base.isBlank()) {
            return block + "\n";
        }
        return base.trim() + "\n\n" + block + "\n";
    }

    /**
     * 每步前调用：按 throttle 注入 sparse/full 提醒，或注入 plan_mode_exit。
     *
     * <p>完整规则只进入消息上下文，不修改 system prompt。</p>
     */
    public static void injectStepReminders(BaseAgent agent) {
        if (agent == null || agent.getContext() == null || agent.getMemory() == null) {
            return;
        }
        AgentContext context = agent.getContext();
        if (context.isSubAgent()) {
            return;
        }
        PlanModeState state = context.getPlanModeState();
        if (state == null) {
            return;
        }

        if (state.isNeedsPlanModeExitAttachment() && !state.isPlanMode()) {
            agent.getMemory().addMessage(Message.userMessage(PLAN_MODE_EXIT.trim(), null));
            state.clearExitAttachmentFlag();
            return;
        }

        if (!state.isPlanMode()) {
            return;
        }

        state.tickStep();
        int steps = state.getStepsSincePlanAttachment();
        boolean first = state.getPlanAttachmentCount() == 0;
        if (!first && steps < STEPS_BETWEEN_ATTACHMENTS) {
            return;
        }

        int attachments = state.getPlanAttachmentCount();
        // 首条必须带全文；之后用 sparse，周期性补全文防止长会话淡忘。
        boolean useFull = shouldAttachFull(attachments);
        String body = useFull
                ? "<system-reminder>\n" + PLAN_MODE_INSTRUCTIONS.trim() + "\n</system-reminder>"
                : PLAN_MODE_SPARSE.trim();
        agent.getMemory().addMessage(Message.userMessage(body, null));
        state.markPlanAttachmentInjected();
    }

    /**
     * 本次提醒是否要带全文。
     *
     * @param attachments 已注入的提醒条数（首条为 0）
     */
    public static boolean shouldAttachFull(int attachments) {
        return attachments <= 0 || attachments % FULL_EVERY_N_ATTACHMENTS == 0;
    }

    public static String buildApprovedPlanToolResult(String planContent, String planFilePath, String restoredMode) {
        StringBuilder sb = new StringBuilder();
        sb.append("User has approved your plan. You can now start coding.\n");
        sb.append("If the existing todo list does not already reflect the approved plan, update it once with todo_write before implementation.\n");
        sb.append("Do not call todo_write repeatedly unless the task list changes.\n");
        sb.append("Restored mode=").append(StringUtils.defaultIfBlank(restoredMode, "default")).append(".\n");
        if (StringUtils.isNotBlank(planFilePath)) {
            // 只展示相对/虚拟路径；任何绝对路径（含 Windows 盘符与规范化 UNC）都视为敏感，统一脱敏。
            String visible = planFilePath.replace('\\', '/');
            if (visible.startsWith("/") || visible.matches("(?i)^[a-z]:/.*")) {
                visible = PlanArtifactStore.RELATIVE_PLAN_PATH;
            }
            sb.append("Plan saved to: ").append(visible).append("\n");
        }
        sb.append("\n## Approved Plan:\n\n");
        sb.append(StringUtils.defaultString(planContent));
        sb.append("\n");
        return sb.toString();
    }

    public static String buildRejectedPlanToolResult(String feedback) {
        return "User rejected the plan and remains in plan mode.\n"
                + "Feedback: " + StringUtils.defaultIfBlank(feedback, "(none)") + "\n"
                + "Please revise the plan based on the feedback and call exit_plan_mode again when ready.\n";
    }

    public static String ensurePlanSolveWithPlanModeGuidance(String systemPrompt) {
        return ensurePlanModeInstructions(PlanSolvePrompt.ensureOrchestration(systemPrompt));
    }
}
