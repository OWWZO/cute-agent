package org.wwz.ai.domain.agent.runtime.tool.factory;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.TypeReference;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.planmode.PlanModeState;
import org.wwz.ai.domain.agent.runtime.planmode.PlanModeToolPolicy;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationBudget;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.ExecCommandTool;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContractRegistry;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolResultBudgetPolicy;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolRiskLevel;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.util.ToolSchemaNormalizer;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 契约覆盖与等价性：每个装配出的本地工具都能解析出完整契约，
 * 且契约声明与运行时门禁、预算结果一致。
 */
public class ToolContractCoverageTest {

    @Test
    public void everyAssembledLocalToolResolvesCompleteContract() {
        ToolCollection tools = MaximalToolCollectionFixture.build();
        AgentContext context = tools.getAgentContext();

        Assert.assertTrue("expected a non-trivial tool set", tools.toolNames().size() > 10);
        for (String name : tools.toolNames()) {
            BaseTool tool = tools.getTool(name);
            ToolContract contract = ToolContractRegistry.resolve(tool, context);

            Assert.assertNotNull("missing contract: " + name, contract);
            Assert.assertEquals(name, contract.getName());
            Assert.assertNotNull("missing metadata: " + name, contract.getMetadata());
            Assert.assertEquals("contract description drifted: " + name,
                    tool.getDescription(context), contract.getMetadata().getDescription());
            Assert.assertEquals("contract input schema drifted: " + name,
                    tool.toParams(context), contract.getInputSchema());
            Assert.assertNotNull("missing output schema map: " + name, contract.getOutputSchema());
            Assert.assertNotNull("missing permission: " + name, contract.getPermission());
            Assert.assertNotNull("missing sideEffectScope: " + name,
                    contract.getPermission().getSideEffectScope());
            Assert.assertNotNull("missing riskLevel: " + name,
                    contract.getPermission().getRiskLevel());
            Assert.assertNotNull("missing budget: " + name, contract.getResultBudget());
            Assert.assertTrue("budget must be positive: " + name,
                    contract.getResultBudget().getMaxModelBytes() > 0);
            Assert.assertNotNull("missing timeout: " + name, contract.getTimeout());
            Assert.assertNotNull("missing cancellation: " + name, contract.getCancellation());
            Assert.assertNotNull("missing trace: " + name, contract.getTrace());
            Assert.assertFalse("readOnly and destructive must not both be true: " + name,
                    contract.readOnly() && contract.destructive());
        }
    }

    @Test
    public void budgetOverridesComeFromContracts() {
        ToolCollection tools = MaximalToolCollectionFixture.build();
        AgentContext context = tools.getAgentContext();

        Assert.assertEquals(20_000,
                contractOf(tools, context, "workspace_grep").getResultBudget().getMaxModelBytes());
        Assert.assertEquals(100_000,
                contractOf(tools, context, "workspace_glob").getResultBudget().getMaxModelBytes());
        Assert.assertEquals(20_000,
                contractOf(tools, context, "workspace_list").getResultBudget().getMaxModelBytes());
        Assert.assertEquals(20_000,
                contractOf(tools, context, "web_search").getResultBudget().getMaxModelBytes());
        Assert.assertEquals(256 * 1024,
                contractOf(tools, context, "workspace_read").getResultBudget().getMaxModelBytes());
        Assert.assertEquals(30_000,
                ToolContractRegistry.resolve(newExecCommandTool(), context)
                        .getResultBudget().getMaxModelBytes());
    }

    @Test
    public void planModeGateFollowsDeclaredMetadata() {
        ToolCollection tools = MaximalToolCollectionFixture.build();
        AgentContext context = tools.getAgentContext();
        PlanModeState state = context.requirePlanModeState();
        state.enterPlanMode();

        for (String name : tools.toolNames()) {
            Boolean declared = contractOf(tools, context, name).allowedInPlanMode();
            if (declared == null) {
                continue;
            }
            String deny = PlanModeToolPolicy.denyReason(context, name, null);
            Assert.assertEquals("plan mode decision drifted from contract: " + name,
                    declared, deny == null);
        }
    }

    @Test
    public void execCommandDeclaresSystemScopeTimeoutAndCancellation() {
        ToolContract bash = ToolContractRegistry.resolve(newExecCommandTool(), null);

        Assert.assertTrue(bash.destructive());
        Assert.assertFalse(bash.readOnly());
        Assert.assertEquals(ToolSideEffectScope.SYSTEM, bash.sideEffectScope());
        Assert.assertEquals(ToolRiskLevel.HIGH, bash.getPermission().getRiskLevel());
        Assert.assertTrue(bash.getTimeout().isTimed());
        Assert.assertEquals(120_000L, bash.getTimeout().getDefaultMs());
        Assert.assertEquals(600_000L, bash.getTimeout().getMaxMs());
        Assert.assertTrue(bash.getTimeout().isAllowCallOverride());
        Assert.assertTrue(bash.getCancellation().isSupported());
    }

    @Test
    public void agentListStaysReadOnlySessionTool() {
        ToolCollection tools = MaximalToolCollectionFixture.build();
        ToolContract agentList = contractOf(tools, tools.getAgentContext(), "agent_list");

        Assert.assertTrue(agentList.readOnly());
        Assert.assertFalse(agentList.destructive());
        Assert.assertEquals(ToolSideEffectScope.SESSION, agentList.sideEffectScope());
        Assert.assertEquals(Boolean.TRUE, agentList.allowedInPlanMode());
    }

    @Test
    public void unknownExternalToolFallsBackToConservativeContract() {
        ToolContract contract = ToolContractRegistry.resolve("mcp__vendor__run_command", null);

        Assert.assertNotNull(contract);
        Assert.assertFalse(contract.readOnly());
        Assert.assertFalse(contract.destructive());
        Assert.assertEquals(ToolSideEffectScope.WORKSPACE, contract.sideEffectScope());
        Assert.assertEquals(ToolRiskLevel.MEDIUM, contract.getPermission().getRiskLevel());
        Assert.assertEquals(ToolResultBudgetPolicy.DEFAULT_MAX_BYTES,
                contract.getResultBudget().getMaxModelBytes());
        Assert.assertNull(contract.allowedInPlanMode());
    }

    @Test
    public void mcpToolGetsSynthesizedContractWithItsSchema() {
        ToolCollection tools = new ToolCollection();
        McpToolInfo info = McpToolInfo.builder()
                .name("mcp__vendor__query")
                .desc("查询远端数据")
                .parameters("{\"type\":\"object\",\"properties\":{\"q\":{\"type\":\"string\"}},\"required\":[\"q\"]}")
                .build();
        tools.addMcpTool(info);
        AgentContext context = AgentContext.builder().build();
        context.setToolCollection(tools);

        ToolContract contract = ToolContractRegistry.resolve("mcp__vendor__query", context);

        Assert.assertNotNull(contract);
        Assert.assertEquals("mcp__vendor__query", contract.getName());
        Assert.assertEquals("查询远端数据", contract.getMetadata().getDescription());
        Assert.assertTrue(contract.getInputSchema().containsKey("properties"));
        Assert.assertFalse(contract.readOnly());
    }

    @Test
    public void budgetUsesDeclaredContractInsteadOfHardcodedName() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(new BaseTool() {
            @Override
            public String getName() {
                return "custom_tiny_budget_tool";
            }

            @Override
            public String getDescription() {
                return "test";
            }

            @Override
            public Map<String, Object> toParams() {
                return Map.of("type", "object", "properties", Map.of(), "required", java.util.List.of());
            }

            @Override
            public ToolContract contract(AgentContext context) {
                return ToolContract.builder()
                        .resultBudget(ToolResultBudgetPolicy.ofModelCap(300))
                        .build();
            }

            @Override
            public Object execute(Object input, AgentContext context) {
                return null;
            }
        });
        AgentContext context = AgentContext.builder().build();
        context.setToolCollection(tools);

        String result = ToolObservationBudget.apply(
                context, "custom_tiny_budget_tool", ModelContent.text("x".repeat(1_000))).text();

        Assert.assertEquals(300, result.length());
        Assert.assertTrue(result.endsWith(ToolObservationSerializer.TRUNCATION_NOTICE));
    }

    @Test
    public void schemaSerializationMatchesBaseline() throws Exception {
        ToolCollection tools = MaximalToolCollectionFixture.build();
        Map<String, String> baseline = loadBaseline();

        Assert.assertEquals("baseline must cover every assembled local tool",
                tools.toolNames(), baseline.keySet());
        for (String name : tools.toolNames()) {
            String stableSchema = ToolSchemaNormalizer.normalizeSchemaStable(
                    tools.getTool(name).toParams(null), name);
            Assert.assertEquals("tool schema changed for " + name,
                    baseline.get(name), sha256(stableSchema));
        }
    }

    static Map<String, String> buildBaseline(ToolCollection tools) {
        Map<String, String> baseline = new LinkedHashMap<>();
        tools.toolNames().stream().sorted().forEach(name -> {
            try {
                String stable = ToolSchemaNormalizer.normalizeSchemaStable(
                        tools.getTool(name).toParams(null), name);
                baseline.put(name, sha256(stable));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        return baseline;
    }

    private static Map<String, String> loadBaseline() throws Exception {
        try (InputStream in = ToolContractCoverageTest.class
                .getResourceAsStream("/tool-contract-baseline.json")) {
            Assert.assertNotNull("missing tool-contract-baseline.json", in);
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return JSON.parseObject(json, new TypeReference<LinkedHashMap<String, String>>() {
            });
        }
    }

    private static ToolContract contractOf(ToolCollection tools, AgentContext context, String name) {
        BaseTool tool = tools.getTool(name);
        Assert.assertNotNull("missing tool: " + name, tool);
        return ToolContractRegistry.resolve(tool, context);
    }

    private static ExecCommandTool newExecCommandTool() {
        SkillRuntimeOptions options = SkillRuntimeOptions.builder().build();
        return new ExecCommandTool(options, new SkillVirtualPaths(options));
    }

    private static String sha256(String text) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    }
}
