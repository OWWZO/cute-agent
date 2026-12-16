package org.wwz.ai.trigger.http.agent;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.wwz.ai.application.agent.file.WorkspaceFileApplicationService;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContent;

import java.lang.reflect.Field;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

public class AgentWorkspaceControllerTest {

    private AgentWorkspaceController controller;

    @Before
    public void setUp() throws Exception {
        controller = new AgentWorkspaceController();
        WorkspaceFileApplicationService service =
                new WorkspaceFileApplicationService(null, null, null) {
                    @Override
                    public WorkspaceFileApplicationService.WorkspaceFileContent openContent(
                            String sessionId, String path) {
                        return new WorkspaceFileApplicationService.WorkspaceFileContent(
                                new WorkspaceContent.StreamContent(
                                        "report.pdf",
                                        5L,
                                        "application/pdf",
                                        "v2",
                                        () -> new ByteArrayInputStream(
                                                "hello".getBytes(StandardCharsets.UTF_8))
                                ));
                    }
                };
        Field field = AgentWorkspaceController.class
                .getDeclaredField("workspaceFileApplicationService");
        field.setAccessible(true);
        field.set(controller, service);
    }

    @Test
    public void matchingVersionUsesImmutableCache() {
        ResponseEntity<Resource> response =
                controller.content("session-1", "report.pdf", false, "v2", null);

        Assert.assertEquals(200, response.getStatusCode().value());
        Assert.assertEquals(
                "private, max-age=31536000, immutable",
                response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)
        );
        Assert.assertEquals("\"v2\"", response.getHeaders().getFirst(HttpHeaders.ETAG));
        Assert.assertEquals(
                "v2",
                response.getHeaders().getFirst("X-Workspace-Version")
        );
    }

    @Test
    public void staleVersionRevalidatesInsteadOfLongCaching() {
        ResponseEntity<Resource> response =
                controller.content("session-1", "report.pdf", false, "v1", null);

        Assert.assertEquals(200, response.getStatusCode().value());
        Assert.assertEquals(
                "private, no-cache",
                response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)
        );
        Assert.assertEquals("\"v2\"", response.getHeaders().getFirst(HttpHeaders.ETAG));
    }

    @Test
    public void matchingIfNoneMatchReturns304() {
        ResponseEntity<Resource> response =
                controller.content("session-1", "report.pdf", false, "v2", "\"v2\"");

        Assert.assertEquals(304, response.getStatusCode().value());
        Assert.assertNull(response.getBody());
    }

    @Test
    public void revisionRequestBypassesImmutableCacheAndConditional304() {
        ResponseEntity<Resource> response =
                controller.content("session-1", "report.pdf", false, "v2", "7", "\"v2\"");

        Assert.assertEquals(200, response.getStatusCode().value());
        Assert.assertEquals(
                "private, no-cache",
                response.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)
        );
        Assert.assertNotNull(response.getBody());
    }

    @Test
    public void redirectContentUsesLocationWithoutLocalEtag() {
        AgentWorkspaceController redirectController = new AgentWorkspaceController();
        WorkspaceFileApplicationService service =
                new WorkspaceFileApplicationService(null, null, null) {
                    @Override
                    public WorkspaceFileApplicationService.WorkspaceFileContent openContent(
                            String sessionId, String path) {
                        return new WorkspaceFileApplicationService.WorkspaceFileContent(
                                new WorkspaceContent.SignedUrlContent(
                                        "report.pdf",
                                        5L,
                                        "application/pdf",
                                        "v2",
                                        "https://storage.example/report.pdf?sign=1",
                                        1760000000000L
                                ));
                    }
                };
        try {
            Field field = AgentWorkspaceController.class
                    .getDeclaredField("workspaceFileApplicationService");
            field.setAccessible(true);
            field.set(redirectController, service);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }

        ResponseEntity<Resource> response =
                redirectController.content("session-1", "report.pdf", false, "v2", null);

        Assert.assertEquals(302, response.getStatusCode().value());
        Assert.assertEquals(
                "https://storage.example/report.pdf?sign=1",
                response.getHeaders().getFirst(HttpHeaders.LOCATION)
        );
        Assert.assertNull(response.getHeaders().getFirst(HttpHeaders.ETAG));
    }
}
