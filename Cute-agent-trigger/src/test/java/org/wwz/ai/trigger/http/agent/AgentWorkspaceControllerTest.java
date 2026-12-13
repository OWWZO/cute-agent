package org.wwz.ai.trigger.http.agent;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.wwz.ai.application.agent.file.WorkspaceFileApplicationService;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

public class AgentWorkspaceControllerTest {

    private AgentWorkspaceController controller;

    @Before
    public void setUp() throws Exception {
        controller = new AgentWorkspaceController();
        WorkspaceFileApplicationService service =
                new WorkspaceFileApplicationService(null, null) {
                    @Override
                    public WorkspaceFileApplicationService.WorkspaceFileContent openContent(
                            String sessionId, String path) {
                        return new WorkspaceFileApplicationService.WorkspaceFileContent(
                                "report.pdf",
                                5L,
                                "application/pdf",
                                "v2",
                                new ByteArrayResource("hello".getBytes(StandardCharsets.UTF_8))
                        );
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
}
