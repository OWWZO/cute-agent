package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.prompt.AgentExecutionRole;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.prompt.PlanSolvePrompt;
import org.wwz.ai.domain.agent.runtime.prompt.PromptAssembler;
import org.wwz.ai.domain.agent.runtime.prompt.PromptAssemblyContext;
import org.wwz.ai.domain.agent.runtime.prompt.PromptBundle;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;

import java.util.List;
import java.util.Set;

public class PromptAssemblerTest {

    @Test
    public void mainAgentAndWorkerShareIdentityAndUserContract() {
        PromptBundle main = PromptAssembler.assemble(PromptAssemblyContext.builder()
                .role(AgentExecutionRole.MAIN)
                .agentKey("data-analysis")
                .agentDirective("数据分析领域职责")
                .includeMemoryGuidance(false)
                .build());
        PromptBundle worker = PromptAssembler.assemble(PromptAssemblyContext.builder()
                .role(AgentExecutionRole.WORKER)
                .agentKey("data-analysis")
                .agentDirective("数据分析领域职责")
                .includeMemoryGuidance(false)
                .build());

        Assert.assertTrue(main.systemPrompt().contains(AgentPrompt.AGENT_CORE_RULES));
        Assert.assertTrue(worker.systemPrompt().contains(AgentPrompt.AGENT_CORE_RULES));
        Assert.assertTrue(main.systemPrompt().contains("数据分析领域职责"));
        Assert.assertTrue(worker.systemPrompt().contains("数据分析领域职责"));
        Assert.assertTrue(worker.systemPrompt().contains(AgentPrompt.USER_FACING_REPLY_CONTRACT_MARKER));
        Assert.assertFalse(worker.systemPrompt().contains("COORDINATOR_FACING_REPLY_CONTRACT_V1"));
    }

    @Test
    public void coordinatorHasCoreRoleAndSortedWorkerCatalog() {
        SubAgentDefinition research = definition("research", "深度研究");
        SubAgentDefinition code = definition("code", "代码任务");
        String catalog = PromptAssembler.formatWorkerCatalog(List.of(research, code));
        PromptBundle bundle = PromptAssembler.assemble(PromptAssemblyContext.builder()
                .role(AgentExecutionRole.COORDINATOR)
                .workerCatalog(catalog)
                .includeAgentDispatchGuidance(true)
                .includeMemoryGuidance(false)
                .build());

        Assert.assertTrue(bundle.systemPrompt().contains(AgentPrompt.AGENT_CORE_RULES));
        Assert.assertTrue(bundle.systemPrompt().contains(PlanSolvePrompt.ORCHESTRATION_MARKER));
        Assert.assertTrue(bundle.systemPrompt().contains("`code`: 代码任务"));
        Assert.assertTrue(bundle.systemPrompt().contains("`research`: 深度研究"));
        Assert.assertTrue(bundle.systemPrompt().indexOf("`code`") < bundle.systemPrompt().indexOf("`research`"));
        Assert.assertFalse(bundle.systemPrompt().contains("完整系统提示词"));
    }

    @Test
    public void sameInputProducesStableHashAndSectionOrder() {
        PromptAssemblyContext context = PromptAssemblyContext.builder()
                .role(AgentExecutionRole.MAIN)
                .agentKey("general-purpose")
                .agentDirective("通用领域职责")
                .includeMemoryGuidance(false)
                .build();

        PromptBundle first = PromptAssembler.assemble(context);
        PromptBundle second = PromptAssembler.assemble(context);

        Assert.assertEquals(first.systemPrompt(), second.systemPrompt());
        Assert.assertEquals(first.promptHash(), second.promptHash());
        Assert.assertEquals(first.sectionNames(), second.sectionNames());
    }

    @Test
    public void disabledCapabilitiesDoNotLeakGuidance() {
        PromptBundle bundle = PromptAssembler.assemble(PromptAssemblyContext.builder()
                .role(AgentExecutionRole.MAIN)
                .agentDirective("通用领域职责")
                .includeMemoryGuidance(false)
                .includeWorkspaceGuidance(false)
                .includeBackgroundTaskGuidance(false)
                .includeParallelToolGuidance(false)
                .includeAgentDispatchGuidance(false)
                .build());

        Assert.assertFalse(bundle.systemPrompt().contains("# 记忆规则"));
        Assert.assertFalse(bundle.systemPrompt().contains("# 共享工作区"));
        Assert.assertFalse(bundle.systemPrompt().contains("# 后台任务"));
        Assert.assertFalse(bundle.systemPrompt().contains("# 并行工具调用"));
        Assert.assertFalse(bundle.systemPrompt().contains("# Agent 调度"));
    }

    @Test
    public void workspaceGuidanceRequiresTaskSubdirectory() {
        String guidance = AgentPrompt.WORKSPACE_GUIDANCE;
        Assert.assertTrue(guidance.contains("所有会话共享同一个 Home"));
        Assert.assertTrue(guidance.contains("workspace/<任务关键词-日期或短标识>/"));
        Assert.assertTrue(guidance.contains("不要裸写 workspace/report.md"));
        Assert.assertTrue(guidance.contains("用户明确指定路径"));
        // cwd 不一致契约：workspace_* 裸路径按会话 cwd，exec/host/code 在 Home 根。
        Assert.assertTrue(guidance.contains("workspace_cd 只改这个基准"));
        Assert.assertTrue(guidance.contains("裸文件名在 Home 根找"));
        Assert.assertTrue(guidance.contains("workspace_cd 对它们无效"));
        PromptBundle bundle = PromptAssembler.assemble(PromptAssemblyContext.builder()
                .role(AgentExecutionRole.MAIN)
                .agentDirective("通用领域职责")
                .includeMemoryGuidance(false)
                .build());
        Assert.assertTrue(bundle.systemPrompt().contains(guidance));
    }

    @Test
    public void coreRulesStayShort() {
        int length = AgentPrompt.AGENT_CORE_RULES.codePointCount(
                0, AgentPrompt.AGENT_CORE_RULES.length());
        Assert.assertTrue("核心规则过短", length >= 200);
        Assert.assertTrue("核心规则超过 900 字符", length <= 900);
    }

    @Test
    public void coreRulesGateExplorationAndRequireFailureDisclosure() {
        String core = AgentPrompt.AGENT_CORE_RULES;
        Assert.assertTrue(core.contains("明确路径"));
        Assert.assertTrue(core.contains("不先列目录"));
        Assert.assertTrue(core.contains("搜历史会话"));
        Assert.assertTrue(core.contains("不得称全部完成"));
        Assert.assertTrue(AgentPrompt.MEMORY_GUIDANCE.contains("不要把 session_search 当常规前置步骤"));
        Assert.assertTrue(AgentPrompt.USER_FACING_REPLY_CONTRACT.contains("未恢复的工具失败"));
        Assert.assertTrue(AgentPrompt.USER_FACING_REPLY_CONTRACT.contains("不得声称全部完成"));
    }

    private static SubAgentDefinition definition(String key, String whenToUse) {
        return SubAgentDefinition.builder()
                .agentType(key)
                .whenToUse(whenToUse)
                .systemPrompt("完整系统提示词不应进入目录")
                .allowedTools(Set.of("*"))
                .build();
    }
}
