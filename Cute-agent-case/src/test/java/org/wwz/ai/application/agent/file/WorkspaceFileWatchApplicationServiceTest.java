package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceCapabilities;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeKind;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class WorkspaceFileWatchApplicationServiceTest {

    @Test
    public void registersWatcherAndRoutesNoticeToViewSession() {
        Fixture fixture = fixture();

        WorkspaceFileWatchApplicationService.WorkspaceWatchRegistration registration =
                fixture.service.register("user-1", "view-1", "reports", false);

        Assert.assertTrue(registration.watchId().startsWith("watch-"));
        Assert.assertEquals("local", registration.providerId());
        Assert.assertEquals("root-1", registration.rootSessionId());
        Assert.assertEquals("reports", registration.dirPath());

        fixture.listener.get().accept(new WorkspaceChangeEvent(
                "local", "phys-1", "root-1", "view-1",
                "reports", "reports/summary.pdf",
                WorkspaceChangeKind.MODIFIED, 7L, 1760000000000L, false));

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(fixture.projection).publishWorkspaceWatchNotice(
                Mockito.eq("view-1"), payloadCaptor.capture());
        Map<String, Object> payload = payloadCaptor.getValue();
        Assert.assertEquals("workspace.watch", payload.get("kind"));
        Assert.assertEquals("watcher", payload.get("source"));
        Assert.assertEquals("local", payload.get("provider"));
        Assert.assertEquals("root-1", payload.get("rootSessionId"));
        Assert.assertEquals("view-1", payload.get("sessionId"));
        Assert.assertEquals(registration.watchId(), payload.get("watchId"));
        Assert.assertEquals("reports/summary.pdf", payload.get("changedPath"));
        Assert.assertEquals("changed", payload.get("eventType"));
        Assert.assertEquals("MODIFIED", payload.get("changeKind"));
        Assert.assertEquals(7L, payload.get("sequence"));
    }

    @Test
    public void duplicateDirectoriesShareOnePhysicalWatch() {
        Fixture fixture = fixture();

        WorkspaceFileWatchApplicationService.WorkspaceWatchRegistration first =
                fixture.service.register("user-1", "view-1", "reports", false);
        WorkspaceFileWatchApplicationService.WorkspaceWatchRegistration second =
                fixture.service.register("user-1", "view-1", "./reports/", false);

        Assert.assertNotEquals(first.watchId(), second.watchId());
        Mockito.verify(fixture.provider, Mockito.times(1))
                .watch(Mockito.any(), Mockito.eq("reports"), Mockito.eq(false));
        Assert.assertEquals(2, fixture.service.activeWatchCount("view-1"));

        fixture.service.unwatch("user-1", first.watchId());
        Mockito.verify(fixture.provider, Mockito.never())
                .unwatch(Mockito.any(), Mockito.anyString());
        fixture.service.unwatch("user-1", second.watchId());
        Mockito.verify(fixture.provider).unwatch(Mockito.any(), Mockito.eq("phys-1"));
    }

    @Test
    public void unwatchRejectsOtherUserAndReleaseSessionCleansRegistrations() {
        Fixture fixture = fixture();
        WorkspaceFileWatchApplicationService.WorkspaceWatchRegistration registration =
                fixture.service.register("user-1", "view-1", null, false);

        Assert.assertThrows(SessionOwnershipDeniedException.class,
                () -> fixture.service.unwatch("user-2", registration.watchId()));
        Assert.assertEquals(1, fixture.service.activeWatchCount("view-1"));

        fixture.service.releaseSession("view-1");

        Assert.assertEquals(0, fixture.service.activeWatchCount("view-1"));
        Mockito.verify(fixture.provider).unwatch(Mockito.any(), Mockito.eq("phys-1"));
    }

    private static Fixture fixture() {
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        Mockito.when(authorization.ensureExistingSessionAccessible("user-1", "view-1"))
                .thenReturn(DialogueSession.builder().sessionId("view-1").build());

        WorkspaceContext context = Mockito.mock(WorkspaceContext.class);
        Mockito.when(context.providerId()).thenReturn("local");
        Mockito.when(context.resolveRootSessionId("view-1")).thenReturn("root-1");
        Mockito.when(context.ref("view-1"))
                .thenReturn(new WorkspaceRef("local", "view-1", "root-1"));

        WorkspaceProvider provider = Mockito.mock(WorkspaceProvider.class);
        Mockito.when(provider.providerId()).thenReturn("local");
        Mockito.when(provider.watch(Mockito.any(), Mockito.any(), Mockito.anyBoolean()))
                .thenAnswer(invocation -> new WorkspaceProvider.WorkspaceWatch(
                        "phys-1",
                        invocation.getArgument(1, String.class),
                        invocation.getArgument(2, Boolean.class)));
        AtomicReference<Consumer<WorkspaceChangeEvent>> listener = new AtomicReference<>();
        Mockito.when(provider.subscribe(
                        Mockito.any(), Mockito.eq("phys-1"), Mockito.any()))
                .thenAnswer(invocation -> {
                    listener.set(invocation.getArgument(2));
                    return (AutoCloseable) () -> {
                    };
                });

        SessionProjectionService projection = Mockito.mock(SessionProjectionService.class);
        WorkspaceFileWatchApplicationService service = new WorkspaceFileWatchApplicationService(
                authorization, context,
                new WorkspaceWatchRegistry(new WorkspaceProviderRegistry(
                        java.util.List.of(provider))),
                projection);
        return new Fixture(service, provider, projection, listener);
    }

    private record Fixture(
            WorkspaceFileWatchApplicationService service,
            WorkspaceProvider provider,
            SessionProjectionService projection,
            AtomicReference<Consumer<WorkspaceChangeEvent>> listener
    ) {
    }
}
