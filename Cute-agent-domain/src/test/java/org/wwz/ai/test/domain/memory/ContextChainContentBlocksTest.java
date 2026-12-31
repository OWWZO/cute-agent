package org.wwz.ai.test.domain.memory;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.memory.ContextCompactor;
import org.wwz.ai.domain.agent.memory.ContextChainMessage;
import org.wwz.ai.domain.agent.memory.ContextMessageProjector;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;

import java.util.List;

public class ContextChainContentBlocksTest {

    @Test
    public void projectsAndHydratesFullMediaContent() {
        Message original = Message.toolMessage(ModelContent.of(
                new TextBlock("image read"),
                new ImageBlock("image/png", "data:image/png;base64,AAAA", null)),
                "call-image", "origin-image");

        ContextMessageProjector projector = new ContextMessageProjector();
        List<ContextChainMessage> rows = projector.project(
                List.of(original), "session-1", "request-1", 7L);

        Assert.assertEquals(1, rows.size());
        Assert.assertTrue(rows.get(0).getContentBlocksJson().contains("\"type\":\"image\""));
        Assert.assertTrue(rows.get(0).getContentBlocksJson().contains("data:image/png;base64,AAAA"));

        Message hydrated = projector.hydrate(rows).get(0);
        Assert.assertEquals("image read", hydrated.getContent());
        Assert.assertTrue(hydrated.getModelContent().hasMedia());
        Assert.assertTrue(hydrated.getModelContent().blocks().stream()
                .anyMatch(ImageBlock.class::isInstance));
        Assert.assertEquals("origin-image", hydrated.getOriginMessageKey());
    }

    @Test
    public void compactionSummaryInputReplacesBinaryMediaWithPlaceholder() {
        Message original = Message.toolMessage(ModelContent.of(
                new TextBlock("image read"),
                new ImageBlock("image/png", "data:image/png;base64,AAAA", null)),
                "call-image");

        Message prepared = new ContextCompactor()
                .prepareMessagesForSummarizer(List.of(original), 1000)
                .get(0);

        Assert.assertFalse(prepared.getModelContent().hasMedia());
        Assert.assertTrue(prepared.getModelContent().text().contains("[image omitted"));
        Assert.assertTrue(prepared.getContent().contains("[image]"));
    }
}
