package org.wwz.ai.test.domain.llm.content;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.content.FileBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ResourceLinkBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationBudget;

public class ModelContentBudgetTest {

    private static final String SMALL_IMAGE = "data:image/png;base64,AAAA";

    @Test
    public void resourceLinksDoNotConsumeBinaryMediaQuota() {
        java.util.List<org.wwz.ai.domain.agent.runtime.llm.content.ModelContentBlock> blocks =
                new java.util.ArrayList<>();
        for (int i = 0; i < 9; i++) {
            blocks.add(new ImageBlock("image/png", SMALL_IMAGE, null));
        }
        blocks.add(new ResourceLinkBlock("https://file.example.com/image.png", "image.png", "Generated image"));

        ModelContent bounded = ToolObservationBudget.apply(null, "image_generation_tool", ModelContent.of(blocks));

        Assert.assertEquals(8, bounded.blocks().stream().filter(ImageBlock.class::isInstance).count());
        Assert.assertTrue(bounded.blocks().stream().anyMatch(ResourceLinkBlock.class::isInstance));
        Assert.assertTrue(bounded.text().contains("[image omitted"));
    }

    @Test
    public void oversizedBinaryMediaBecomesTextPlaceholder() {
        ModelContent content = ModelContent.of(
                new TextBlock("result"),
                new ImageBlock("image/png", "data:image/png;base64," + "A".repeat(14_000_000), null));

        ModelContent bounded = ToolObservationBudget.apply(null, "workspace_read", content);

        Assert.assertFalse(bounded.blocks().stream().anyMatch(ImageBlock.class::isInstance));
        Assert.assertTrue(bounded.text().contains("[image omitted"));
        Assert.assertTrue(bounded.text().contains("bytes"));
    }

    @Test
    public void unsupportedMediaTypeBecomesTextPlaceholder() {
        ModelContent content = ModelContent.of(
                new TextBlock("result"),
                new ImageBlock("image/tiff", SMALL_IMAGE, null));

        ModelContent bounded = ToolObservationBudget.apply(null, "workspace_read", content);

        Assert.assertFalse(bounded.blocks().stream().anyMatch(ImageBlock.class::isInstance));
        Assert.assertTrue(bounded.text().contains("unsupported media type image/tiff"));
    }

    @Test
    public void fileBlocksWithoutBinaryArePreserved() {
        FileBlock file = new FileBlock("application/pdf", "report.pdf",
                "https://file.example.com/report.pdf", null, "report text");

        ModelContent bounded = ToolObservationBudget.apply(null, "workspace_read",
                ModelContent.of(new TextBlock("result"), file));

        Assert.assertTrue(bounded.blocks().stream().anyMatch(FileBlock.class::isInstance));
    }
}
