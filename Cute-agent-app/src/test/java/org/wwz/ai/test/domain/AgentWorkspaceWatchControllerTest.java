package org.wwz.ai.test.domain;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.file.WorkspaceFileWatchApplicationService;
import org.wwz.ai.trigger.http.agent.AgentWorkspaceWatchController;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

public class AgentWorkspaceWatchControllerTest {

    @After
    public void tearDown() {
        UserRequestContext.clear();
    }

    @Test
    public void watchReturnsRegistrationWithoutHostPath() {
        UserRequestContext.bind("user-1");
        WorkspaceFileWatchApplicationService service =
                Mockito.mock(WorkspaceFileWatchApplicationService.class);
        Mockito.when(service.register("user-1", "session-1", "reports", false))
                .thenReturn(new WorkspaceFileWatchApplicationService.WorkspaceWatchRegistration(
                        "watch-1", "local", "root-1", "reports", false));
        AgentWorkspaceWatchController controller = new AgentWorkspaceWatchController();
        ReflectionTestUtils.setField(controller, "workspaceFileWatchApplicationService", service);
        AgentWorkspaceWatchController.WatchReqVO request =
                new AgentWorkspaceWatchController.WatchReqVO();
        request.setSessionId("session-1");
        request.setPath("reports");
        request.setRecursive(false);

        Response<AgentWorkspaceWatchController.WatchRespVO> response = controller.watch(request);

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), response.getCode());
        Assert.assertEquals("watch-1", response.getData().getWatchId());
        Assert.assertEquals("local", response.getData().getProviderId());
        Assert.assertEquals("root-1", response.getData().getRootSessionId());
        Assert.assertEquals("reports", response.getData().getDirPath());
    }

    @Test
    public void unwatchReturnsNoContentOnSuccessAndNotFoundOnMissing() {
        UserRequestContext.bind("user-1");
        WorkspaceFileWatchApplicationService service =
                Mockito.mock(WorkspaceFileWatchApplicationService.class);
        Mockito.when(service.unwatch("user-1", "watch-1")).thenReturn(true);
        Mockito.when(service.unwatch("user-1", "missing")).thenReturn(false);
        AgentWorkspaceWatchController controller = new AgentWorkspaceWatchController();
        ReflectionTestUtils.setField(controller, "workspaceFileWatchApplicationService", service);

        ResponseEntity<Response<Void>> removed = controller.unwatch("watch-1");
        ResponseEntity<Response<Void>> missing = controller.unwatch("missing");

        Assert.assertEquals(204, removed.getStatusCode().value());
        Assert.assertEquals(404, missing.getStatusCode().value());
    }
}
