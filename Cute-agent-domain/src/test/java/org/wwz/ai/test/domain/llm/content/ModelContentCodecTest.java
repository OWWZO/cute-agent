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

    @Test
    public void lenientParsingDegradesTruncatedOrNonArrayJsonInsteadOfThrowing() {
        ModelContent truncated = ModelContent.fromJsonLenient("[{\"type\":\"text\",\"text\":\"半截");
        ModelContent nonArray = ModelContent.fromJsonLenient("{\"type\":\"text\",\"text\":\"旧格式\"}");

        Assert.assertEquals("[legacy content omitted]", truncated.text());
        Assert.assertEquals("[legacy content omitted]", nonArray.text());
    }

    @Test
    public void lenientParsingSkipsNonObjectElementsAndUnknownTypes() {
        ModelContent content = ModelContent.fromJsonLenient(
                "[{\"type\":\"text\",\"text\":\"保留\"},\"脏元素\",{\"type\":\"audio\",\"url\":\"a.mp3\"}]");

        Assert.assertEquals(2, content.blocks().size());
        Assert.assertEquals("保留", content.text().split("\n\n")[0]);
        Assert.assertTrue(content.text().contains("[legacy content omitted: audio]"));
    }

    @Test
    public void lenientParsingReplacesLegacyMediaWithoutDataUrl() {
        ModelContent content = ModelContent.fromJsonLenient(
                "[{\"type\":\"image\",\"mediaType\":\"image/png\"},"
                        + "{\"type\":\"video\",\"mediaType\":\"video/mp4\"}]");

        Assert.assertEquals("[image omitted: legacy record]\n\n[video omitted: legacy record]",
                content.text());
    }
}
