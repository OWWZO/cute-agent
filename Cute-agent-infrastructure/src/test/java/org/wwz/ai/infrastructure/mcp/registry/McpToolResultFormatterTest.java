package org.wwz.ai.infrastructure.mcp.registry;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContentBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class McpToolResultFormatterTest {

    @Test
    public void keepsTextAndStructuredContentForModel() {
        McpSchema.CallToolResult result = McpSchema.CallToolResult.builder(
                        List.of(new McpSchema.TextContent("{\"answer\":42}")))
                .structuredContent(Map.of("answer", 42))
                .build();

        ToolResultPayload payload = McpToolResultFormatter.format("demo", result);

        Assert.assertEquals(
                "{\"answer\":42}\n\nStructured content:\n{\n  \"answer\": 42\n}",
                payload.getModelContent().text());
        Assert.assertEquals("{\"answer\":42}", payload.getToolResult());
        Assert.assertFalse(Boolean.TRUE.equals(payload.getFailed()));
    }

    @Test
    public void appendsStructuredContentWhenContentIsEmpty() {
        Map<String, Object> structured = new LinkedHashMap<>();
        structured.put("status", "ok");
        McpSchema.CallToolResult result = McpSchema.CallToolResult.builder(List.of())
                .structuredContent(structured)
                .build();

        ToolResultPayload payload = McpToolResultFormatter.format("demo", result);

        Assert.assertEquals("Structured content:\n{\n  \"status\": \"ok\"\n}",
                payload.getModelContent().text());
        Assert.assertTrue(payload.getToolResult().contains("\"status\""));
    }

    @Test
    public void ignoresEmptyStructuredContent() {
        McpSchema.CallToolResult result = McpSchema.CallToolResult.builder(
                        List.of(new McpSchema.TextContent("plain")))
                .structuredContent(Map.of())
                .build();

        Assert.assertEquals("plain", McpToolResultFormatter.format("demo", result)
                .getModelContent().text());
    }

    @Test
    public void imageContentBecomesImageBlockAndDisplayDoesNotLeakBase64() {
        McpSchema.ImageContent image = McpSchema.ImageContent.builder("AAAA", "image/png").build();
        McpSchema.CallToolResult result = McpSchema.CallToolResult.builder(List.of(image)).build();

        ToolResultPayload payload = McpToolResultFormatter.format("demo", result);
        ModelContent content = payload.getModelContent();

        Assert.assertTrue(content.hasMedia());
        Assert.assertEquals(1, content.blocks().size());
        ModelContentBlock block = content.blocks().get(0);
        Assert.assertTrue(block instanceof ImageBlock);
        Assert.assertEquals("image/png", ((ImageBlock) block).getMediaType());
        Assert.assertEquals("data:image/png;base64,AAAA", ((ImageBlock) block).getDataUrl());
        Assert.assertEquals("[MCP image content omitted: image/png]", payload.getToolResult());
    }

    @Test
    public void keepsTextAndImageInOriginalOrder() {
        McpSchema.CallToolResult result = McpSchema.CallToolResult.builder(List.of(
                        new McpSchema.TextContent("看这张图"),
                        McpSchema.ImageContent.builder("AAAA", "image/png").build()))
                .build();

        ModelContent content = McpToolResultFormatter.format("demo", result).getModelContent();

        Assert.assertEquals(2, content.blocks().size());
        Assert.assertTrue(content.blocks().get(0) instanceof TextBlock);
        Assert.assertEquals("看这张图", ((TextBlock) content.blocks().get(0)).getText());
        Assert.assertTrue(content.blocks().get(1) instanceof ImageBlock);
    }

    @Test
    public void audioResourceAndResourceLinkFollowZcodeShape() {
        McpSchema.CallToolResult result = McpSchema.CallToolResult.builder(List.of(
                        McpSchema.AudioContent.builder("BBBB", "audio/wav").build(),
                        McpSchema.EmbeddedResource.builder(
                                McpSchema.TextResourceContents.builder("file://a.txt", "hello")
                                        .mimeType("text/plain")
                                        .build()).build(),
                        McpSchema.ResourceLink.builder()
                                .uri("file://b.txt")
                                .name("b.txt")
                                .title("B")
                                .build()))
                .build();

        String text = McpToolResultFormatter.format("demo", result).getModelContent().text();

        Assert.assertTrue(text.contains("[MCP audio content omitted: audio/wav]"));
        Assert.assertTrue(text.contains("MCP resource content:"));
        Assert.assertTrue(text.contains("\"uri\": \"file://a.txt\""));
        Assert.assertTrue(text.contains("\"text\": \"hello\""));
        Assert.assertTrue(text.contains("\"type\": \"resource_link\""));
        Assert.assertTrue(text.contains("\"name\": \"b.txt\""));
    }

    @Test
    public void errorMarksFailureAndPrefixesModelContent() {
        McpSchema.CallToolResult result = McpSchema.CallToolResult.builder(
                        List.of(new McpSchema.TextContent("denied")))
                .isError(true)
                .build();

        ToolResultPayload payload = McpToolResultFormatter.format("demo", result);

        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertEquals("MCP tool returned an error:\ndenied", payload.getModelContent().text());
        Assert.assertEquals("Tooldemo Error. denied", payload.getToolResult());
        Assert.assertEquals("denied", payload.getErrorMsg());
    }

    @Test
    public void modernResultRetainsEveryContentType() {
        io.modelcontextprotocol.modern.McpSchema.CallToolResult modern =
                io.modelcontextprotocol.modern.McpSchema.CallToolResult.builder()
                        .content(List.of(
                                io.modelcontextprotocol.modern.McpSchema.TextContent.builder("hi").build(),
                                io.modelcontextprotocol.modern.McpSchema.ImageContent
                                        .builder("AAAA", "image/png").build(),
                                io.modelcontextprotocol.modern.McpSchema.AudioContent
                                        .builder("BBBB", "audio/wav").build(),
                                io.modelcontextprotocol.modern.McpSchema.EmbeddedResource.builder(
                                        io.modelcontextprotocol.modern.McpSchema.TextResourceContents
                                                .builder("file://a.txt", "hello")
                                                .mimeType("text/plain")
                                                .build()).build(),
                                io.modelcontextprotocol.modern.McpSchema.ResourceLink
                                        .builder("file://b.txt", "b.txt")
                                        .title("B")
                                        .build()))
                        .structuredContent(Map.of("ok", true))
                        .build();

        McpSchema.CallToolResult classic = McpRegistry.toClassicResult(modern);

        Assert.assertNotNull(classic);
        Assert.assertEquals(5, classic.content().size());
        Assert.assertTrue(classic.content().get(0) instanceof McpSchema.TextContent);
        Assert.assertTrue(classic.content().get(1) instanceof McpSchema.ImageContent);
        Assert.assertTrue(classic.content().get(2) instanceof McpSchema.AudioContent);
        Assert.assertTrue(classic.content().get(3) instanceof McpSchema.EmbeddedResource);
        Assert.assertTrue(classic.content().get(4) instanceof McpSchema.ResourceLink);
        Assert.assertEquals(Map.of("ok", true), classic.structuredContent());
    }
}
