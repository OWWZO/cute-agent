package org.wwz.ai.test.domain.memory;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.memory.ContextChainMessage;
import org.wwz.ai.domain.agent.memory.ContextMessageProjector;
import org.wwz.ai.domain.agent.runtime.dto.Message;

import java.util.List;

/**
 * hydrate 必须保留 originMessageKey，否则重新投影会生成不同的跨投影身份。
 */
public class ContextMessageProjectorOriginKeyTest {

    @Test
    public void hydrateKeepsOriginMessageKey() {
        ContextMessageProjector projector = new ContextMessageProjector();
        Message original = Message.userMessage("q", null, "origin-1");

        List<ContextChainMessage> rows = projector.project(List.of(original), "s1", "r1", 1L);
        Assert.assertEquals("origin-1", rows.get(0).getOriginMessageKey());

        List<Message> hydrated = projector.hydrate(rows);
        Assert.assertEquals("origin-1", hydrated.get(0).getOriginMessageKey());
    }
}
