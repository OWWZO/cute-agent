package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceCapabilities;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceChangeEvent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEntry;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRef;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceTree;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public class WorkspaceArchiveApplicationServiceTest {

    @Test
    public void delegatesArchiveToResolvedProvider() throws IOException {
        AtomicReference<WorkspaceRef> archivedRef = new AtomicReference<>();
        WorkspaceProvider provider = new StubProvider() {
            @Override
            public void writeArchive(WorkspaceRef ref, OutputStream outputStream)
                    throws IOException {
                archivedRef.set(ref);
                outputStream.write("zip".getBytes(StandardCharsets.UTF_8));
            }
        };
        ConversationSessionAuthorizationService authorization =
                new ConversationSessionAuthorizationService(null, null, null) {
                    @Override
                    public DialogueSession ensureExistingSessionAccessible(
                            String userId, String sessionId) {
                        return DialogueSession.builder()
                                .sessionId(sessionId).userId(userId).build();
                    }
                };
        WorkspaceContext context = new WorkspaceContext() {
            @Override
            public String providerId() {
                return "local";
            }

            @Override
            public String resolveRootSessionId(String sessionId) {
                return "root-1";
            }
        };
        WorkspaceArchiveApplicationService service = new WorkspaceArchiveApplicationService(
                authorization,
                new WorkspaceProviderRegistry(List.of(provider)),
                context);
        ByteArrayOutputStream output = new ByteArrayOutputStream();

        service.writeArchive("user-1", "session-1", output);

        Assert.assertEquals("local", archivedRef.get().providerId());
        Assert.assertEquals("root-1", archivedRef.get().rootSessionId());
        Assert.assertEquals("zip", output.toString(StandardCharsets.UTF_8));
    }

    private static class StubProvider implements WorkspaceProvider {
        @Override
        public String providerId() {
            return "local";
        }

        @Override
        public WorkspaceCapabilities capabilities() {
            return new WorkspaceCapabilities(true, true, false, false);
        }

        @Override
        public WorkspaceTree list(WorkspaceRef ref, String path, Integer limit,
                                  Integer maxDepth, boolean includeDirectories) {
            throw new UnsupportedOperationException();
        }

        @Override
        public WorkspaceEntry stat(WorkspaceRef ref, String path) {
            throw new UnsupportedOperationException();
        }

        @Override
        public WorkspaceContent open(WorkspaceRef ref, String path) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void writeArchive(WorkspaceRef ref, OutputStream outputStream) throws IOException {
            throw new UnsupportedOperationException();
        }

        @Override
        public WorkspaceWatch watch(WorkspaceRef ref, String relativeDir, boolean recursive) {
            throw new UnsupportedOperationException();
        }

        @Override
        public AutoCloseable subscribe(WorkspaceRef ref, String watchId,
                                       Consumer<WorkspaceChangeEvent> listener) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void unwatch(WorkspaceRef ref, String watchId) {
            throw new UnsupportedOperationException();
        }
    }
}
