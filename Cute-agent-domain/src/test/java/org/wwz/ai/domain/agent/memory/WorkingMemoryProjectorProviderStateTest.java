package org.wwz.ai.domain.agent.memory;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;

import java.util.List;

public class WorkingMemoryProjectorProviderStateTest {

    private final WorkingMemoryProjector projector = new WorkingMemoryProjector();

    @Test
    public void workingMemoryRowDoesNotStoreProviderState() {
        Message source = Message.builder()
                .role(RoleType.ASSISTANT)
                .content("ok")
                .originMessageKey("llm:17")
                .providerStateJson("{\"version\":1}")
                .build();

        List<WorkingMemoryMessage> rows = projector.project(
                List.of(source), "session-1", "req-1", 9L);
        List<Message> hydrated = projector.hydrate(rows);

        Assert.assertEquals(1, rows.size());
        Assert.assertEquals("llm:17", rows.get(0).getOriginMessageKey());
        Assert.assertEquals(1, hydrated.size());
        Assert.assertEquals("llm:17", hydrated.get(0).getOriginMessageKey());
        Assert.assertNull("provider state 由 invocation 账本回填，不在 working_memory 行保存",
                hydrated.get(0).getProviderStateJson());
    }

    @Test
    public void providerStateIsNotProjectedIntoWorkingMemory() {
        Message source = Message.builder()
                .role(RoleType.ASSISTANT)
                .content("reasoning then tool")
                .providerStateJson("{\"version\":1}")
                .build();

        List<WorkingMemoryMessage> rows = projector.project(
                List.of(source), "session-1", "req-1", 9L);
        List<Message> hydrated = projector.hydrate(rows);

        Assert.assertEquals(1, hydrated.size());
        Assert.assertNull(hydrated.get(0).getProviderStateJson());
    }
}
