package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 共享 Home 阶段1：按 userId 解析 Home、cwd 血缘继承、无 userId 降级旧会话根。
 */
public class WorkspaceHomeLineageTest {

    private static WorkspaceService newService(Path homeDataRoot) {
        return new WorkspaceService(
                WorkspaceRuntimeOptions.builder()
                        .enabled(true)
                        .rootTemplate("${user.dir}/cute-tool/skilloutput/{sessionId}")
                        .homeRoot(homeDataRoot.toString())
                        .build(),
                null, null, null);
    }

    @Test
    public void twoSessionsOfSameUserShareHomeRoot() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-data");
        WorkspaceService service = newService(homeData);

        Path first = service.resolveSessionHomeRoot("session-a", "user-1");
        Path second = service.resolveSessionHomeRoot("session-b", "user-1");

        Assert.assertEquals(first, second);
        Assert.assertTrue(first.endsWith(Path.of("user-1", "home")));
        Assert.assertTrue(Files.isDirectory(first.resolve("workspace")));
        Assert.assertEquals("home:user-1", service.homeLogicalId("user-1"));
        Assert.assertTrue(service.isHomeRoot("user-1", first.toString()));
    }

    @Test
    public void childSessionResolvesHomeViaLineageOwner() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-data");
        IExecutionLedgerReadRepository ledger = mock(IExecutionLedgerReadRepository.class);
        when(ledger.querySessionEntity("sub_agent-1")).thenReturn(
                DialogueSession.builder()
                        .sessionId("sub_agent-1")
                        .parentSessionId("session-parent")
                        .rootSessionId("session-parent")
                        .build());
        when(ledger.querySessionEntity("session-parent")).thenReturn(
                DialogueSession.builder()
                        .sessionId("session-parent")
                        .userId("user-9")
                        .build());
        WorkspaceService service = newService(homeData);
        service.setExecutionLedgerReadRepository(ledger);

        Assert.assertTrue(service.resolveSessionHomeRoot("sub_agent-1", null)
                .endsWith(Path.of("user-9", "home")));
        Assert.assertTrue(service.resolveSessionWorkspaceRootReadOnly("sub_agent-1")
                .endsWith(Path.of("user-9", "home")));
    }

    @Test
    public void withoutOwnerFallsBackToLegacySessionRoot() throws Exception {
        Path homeData = Files.createTempDirectory("cute-home-data");
        IExecutionLedgerReadRepository ledger = mock(IExecutionLedgerReadRepository.class);
        when(ledger.querySessionEntity("sub_orphan")).thenReturn(null);
        WorkspaceService service = newService(homeData);
        service.setExecutionLedgerReadRepository(ledger);

        Assert.assertTrue("查不到 owner 时降级旧会话根，子会话至少要能工作",
                service.resolveSessionHomeRoot("sub_orphan", null)
                        .endsWith(Path.of("skilloutput", "sub_orphan")));
    }

    @Test
    public void invalidOwnerIdIsRejectedNotMangled() throws Exception {
        WorkspaceService service = newService(Files.createTempDirectory("cute-home-data"));
        try {
            service.resolveHomeRoot("user@example.com");
            Assert.fail("不合规 owner 必须报错，不降级乱拼路径");
        } catch (WorkspaceAccessException expected) {
            Assert.assertTrue(expected.getMessage().contains("invalid home ownerId"));
        }
    }

    @Test
    public void cwdDefaultsToWorkspaceAndInheritsFromParent() throws Exception {
        WorkspaceService service = newService(Files.createTempDirectory("cute-home-data"));
        IExecutionLedgerReadRepository ledger = mock(IExecutionLedgerReadRepository.class);
        when(ledger.querySessionEntity("sub-1")).thenReturn(
                DialogueSession.builder()
                        .sessionId("sub-1")
                        .parentSessionId("session-parent")
                        .rootSessionId("session-parent")
                        .build());
        when(ledger.querySessionEntity("session-parent")).thenReturn(
                DialogueSession.builder()
                        .sessionId("session-parent")
                        .userId("user-1")
                        .build());
        when(ledger.querySessionCwdRel("sub-1")).thenReturn(null);
        when(ledger.querySessionCwdRel("session-parent")).thenReturn("workspace/projects/demo");
        service.setExecutionLedgerReadRepository(ledger);

        Assert.assertEquals("workspace/projects/demo", service.resolveSessionCwd("sub-1"));
    }

    @Test
    public void cwdFallsBackToWorkspaceWhenUnsetOrQueryFails() throws Exception {
        WorkspaceService service = newService(Files.createTempDirectory("cute-home-data"));
        IExecutionLedgerReadRepository ledger = mock(IExecutionLedgerReadRepository.class);
        when(ledger.querySessionEntity("session-a")).thenReturn(
                DialogueSession.builder().sessionId("session-a").userId("user-1").build());
        // 迁移未执行：专用查询抛错也只回退默认 cwd
        when(ledger.querySessionCwdRel("session-a"))
                .thenThrow(new RuntimeException("Unknown column 'cwd_rel'"));
        service.setExecutionLedgerReadRepository(ledger);

        Assert.assertEquals(WorkspacePaths.DEFAULT_CWD, service.resolveSessionCwd("session-a"));
        Assert.assertEquals(WorkspacePaths.DEFAULT_CWD, service.resolveSessionCwd(null));
    }

    @Test
    public void normalizeCwdRejectsEscapeAndAbsolute() {
        Assert.assertEquals("workspace/projects/demo",
                WorkspaceService.normalizeCwd("./workspace//projects/demo/"));
        Assert.assertEquals("workspace", WorkspaceService.normalizeCwd("workspace/projects/.."));
        Assert.assertNull(WorkspaceService.normalizeCwd("../outside"));
        Assert.assertNull(WorkspaceService.normalizeCwd("/etc/passwd"));
        Assert.assertNull(WorkspaceService.normalizeCwd("C:\\Windows"));
        Assert.assertNull(WorkspaceService.normalizeCwd(""));
    }

    @Test
    public void homeRootInfersHomeScopeForFileScopeId() {
        String home = WorkspacePaths.defaultHomeDataRoot()
                .resolve("user-1").resolve("home").toString();
        Assert.assertEquals("home-user-1", WorkspacePaths.fileScopeIdFromWorkspaceRoot(home));
        String legacy = WorkspacePaths.skillOutputSessionRoot("session-root").toString();
        Assert.assertEquals("session-root", WorkspacePaths.fileScopeIdFromWorkspaceRoot(legacy));
    }
}
