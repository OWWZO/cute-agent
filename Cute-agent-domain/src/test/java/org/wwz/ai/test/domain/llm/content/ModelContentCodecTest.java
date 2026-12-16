package org.wwz.ai.test.domain.llm.content;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.content.FileBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ResourceLinkBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.VideoBlock;

public class ModelContentCodecTest {

    @Test
    public void roundTripsAllSupportedBlocksInOrder() {
        ModelContent content = ModelContent.of(
                new TextBlock("hello"),
                new ImageBlock("image/png", "data:image/png;base64,AAA", "high"),
                new FileBlock("application/pdf", "report.pdf", "https://file.example.com/report.pdf", null, "report text"),
                new VideoBlock("video/mp4", "data:video/mp4;base64,BBB"),
                new ResourceLinkBlock("https://file.example.com/image.png", "image.png", "Generated image"));

        ModelContent parsed = ModelContent.fromJson(content.toJson());

        Assert.assertEquals(content, parsed);
        Assert.assertEquals("hello", parsed.text());
        Assert.assertTrue(parsed.hasMedia());
        Assert.assertEquals(5, parsed.blocks().size());
    }

    @Test
    public void withoutBinaryReplacesMediaButKeepsResourceLinks() {
        ModelContent content = ModelContent.of(
                new TextBlock("result"),
                new ImageBlock("image/png", "data:image/png;base64,AAA", null),
                new VideoBlock("video/mp4", "data:video/mp4;base64,BBB"),
                new FileBlock("application/pdf", "report.pdf", "https://file.example.com/report.pdf", null, null),
                new ResourceLinkBlock("https://file.example.com/image.png", "image.png", "Generated image"));

        ModelContent audit = content.withoutBinary();

        Assert.assertFalse(audit.blocks().stream().anyMatch(ImageBlock.class::isInstance));
        Assert.assertFalse(audit.blocks().stream().anyMatch(VideoBlock.class::isInstance));
        Assert.assertTrue(audit.text().contains("[image omitted"));
        Assert.assertTrue(audit.text().contains("[video omitted"));
        Assert.assertEquals(2, audit.blocks().stream().filter(ResourceLinkBlock.class::isInstance).count());
    }

    @Test
    public void withTextKeepsMediaBlocksAndReplacesOnlyTextBlocks() {
        ModelContent content = ModelContent.of(
                new ImageBlock("image/png", "data:image/png;base64,AAA", null),
                new TextBlock("old"),
                new TextBlock("duplicate"));

        ModelContent updated = content.withText("new");

        Assert.assertEquals("new", updated.text());
        Assert.assertTrue(updated.hasMedia());
        Assert.assertTrue(updated.blocks().get(0) instanceof ImageBlock);
    }
}
