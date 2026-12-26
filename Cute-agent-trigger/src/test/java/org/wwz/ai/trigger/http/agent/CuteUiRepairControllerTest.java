package org.wwz.ai.trigger.http.agent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.springframework.http.ResponseEntity;
import org.wwz.ai.application.agent.cuteui.CuteUiRepairApplicationService;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.Collections;

public class CuteUiRepairControllerTest {

    private static final String HASH = "a".repeat(64);

    @Test
    public void savesValidIntentBlocks() {
        CuteUiRepairApplicationService service =
                Mockito.mock(CuteUiRepairApplicationService.class);
        CuteUiRepairController controller = new CuteUiRepairController(service);

        ResponseEntity<?> response = controller.saveIntents(Map.of(
                "sessionId", "session-1",
                "messageId", "message-1",
                "programHash", HASH,
                "model", "model-1",
                "blocks", List.of(Map.of(
                        "searchText", "old",
                        "replaceText", "new"))));

        Assert.assertEquals(200, response.getStatusCode().value());
        Mockito.verify(service).saveIntents(
                "session-1",
                "message-1",
                HASH,
                List.of(new CuteUiRepairApplicationService.Block("old", "new")),
                "model-1");
    }

    @Test
    public void rejectsNonSha256ProgramKey() {
        CuteUiRepairController controller = new CuteUiRepairController(
                Mockito.mock(CuteUiRepairApplicationService.class));

        ResponseEntity<?> response = controller.saveIntents(Map.of(
                "sessionId", "session-1",
                "messageId", "message-1",
                "programHash", "short",
                "blocks", List.of(Map.of("searchText", "old", "replaceText", "new"))));

        Assert.assertEquals(400, response.getStatusCode().value());
    }

    @Test
    public void listsIntentBlocksInStoredOrder() {
        CuteUiRepairApplicationService service =
                Mockito.mock(CuteUiRepairApplicationService.class);
        Mockito.when(service.listIntents("session-1", "message-1", HASH))
                .thenReturn(List.of(new CuteUiRepairApplicationService.Block("old", "new")));
        CuteUiRepairController controller = new CuteUiRepairController(service);

        ResponseEntity<?> response = controller.listIntents("session-1", "message-1", HASH);

        Assert.assertEquals(200, response.getStatusCode().value());
        List<?> blocks = (List<?>) ((Map<?, ?>) response.getBody()).get("blocks");
        Assert.assertEquals(1, blocks.size());
        Assert.assertEquals("old", ((Map<?, ?>) blocks.get(0)).get("searchText"));
    }

    @Test
    public void rejectsOversizedIntentRequestBeforePersisting() {
        CuteUiRepairApplicationService service =
                Mockito.mock(CuteUiRepairApplicationService.class);
        CuteUiRepairController controller = new CuteUiRepairController(service);
        List<Map<String, String>> blocks = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            blocks.add(Map.of("searchText", "old-" + i, "replaceText", "new-" + i));
        }

        ResponseEntity<?> response = controller.saveIntents(Map.of(
                "sessionId", "session-1",
                "messageId", "message-1",
                "programHash", HASH,
                "blocks", blocks));

        Assert.assertEquals(400, response.getStatusCode().value());
        Mockito.verifyNoInteractions(service);
    }

    @Test
    public void acceptsTwoRoundMergedIntentChain() {
        CuteUiRepairApplicationService service =
                Mockito.mock(CuteUiRepairApplicationService.class);
        CuteUiRepairController controller = new CuteUiRepairController(service);
        List<Map<String, String>> blocks = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            blocks.add(Map.of("searchText", "old-" + i, "replaceText", "new-" + i));
        }

        ResponseEntity<?> response = controller.saveIntents(Map.of(
                "sessionId", "session-1",
                "messageId", "message-1",
                "programHash", HASH,
                "blocks", blocks));

        Assert.assertEquals(200, response.getStatusCode().value());
        Mockito.verify(service).saveIntents(
                Mockito.eq("session-1"),
                Mockito.eq("message-1"),
                Mockito.eq(HASH),
                Mockito.anyList(),
                Mockito.isNull());
    }

    @Test
    public void acceptsLargeSearchReplaceText() {
        CuteUiRepairApplicationService service =
                Mockito.mock(CuteUiRepairApplicationService.class);
        CuteUiRepairController controller = new CuteUiRepairController(service);
        String largeText = "x".repeat(200_000);

        ResponseEntity<?> response = controller.saveIntents(Map.of(
                "sessionId", "session-1",
                "messageId", "message-1",
                "programHash", HASH,
                "blocks", List.of(Map.of(
                        "searchText", largeText,
                        "replaceText", "new"))));

        Assert.assertEquals(200, response.getStatusCode().value());
        Mockito.verify(service).saveIntents(
                "session-1",
                "message-1",
                HASH,
                List.of(new CuteUiRepairApplicationService.Block(largeText, "new")),
                null);
    }

    @Test
    public void rejectsOversizedRepairRequestBeforeCallingModel() {
        CuteUiRepairApplicationService service =
                Mockito.mock(CuteUiRepairApplicationService.class);
        CuteUiRepairController controller = new CuteUiRepairController(service);
        Map<String, Object> body = Map.of(
                "source", "function Block() { return <Stack />; }",
                "diagnostics", Collections.nCopies(33, Map.of("message", "bad")));

        ResponseEntity<?> response = controller.repair(body);

        Assert.assertEquals(400, response.getStatusCode().value());
        Mockito.verifyNoInteractions(service);
    }

    @Test
    public void capsRepairedIntentReplayAtSixtyFourBlocks() {
        CuteUiRepairApplicationService service =
                Mockito.mock(CuteUiRepairApplicationService.class);
        List<CuteUiRepairApplicationService.Block> stored = new ArrayList<>();
        for (int i = 0; i < 65; i++) {
            stored.add(new CuteUiRepairApplicationService.Block("old-" + i, "new-" + i));
        }
        Mockito.when(service.listIntents("session-1", "message-1", HASH))
                .thenReturn(stored);
        CuteUiRepairController controller = new CuteUiRepairController(service);

        ResponseEntity<?> response = controller.listIntents("session-1", "message-1", HASH);

        Assert.assertEquals(200, response.getStatusCode().value());
        List<?> blocks = (List<?>) ((Map<?, ?>) response.getBody()).get("blocks");
        Assert.assertEquals(64, blocks.size());
    }
}
