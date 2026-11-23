package org.wwz.ai.domain.agent.memory;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;

import java.util.List;

public class WorkingMemoryProjectorProviderStateTest {

    private final WorkingMemoryProjector projector = new WorkingMemoryProjector();

    @Test
    public void chatCompletionsMessageShouldProjectNullProviderState() {
        List<WorkingMemoryMessage> rows = projector.project(List.of(
                Message.builder().role(RoleType.ASSISTANT).content("ok").build()),
                "session-1", "req-1", 9L);

        Assert.assertEquals(1, rows.size());
        Assert.assertNull(rows.get(0).getProviderStateJson());
    }

    @Test
    public void responsesProviderStateShouldProjectAndHydrate() {
        Message source = Message.builder()
                .role(RoleType.ASSISTANT)
                .content("reasoning then tool")
                .providerStateJson("{\"version\":1}")
                .build();

        List<WorkingMemoryMessage> rows = projector.project(
                List.of(source), "session-1", "req-1", 9L);
        List<Message> hydrated = projector.hydrate(rows);

        Assert.assertEquals("{\"version\":1}", rows.get(0).getProviderStateJson());
        Assert.assertEquals(1, hydrated.size());
        Assert.assertEquals("{\"version\":1}", hydrated.get(0).getProviderStateJson());
    }

    @Test
    public void clearedProviderStateShouldStayClearedAfterHydrate() {
        WorkingMemoryMessage row = WorkingMemoryMessage.builder()
                .sessionId("session-1")
                .requestId("req-1")
                .role(RoleType.ASSISTANT.name())
                .content("terminal response")
                .providerStateJson(null)
                .build();

        List<Message> hydrated = projector.hydrate(List.of(row));

        Assert.assertEquals(1, hydrated.size());
        Assert.assertNull(hydrated.get(0).getProviderStateJson());
    }
}
