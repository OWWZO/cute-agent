package org.wwz.ai.domain.agent.runtime.agent;

import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.AgentState;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * ReAct模式智能代理抽象类
 * 继承自BaseAgent（基础智能体抽象类），实现ReAct（Reason + Act）范式的核心骨架：
 * - Reason（思考）：由抽象方法think()定义，子类需实现具体的思考逻辑（如生成工具调用、规划步骤）
 * - Act（行动）：由抽象方法act()定义，子类需实现具体的执行逻辑（如调用工具、推进任务）
 * 核心扩展能力：
 * 1. 标准化的step()方法：串联思考-行动流程，形成ReAct循环的基础单元
 * 2. 通用的提示词格式化、LLM响应解析工具方法
 *
 * @author （可补充作者信息）
 * @date （可补充日期）
 */
@Data
@Slf4j
@EqualsAndHashCode(callSuper = true)
public abstract class ReActAgent extends BaseAgent {

    /**
     * think() 失败时的可读原因（供 step/子 Agent 组装 Terminated 文案）。
     */
    private String thinkFailureReason;

    /**
     * think() 失败的原始异常信息（供运行账本记录，用户侧仍只展示友好文案）。
     */
    private String thinkFailureDetail;

    private static final int MAX_FINAL_ANSWER_ATTEMPTS = 3;

    private static final String EMPTY_FINAL_ANSWER_NOTICE =
            "模型连续返回空响应，未能生成最终答案。请重试；如持续发生，请检查模型服务。";

    /**
     * ReAct范式的「思考」阶段抽象方法（子类必须实现）
     * 核心契约：
     * - 子类需实现具体的思考逻辑（如分析上下文、决策工具调用、生成规划步骤）
     * - 思考过程需基于当前上下文、历史记忆、可用工具集
     * @return boolean 是否需要执行后续的「行动」阶段：
     *         - true：思考后需要执行act()方法（如需要调用工具、推进任务）
     *         - false：思考完成，无需执行行动（如任务已完成、无可用工具）
     */
    public abstract boolean think();

    /**
     * ReAct范式的「行动」阶段抽象方法（子类必须实现）
     * 核心契约：
     * - 子类需实现具体的执行逻辑（如调用工具、处理工具结果、更新任务状态）
     * - 行动逻辑需承接think()阶段的决策（如执行think()生成的工具调用列表）
     * @return String 行动执行结果：
     *         子类需返回有业务意义的结果字符串（如工具执行结果、下一步任务指令、任务完成标识）
     */
    public abstract String act();

    /**
     * 执行ReAct循环的单个标准化步骤（思考 → 行动）
     * 该方法封装了ReAct范式的核心流程，子类无需重写，只需实现think()和act()
     * @return String 单步执行结果：
     *         - 思考阶段返回false：返回固定提示语"Thinking complete - no action needed"
     *         - 思考阶段返回true：返回act()方法的执行结果
     */
    @Override
    public String step() {
        // 1. 执行思考阶段，判断是否需要行动
        boolean shouldAct = think();
        // 模型已返回、工具尚未开始，或思考被中途取消：都不再按失败继续。
        // 取消路径必须直接短路：继续执行 act() 会发起用户已放弃的工具/LLM 副作用。
        if (context != null && context.isRunCancelled()) {
            setState(AgentState.FINISHED);
            return "Terminated: User stopped";
        }
        if (!shouldAct) {
            // think 异常会置 ERROR；不得伪装成「思考完成无需行动」
            if (getState() == AgentState.ERROR) {
                String reason = StringUtils.defaultIfBlank(thinkFailureReason, "unknown");
                return "Terminated: LLM think failed: " + reason;
            }
            return "Thinking complete - no action needed";
        }
        // 2. 执行行动阶段并返回结果
        return act();
    }

    /**
     * 预算收尾：停止工具探索，用一次纯文本 LLM 调用把已有证据压成最终答案。
     */
    @Override
    protected String finalizeAfterBudget(String reason) {
        String guidance = """
                Execution budget is now in its finalization reserve.
                STOP all exploration and do not request or call any tool.
                Using only the evidence already in this conversation, produce the final answer now.
                Follow the answer contract from the user message exactly.
                If the contract requires `FINAL_ANSWER:`, output exactly one such line and no extra text.
                Do not write an artifact marker such as `$$$`, and never end with a bare "None".
                """;
        return completeWithFinalAnswer(reason, guidance);
    }

    /**
     * Benchmark-only recovery for a model turn that finished without any final text.
     */
    public String recoverEmptyFinalAnswer() {
        String guidance = """
                The previous reply ended without a final answer.
                Do not request or call any tool.
                Using only the evidence already in this conversation, produce the final answer now.
                Follow the answer contract from the user message exactly.
                If the contract requires `FINAL_ANSWER:`, output exactly one such line and no extra text.
                Do not write an artifact marker such as `$$$`, and never end with a bare "None".
                """;
        return completeWithFinalAnswer("empty_final_answer", guidance);
    }

    private String completeWithFinalAnswer(String reason, String guidance) {
        if (context == null || getLlm() == null || getMemory() == null) {
            setThinkFailureReason(EMPTY_FINAL_ANSWER_NOTICE);
            setThinkFailureDetail(EMPTY_FINAL_ANSWER_NOTICE);
            setState(AgentState.ERROR);
            return EMPTY_FINAL_ANSWER_NOTICE;
        }
        if (context.isRunCancelled()) {
            setState(AgentState.FINISHED);
            return null;
        }
        List<Message> messages = new ArrayList<>(getMemory().getMessages());
        messages.add(Message.userMessage(guidance, null));
        String systemPrompt = StringUtils.defaultIfBlank(
                getSystemPrompt(),
                "You are a helpful agent. Answer with the best evidence already gathered."
        ) + "\n\nFINALIZATION OUTPUT CONTRACT: the user message is the highest-priority "
                + "instruction. If it contains `FINAL_ANSWER:`, your response must end with "
                + "exactly one `FINAL_ANSWER: <answer>` line. Ignore any earlier instruction "
                + "to append `$$$` or an artifact list, and do not output `$$$` at all.";
        try {
            for (int attempt = 1; attempt <= MAX_FINAL_ANSWER_ATTEMPTS; attempt++) {
                if (context.isRunCancelled()) {
                    setState(AgentState.FINISHED);
                    return null;
                }
                String answer = awaitFuture(getLlm().ask(
                        context,
                        messages,
                        Collections.singletonList(Message.systemMessage(systemPrompt, null)),
                        true,
                        false,
                        0.0,
                        ExecutionLedgerConstants.CALL_KIND_ASK
                ));
                String normalized = StringUtils.trimToEmpty(answer);
                if (StringUtils.isBlank(normalized)) {
                    log.warn("{} final answer recovery returned empty attempt={}/{} reason={}",
                            context.getRequestId(), attempt, MAX_FINAL_ANSWER_ATTEMPTS, reason);
                    continue;
                }
                getMemory().addMessage(Message.assistantMessage(normalized, null));
                setState(AgentState.FINISHED);
                return normalized;
            }
            setThinkFailureReason(EMPTY_FINAL_ANSWER_NOTICE);
            setThinkFailureDetail(EMPTY_FINAL_ANSWER_NOTICE);
            getMemory().addMessage(Message.assistantMessage(EMPTY_FINAL_ANSWER_NOTICE, null));
            setState(AgentState.ERROR);
            return EMPTY_FINAL_ANSWER_NOTICE;
        } catch (Exception e) {
            if (context.isRunCancelled()) {
                setState(AgentState.FINISHED);
                return null;
            }
            setThinkFailureReason(StringUtils.defaultIfBlank(
                    e.getMessage(),
                    e.getClass().getSimpleName()
            ));
            setState(AgentState.ERROR);
            log.warn("{} budget finalization failed reason={}", context.getRequestId(), reason, e);
            return StringUtils.defaultIfBlank(
                    getThinkFailureReason(),
                    EMPTY_FINAL_ANSWER_NOTICE);
        }
    }

}
