package org.wwz.ai.domain.agent.runtime.tool.common;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.BackgroundSubAgentExecutor;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolCancellationPolicy;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolOutputSchemas;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 主 Agent 派发子 Agent 的工具入口。只创建新子 Agent。
 * 默认同步阻塞；run_in_background=true 时等子会话就绪后返回 async_launched。
 */
@Slf4j
public class AgentDispatchTool implements BaseTool {

    public static final String NAME = "agent";

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.SESSION, false, true, true).toBuilder()
                .cancellation(ToolCancellationPolicy.supported(
                        ToolCancellationPolicy.Cleanup.REQUIRED, "子 Agent 已停止"))
                .outputSchema(ToolOutputSchemas.agent())
                .build();
    }

    @Override
    public String getDescription() {
        return buildDescription(null);
    }

    /** 可用 subagent_type 清单来自运行时注册表，只能从 context 取。 */
    @Override
    public String getDescription(AgentContext context) {
        return buildDescription(context);
    }

    private String buildDescription(AgentContext context) {
        SubAgentRegistry subAgentRegistry = resolveSubAgentRegistry(context);
        return AgentToolDescriptionBuilder.describe(subAgentRegistry);
    }

    @Override
    public Map<String, Object> toParams() {
        return buildParams(null);
    }

    /** subagent_type 候选同样来自运行时注册表。 */
    @Override
    public Map<String, Object> toParams(AgentContext context) {
        return buildParams(context);
    }

    private Map<String, Object> buildParams(AgentContext context) {
        SubAgentRegistry subAgentRegistry = resolveSubAgentRegistry(context);
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("type", "string");
        description.put("description", "A short (3-5 word) description of the task");

        Map<String, Object> prompt = new LinkedHashMap<>();
        prompt.put("type", "string");
        prompt.put("description", "The task for the agent to perform");

        Map<String, Object> subagentType = new LinkedHashMap<>();
        subagentType.put("type", "string");
        subagentType.put("description",
                "Optional. Omit to use general-purpose. Available values are listed in enum.");
        if (subAgentRegistry != null) {
            TreeSet<String> typeNames = new TreeSet<>(subAgentRegistry.listTypeNames());
            if (!typeNames.isEmpty()) {
                subagentType.put("enum", List.copyOf(typeNames));
            }
        }

        Map<String, Object> runInBackground = new LinkedHashMap<>();
        runInBackground.put("type", "boolean");
        runInBackground.put("description",
                "Set to true to run this agent in the background. You will be notified when it completes.");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("description", description);
        properties.put("prompt", prompt);
        properties.put("subagent_type", subagentType);
        properties.put("run_in_background", runInBackground);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("description", "prompt"));
        return parameters;
    }

    @Override
    @SuppressWarnings("unchecked")
    public Object execute(Object input, AgentContext agentContext) {
        try {
            Map<String, Object> params = input instanceof Map
                    ? (Map<String, Object>) input
                    : JSON.parseObject(JSON.toJSONString(input), Map.class);
            if (params == null) {
                return ToolResultPayload.failureFrom("agent 执行失败：参数为空", null);
            }

            String description = trimToString(params.get("description"));
            String prompt = trimToString(params.get("prompt"));
            String subagentType = trimToString(params.get("subagent_type"));
            String resumeAgentId = trimToString(params.get("resume_agent_id"));
            boolean background = coerceBoolean(params.get("run_in_background"));

            if (StringUtils.isNotBlank(resumeAgentId)) {
                return ToolResultPayload.failureFrom(
                        "agent 执行失败：resume_agent_id 已移除。请用 send_message(to=\""
                                + resumeAgentId + "\", summary=…, message=…) 指导运行中的子 Agent 或唤醒已结束的子 Agent。",
                        Map.of("hint", "send_message(to=\"" + resumeAgentId + "\", summary=\"…\", message=\"…\")",
                                "agentId", resumeAgentId));
            }
            if (StringUtils.isBlank(prompt)) {
                return ToolResultPayload.failureFrom("agent 执行失败：prompt 不能为空", null);
            }
            if (StringUtils.isBlank(description)) {
                return ToolResultPayload.failureFrom("agent 执行失败：description 不能为空", null);
            }
            if (agentContext.isRunCancelled()) {
                return ToolResultPayload.failureFrom(
                        "agent 执行失败：父 run 已停止，不再创建子 Agent",
                        Map.of("cancelled", Boolean.TRUE)
                );
            }
            SubAgentRunner subAgentRunner = agentContext.subAgentRunner();
            if (subAgentRunner == null) {
                return ToolResultPayload.failureFrom("agent 执行失败：SubAgentRunner 未注入", null);
            }

            // 必须在当前线程捕获：currentToolArtifactSource 是 ThreadLocal，
            // 后台线程不会继承，否则子事件丢失 parentToolUseId 并泄漏到主时间线。
            String parentToolUseId = captureParentToolUseId(agentContext);
            return subAgentRunner.launch(
                    agentContext, description, prompt, subagentType, background,
                    parentToolUseId, NAME);
        } catch (Exception e) {
            log.error("Agent dispatch tool failed", e);
            String msg = "agent 执行失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            return ToolResultPayload.failureFrom(msg, null);
        }
    }

    /**
     * 后台任务清空后，只有父 run 已经 finishRun 才允许关观察流。
     */
    public static boolean shouldSettleParentStream(AgentContext parent) {
        return BackgroundSubAgentExecutor.shouldSettleParentStream(parent);
    }

    private static String captureParentToolUseId(AgentContext parent) {
        if (parent == null || parent.getCurrentToolArtifactSource() == null) {
            return null;
        }
        return StringUtils.trimToNull(parent.getCurrentToolArtifactSource().getToolCallId());
    }

    private static String trimToString(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    /** 子 Agent 执行器与 context 同源：装配期已挂到运行时依赖上。 */
    /** 子 Agent 定义表与 context 同源：描述里的 subagent_type 清单由此生成。 */
    /** 子 Agent 注册表只在本工具使用，不值得单开 AgentContext getter。 */
    private static SubAgentRegistry resolveSubAgentRegistry(AgentContext context) {
        if (context == null || context.getRuntimeDependencies() == null) {
            return null;
        }
        return context.getRuntimeDependencies().getOptionalSubAgentRegistry();
    }

    private static boolean coerceBoolean(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim().toLowerCase();
        return "true".equals(text) || "1".equals(text) || "yes".equals(text);
    }
}
