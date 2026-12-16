package org.wwz.ai.test.spring.ai;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.springframework.core.io.ClassPathResource;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.skill.SkillViewTool;
import org.wwz.ai.domain.agent.runtime.tool.state.SkillViewLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.skill.DefaultSkillLoader;
import org.wwz.ai.domain.agent.runtime.tool.skill.DefaultSkillRegistry;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillDocument;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillFile;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillLoader;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillMarkdownParser;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPathGuard;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRef;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeLayout;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillScriptDiscoverer;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class SkillToolTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private DefaultSkillRegistry skillRegistry;
    private SkillLoader skillLoader;
    private SkillRuntimeOptions options;
    private SkillRuntimeLayout layout;
    private SkillViewTool skillViewTool;

    @Before
    public void setUp() throws Exception {
        SkillPathGuard skillPathGuard = new SkillPathGuard();
        options = SkillRuntimeOptions.builder()
                .enabled(true)
                .directories(List.of(new ClassPathResource("skills").getFile().getAbsolutePath()))
                .runtimePython("python")
                .build();
        skillRegistry = new DefaultSkillRegistry(
                options,
                new SkillMarkdownParser(),
                new SkillScriptDiscoverer(skillPathGuard),
                skillPathGuard
        );
        skillRegistry.refresh();
        layout = new SkillRuntimeLayout(options);
        skillLoader = new DefaultSkillLoader(skillRegistry, new SkillMarkdownParser(), skillPathGuard);
        skillViewTool = new SkillViewTool(
                skillRegistry,
                skillLoader,
                layout,
                new SkillScriptDiscoverer(skillPathGuard),
                options);
    }

    @Test
    public void shouldUseFixedDescriptionWithoutCatalog() {
        String description = skillViewTool.getDescription();
        Assert.assertTrue(description.contains("skills_search"));
        Assert.assertFalse(description.contains("sql-analysis"));
    }

    @Test
    public void shouldReturnSkillContentWithVirtualDir() {
        ToolResultPayload payload = (ToolResultPayload) skillViewTool.execute(Collections.singletonMap("name", "sql-analysis"), null);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) payload.getLlmData();
        Assert.assertEquals("sql-analysis", data.get("name"));
        Assert.assertEquals("skills/sql-analysis", data.get("skillDir"));
        Assert.assertTrue(String.valueOf(data.get("content")).contains("# SQL Analysis"));
        Assert.assertTrue(String.valueOf(data.get("linkedFiles")).contains("references/metrics.md"));
    }

    @Test
    public void shouldLoadLinkedFile() {
        ToolResultPayload payload = (ToolResultPayload) skillViewTool.execute(Map.of(
                "name", "sql-analysis",
                "file_path", "references/metrics.md"), null);
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) payload.getLlmData();
        Assert.assertTrue(String.valueOf(data.get("content")).contains("sales_amount"));
    }

    @Test
    public void shouldRejectPathTraversal() {
        ToolResultPayload payload = (ToolResultPayload) skillViewTool.execute(Map.of(
                "name", "sql-analysis",
                "file_path", "../outside.md"), null);
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
    }

    @Test
    public void shouldReturnAvailableFilesWhenMissing() {
        ToolResultPayload payload = (ToolResultPayload) skillViewTool.execute(Map.of(
                "name", "sql-analysis",
                "file_path", "references/missing.md"), null);
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        @SuppressWarnings("unchecked")
        Map<String, Object> detail = (Map<String, Object>) payload.getLlmData();
        Assert.assertTrue(String.valueOf(detail.get("available_files")).contains("references/metrics.md"));
    }

    @Test
    public void shouldReturnExplicitErrorWhenSkillMissing() {
        ToolResultPayload payload = (ToolResultPayload) skillViewTool.execute(Collections.singletonMap("name", "missing-skill"), null);
        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertEquals("Skill not found: missing-skill", payload.getErrorMsg());
    }

    @Test
    public void shouldStubObservationOnRepeatedSkillViewInSameContext() {
        AgentContext context = context("session-skill");
        skillViewTool.setLoadStateStore(new SkillViewLoadStateStore());

        ToolResultPayload first = (ToolResultPayload) skillViewTool.execute(
                Map.of("name", "sql-analysis"), context);
        ToolResultPayload second = (ToolResultPayload) skillViewTool.execute(
                Map.of("name", "sql-analysis"), context);

        Assert.assertNotEquals(SkillViewTool.ALREADY_LOADED_OBSERVATION, first.getModelContent().text());
        Assert.assertEquals(SkillViewTool.ALREADY_LOADED_OBSERVATION, second.getModelContent().text());
        Assert.assertEquals(first.getLlmData(), second.getLlmData());
        // 去重时返回值本身就是提示：模型、落库、前端三处消费同一份数据。
        Assert.assertEquals(SkillViewTool.ALREADY_LOADED_OBSERVATION, second.getToolResult());
        Assert.assertEquals(second.getModelContent().text(), second.getToolResult());
    }

    @Test
    public void shouldTreatDocumentAndLinkedFileAsIndependentLoads() {
        AgentContext context = context("session-skill");
        skillViewTool.setLoadStateStore(new SkillViewLoadStateStore());

        ToolResultPayload document = (ToolResultPayload) skillViewTool.execute(
                Map.of("name", "sql-analysis"), context);
        ToolResultPayload linked = (ToolResultPayload) skillViewTool.execute(
                Map.of("name", "sql-analysis", "file_path", "references/metrics.md"), context);

        Assert.assertNotEquals(SkillViewTool.ALREADY_LOADED_OBSERVATION, document.getModelContent().text());
        Assert.assertNotEquals(SkillViewTool.ALREADY_LOADED_OBSERVATION, linked.getModelContent().text());
        Assert.assertTrue(String.valueOf(linked.getLlmData()).contains("sales_amount"));
    }

    @Test
    public void shouldReturnFullContentWhenSkillContentChanged() {
        AgentContext context = context("session-skill");
        skillViewTool.setLoadStateStore(new SkillViewLoadStateStore());
        context.markSkillViewLoaded("sql-analysis", "stale-hash");

        ToolResultPayload payload = (ToolResultPayload) skillViewTool.execute(
                Map.of("name", "sql-analysis"), context);

        Assert.assertNotEquals(SkillViewTool.ALREADY_LOADED_OBSERVATION, payload.getModelContent().text());
    }

    @Test
    public void subAgentStartsWithNoLoadedSkills() {
        AgentContext parent = context("session-skill");
        skillViewTool.setLoadStateStore(new SkillViewLoadStateStore());
        skillViewTool.execute(Map.of("name", "sql-analysis"), parent);

        AgentContext child = SubAgentContextFactory.create(
                parent, "inspect", "inspect", new ToolCollection(), "skill-child",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        ToolResultPayload childPayload = (ToolResultPayload) skillViewTool.execute(
                Map.of("name", "sql-analysis"), child);

        Assert.assertNotEquals(SkillViewTool.ALREADY_LOADED_OBSERVATION, childPayload.getModelContent().text());
    }

    @Test
    public void concurrentIdenticalLoadReusesInFlightResultWithoutLoading() throws Exception {
        AgentContext context = context("session-single-flight");
        ToolResultPayload inFlightResult = (ToolResultPayload) skillViewTool.execute(
                Map.of("name", "sql-analysis"), context("session-seed"));

        CountingSkillLoader counting = new CountingSkillLoader(skillLoader);
        SkillViewTool tool = new SkillViewTool(skillRegistry, counting, layout, null, options);
        tool.setLoadStateStore(new SkillViewLoadStateStore());
        CompletableFuture<Object> pending = new CompletableFuture<>();
        Assert.assertNull(context.reserveSkillViewLoad("sql-analysis", pending));

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ToolResultPayload> waiting = pool.submit(() ->
                    (ToolResultPayload) tool.execute(Map.of("name", "sql-analysis"), context));
            Thread.sleep(200);
            Assert.assertFalse(waiting.isDone());
            Assert.assertEquals(0, counting.loads.get());

            pending.complete(inFlightResult);
            ToolResultPayload reused = waiting.get(10, TimeUnit.SECONDS);

            Assert.assertEquals(SkillViewTool.ALREADY_LOADED_OBSERVATION, reused.getModelContent().text());
            Assert.assertEquals(inFlightResult.getLlmData(), reused.getLlmData());
            Assert.assertEquals(0, counting.loads.get());
        } finally {
            context.releaseSkillViewLoad("sql-analysis", pending);
            pool.shutdownNow();
        }
    }

    private AgentContext context(String sessionId) {
        return AgentContext.builder()
                .requestId("req-" + sessionId)
                .sessionId(sessionId)
                .workspaceRoot(folder.getRoot().getAbsolutePath())
                .build();
    }

    private static final class CountingSkillLoader implements SkillLoader {
        private final SkillLoader delegate;
        private final AtomicInteger loads = new AtomicInteger();

        private CountingSkillLoader(SkillLoader delegate) {
            this.delegate = delegate;
        }

        @Override
        public SkillDocument load(SkillRef ref) {
            loads.incrementAndGet();
            return delegate.load(ref);
        }

        @Override
        public SkillFile loadFile(SkillRef ref, String relativePath) {
            loads.incrementAndGet();
            return delegate.loadFile(ref, relativePath);
        }
    }

}
