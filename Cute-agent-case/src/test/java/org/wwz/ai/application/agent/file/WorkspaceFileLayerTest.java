package org.wwz.ai.application.agent.file;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceContext;

import java.util.List;

/** 懒加载一层（阶段5追加）：list 语义、childCount、knownVersion 304、分页截断。 */
public class WorkspaceFileLayerTest {

    @Test
    public void listLayerReturnsOneLayerWithChildCountsAndCursor() {
        WorkspaceFileApplicationService service = service(7L);

        WorkspaceFileApplicationService.WorkspaceFileLayer layer =
                service.listLayer("user-1", "session-1", "", null, 500, null);

        Assert.assertNotNull(layer);
        Assert.assertEquals(7L, layer.homeVersion());
        Assert.assertTrue(layer.truncated());
        Assert.assertEquals("cursor-1", layer.nextCursor());
        Assert.assertEquals(2, layer.files().size());
        WorkspaceFileApplicationService.WorkspaceFileEntry dir = layer.files().get(0);
        Assert.assertTrue(dir.isDirectory());
        Assert.assertEquals(Boolean.TRUE, dir.getHasChildren());
        Assert.assertEquals(Integer.valueOf(3), dir.getChildCount());
        Assert.assertNull(dir.getPreviewUrl());
        WorkspaceFileApplicationService.WorkspaceFileEntry file = layer.files().get(1);
        Assert.assertTrue(file.getPreviewUrl().contains("path=root.txt"));
    }

    @Test
    public void listLayerWithUnchangedKnownVersionReturnsNullFor304() {
        WorkspaceFileApplicationService service = service(7L);

        Assert.assertNull(service.listLayer(
                "user-1", "session-1", "", null, 500, 7L));
        // 翻页不走 304：带 cursor 必须回下一页。
        Assert.assertNotNull(service.listLayer(
                "user-1", "session-1", "", "cursor-1", 500, 7L));
    }

    private static WorkspaceFileApplicationService service(long version) {
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        WorkspaceFileApplicationService service = new WorkspaceFileApplicationService(
                authorization,
                Mockito.mock(WorkspaceProviderRegistry.class),
                Mockito.mock(WorkspaceContext.class));
        HomeFileClient client = Mockito.mock(HomeFileClient.class);
        Mockito.when(client.isAvailable()).thenReturn(true);
        Mockito.when(client.stat(Mockito.anyString(), Mockito.anyString(),
                        Mockito.isNull()))
                .thenReturn(new HomeFileClient.HomeStat(
                        "user-1", "", true, "dir", true, null, null, null,
                        null, false, version));
        Mockito.when(client.list(Mockito.eq("user-1"), Mockito.eq(""),
                        Mockito.eq(""), Mockito.any(), Mockito.eq(500)))
                .thenReturn(new HomeFileClient.HomeList(
                        "user-1", "", false,
                        List.of(
                                new HomeFileClient.Entry(
                                        "notes", "notes", "dir", true, null, 1L, null,
                                        null, null, false, null, true, 3),
                                new HomeFileClient.Entry(
                                        "root.txt", "root.txt", "file", false, 5L, 2L, null,
                                        null, 1L, false, null, null, null)),
                        "cursor-1", version));
        service.setHomeFileClient(client);
        return service;
    }
}
