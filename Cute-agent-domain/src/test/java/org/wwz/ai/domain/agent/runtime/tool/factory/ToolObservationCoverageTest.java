package org.wwz.ai.domain.agent.runtime.tool.factory;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.adapter.port.AgentBrowserSessionPort;
import org.wwz.ai.domain.agent.adapter.port.cli.CliExecutionPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeExecutorPort;
import org.wwz.ai.domain.agent.runtime.tool.mcp.port.McpToolExecutor;
import org.wwz.ai.domain.agent.runtime.tool.skill.DefaultSkillRegistry;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillMarkdownParser;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPathGuard;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeLayout;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillScriptDiscoverer;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.types.agent.config.CodeModeProperties;
import org.wwz.ai.types.agent.config.HostCliProperties;
import org.wwz.ai.types.agent.config.OpenCliProperties;

import java.util.List;

/**
 * 投影器覆盖契约：从真实装配结果枚举本地工具，任何遗漏都让测试失败。
 */
public class ToolObservationCoverageTest {

    @Test
    public void everyAssembledLocalToolHasModelProjector() {
        ToolCollection tools = buildMaximalCollection();

        Assert.assertTrue("expected a non-trivial tool set", tools.toolNames().size() > 10);
        for (String name : tools.toolNames()) {
            Assert.assertTrue("missing observation projector: " + name,
                    ToolObservationFormatter.supports(name));
        }
    }

    private ToolCollection buildMaximalCollection() {
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setMcpToolSearchMode("standard");
        cuteConfig.setMultiAgentToolList("{\"default\":\"search,web_fetch,web_search,code_execution,"
                + "image_ocr,canvas,list_data_sources,recall_schema,get_model_schema,run_sql,openui\"}");

        McpToolExecutor mcpToolExecutor = Mockito.mock(McpToolExecutor.class);
        Mockito.when(mcpToolExecutor.discoverConfiguredTools()).thenReturn(List.of());
        Mockito.when(mcpToolExecutor.hasAnyResources()).thenReturn(false);

        CliExecutionPort cli = Mockito.mock(CliExecutionPort.class);
        Mockito.when(cli.isResolvable(Mockito.anyString())).thenReturn(true);
        AgentBrowserSessionPort browserSession = Mockito.mock(AgentBrowserSessionPort.class);
        Mockito.when(browserSession.isConfigured()).thenReturn(true);

        OpenCliProperties openCli = new OpenCliProperties();
        openCli.setEnabled(true);
        openCli.setCommand("opencli");
        HostCliProperties hostCli = new HostCliProperties();
        hostCli.setEnabled(true);
        hostCli.setAllow(List.of("git"));
        CodeModeProperties codeMode = new CodeModeProperties();
        codeMode.setEnabled(true);

        String rootTemplate = System.getProperty("java.io.tmpdir")
                + "/cute-agent-tool-observation-coverage/{sessionId}";
        SkillRuntimeOptions skillOptions = SkillRuntimeOptions.builder().enabled(false).build();
        WorkspaceRuntimeOptions workspaceOptions = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .rootTemplate(rootTemplate)
                .build();
        WorkspaceService workspaceService = new WorkspaceService(
                workspaceOptions,
                new WorkspacePathGuard(),
                new DefaultSkillRegistry(
                        skillOptions,
                        new SkillMarkdownParser(),
                        new SkillScriptDiscoverer(new SkillPathGuard()),
                        new SkillPathGuard()),
                new SkillVirtualPaths(skillOptions));

        AgentToolCollectionFactory factory = new AgentToolCollectionFactory(
                cuteConfig,
                mcpToolExecutor,
                new DefaultSkillRegistry(
                        skillOptions,
                        new SkillMarkdownParser(),
                        new SkillScriptDiscoverer(new SkillPathGuard()),
                        new SkillPathGuard()),
                null,
                new SkillScriptDiscoverer(new SkillPathGuard()),
                skillOptions,
                new SkillRuntimeLayout(skillOptions),
                new SkillVirtualPaths(skillOptions),
                workspaceService,
                workspaceOptions,
                null);

        SubAgentRegistry registry = new SubAgentRegistry();
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .cliExecutionPort(cli)
                .openCliProperties(openCli)
                .hostCliProperties(hostCli)
                .codeModeProperties(codeMode)
                .codeModeExecutorPort(Mockito.mock(CodeModeExecutorPort.class))
                .agentBrowserSessionPort(browserSession)
                .subAgentRegistry(registry)
                .subAgentRunner(new SubAgentRunner(registry))
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-observation-coverage")
                .sessionId("session-observation-coverage")
                .query("tool observation coverage")
                .runtimeDependencies(dependencies)
                .build();
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .requestId("req-observation-coverage")
                .sessionId("session-observation-coverage")
                .query("tool observation coverage")
                .build();
        return factory.buildForReact(context, request);
    }
}
