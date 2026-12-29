package org.wwz.ai.trigger.http.agent;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.wwz.ai.application.agent.file.HomeFileTransferApplicationService;
import org.wwz.ai.application.agent.file.WorkspaceFileApplicationService;

import java.lang.reflect.Field;

/** 签名预览入口：无票无登录 401，带票 302 到 Python 签名 URL。 */
public class AgentWorkspaceControllerTest {

    private AgentWorkspaceController controller;

    @Before
    public void setUp() throws Exception {
        controller = new AgentWorkspaceController();
        HomeFileTransferApplicationService transfer =
                new HomeFileTransferApplicationService(null, null, null, "s", "", "http://py:1601", null) {
                    @Override
                    public String previewUrlWithTicket(String ticket) {
                        return "http://py:1601/v1/home/transfer/preview?ticket=" + ticket;
                    }
                };
        Field f = AgentWorkspaceController.class.getDeclaredField("transferService");
        f.setAccessible(true);
        f.set(controller, transfer);
        Field w = AgentWorkspaceController.class.getDeclaredField("workspaceFileApplicationService");
        w.setAccessible(true);
        w.set(controller, new WorkspaceFileApplicationService(null, null, null));
    }

    @Test
    public void noTicketNoLoginReturns401() {
        ResponseEntity<Resource> r = controller.content(
                "session-1", "workspace/report.pdf", false, null, null, null, null);
        Assert.assertEquals(401, r.getStatusCode().value());
    }

    @Test
    public void ticketRedirectsToPythonSignedPreview() {
        ResponseEntity<Resource> r = controller.content(
                "session-1", "workspace/report.pdf", false, null, null, null, "abc.def");
        Assert.assertEquals(302, r.getStatusCode().value());
        Assert.assertEquals("http://py:1601/v1/home/transfer/preview?ticket=abc.def",
                r.getHeaders().getFirst(HttpHeaders.LOCATION));
    }
}
