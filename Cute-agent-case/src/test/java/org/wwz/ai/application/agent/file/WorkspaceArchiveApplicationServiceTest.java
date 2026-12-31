package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 整包下载走 Home API 流式打包（Java 直读 Home 迁移第一批）：
 * Java 只授权并转发流，不本地 walk Home。
 */
public class WorkspaceArchiveApplicationServiceTest {

    @Test
    public void delegatesArchiveToHomeFileClient() throws IOException {
        AtomicReference<String> archivedOwner = new AtomicReference<>();
        HomeFileClient client = Mockito.mock(HomeFileClient.class);
        Mockito.when(client.isAvailable()).thenReturn(true);
        Mockito.doAnswer(invocation -> {
            archivedOwner.set(invocation.getArgument(0));
            Assert.assertEquals("", invocation.getArgument(1));
            Assert.assertEquals("", invocation.getArgument(2));
            ((java.io.OutputStream) invocation.getArgument(3))
                    .write("zip".getBytes(StandardCharsets.UTF_8));
            return null;
        }).when(client).archive(Mockito.anyString(), Mockito.anyString(),
                Mockito.anyString(), Mockito.any());
        ConversationSessionAuthorizationService authorization =
                new ConversationSessionAuthorizationService(null, null, null) {
                    @Override
                    public DialogueSession ensureExistingSessionAccessible(
                            String userId, String sessionId) {
                        return DialogueSession.builder()
                                .sessionId(sessionId).userId(userId).build();
                    }
                };
        WorkspaceArchiveApplicationService service =
                new WorkspaceArchiveApplicationService(authorization);
        service.setHomeFileClient(client);
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        service.writeArchive("user-1", "session-1", output);

        Assert.assertEquals("user-1", archivedOwner.get());
        Assert.assertEquals("zip", output.toString(StandardCharsets.UTF_8));
    }

    @Test
    public void unavailableHomeServiceFailsExplicitly() throws IOException {
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        WorkspaceArchiveApplicationService service =
                new WorkspaceArchiveApplicationService(authorization);
        try {
            service.writeArchive("user-1", "session-1", new ByteArrayOutputStream());
            Assert.fail("expected IllegalStateException");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("unavailable"));
        }
    }
}
