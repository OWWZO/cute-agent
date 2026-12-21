package org.wwz.ai.infrastructure.mcp.registry;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.core.util.Separators;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.spec.McpSchema;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContentBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把 MCP {@code CallToolResult} 转换成工具执行结果载体。
 *
 * <p>模型可见内容对齐 ZCode：文本、图片、音频占位、资源文本与
 * {@code structuredContent} 都保留；前端/账本仍使用 {@code toolResult} 文本，
 * 不把协议 envelope 或图片 base64 直接铺到展示面。</p>
 */
final class McpToolResultFormatter {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    static {
        DefaultPrettyPrinter printer = new DefaultPrettyPrinter()
                .withSeparators(Separators.createDefaultInstance()
                        .withObjectFieldValueSpacing(Separators.Spacing.AFTER));
        printer.indentObjectsWith(new DefaultIndenter("  ", "\n"));
        printer.indentArraysWith(new DefaultIndenter("  ", "\n"));
        OBJECT_MAPPER.setDefaultPrettyPrinter(printer);
    }

    private McpToolResultFormatter() {
    }

    static ToolResultPayload format(String toolName, McpSchema.CallToolResult result) {
        if (result == null) {
            return failure("Tool" + StringUtils.defaultIfBlank(toolName, "Unknown") + " Error.");
        }
        if (Boolean.TRUE.equals(result.isError())) {
            String detail = displayText(toolName, result);
            String errorDetail = StringUtils.isBlank(detail)
                    ? "Tool" + StringUtils.defaultIfBlank(toolName, "Unknown") + " Error."
                    : detail;
            ModelContent modelContent = toModelContent(result);
            String modelError = "MCP tool returned an error:\n" + flattenModelContent(modelContent);
            return ToolResultPayload.builder()
                    .toolResult("Tool" + StringUtils.defaultIfBlank(toolName, "Unknown")
                            + " Error. " + errorDetail)
                    .modelContent(ModelContent.text(modelError))
                    .failed(Boolean.TRUE)
                    .errorMsg(errorDetail)
                    .build();
        }
        return ToolResultPayload.builder()
                .toolResult(displayText(toolName, result))
                .modelContent(toModelContent(result))
                .failed(Boolean.FALSE)
                .build();
    }

    static ModelContent toModelContent(McpSchema.CallToolResult result) {
        if (result == null) {
            return ModelContent.text("");
        }
        List<ModelContentBlock> blocks = new ArrayList<>();
        if (result.content() != null) {
            for (McpSchema.Content content : result.content()) {
                appendModelBlocks(blocks, content);
            }
        }
        if (hasInformativeStructuredContent(result.structuredContent())) {
            blocks.add(new TextBlock("Structured content:\n"
                    + writePrettyJson(result.structuredContent())));
        }
        if (blocks.isEmpty()) {
            return ModelContent.text(writePrettyJson(result));
        }
        boolean allText = blocks.stream().allMatch(block -> block instanceof TextBlock);
        if (!allText) {
            return ModelContent.of(blocks);
        }
        List<String> parts = new ArrayList<>(blocks.size());
        for (ModelContentBlock block : blocks) {
            parts.add(((TextBlock) block).getText());
        }
        return ModelContent.text(String.join("\n\n", parts));
    }

    static String displayText(String toolName, McpSchema.CallToolResult result) {
        if (result == null) {
            return "Tool" + StringUtils.defaultIfBlank(toolName, "Unknown") + " Error.";
        }
        String text = extractTextContent(result.content());
        if (StringUtils.isNotBlank(text)) {
            return text;
        }
        if (result.structuredContent() != null) {
            return writePrettyJson(result.structuredContent());
        }
        List<String> nonText = new ArrayList<>();
        if (result.content() != null) {
            for (McpSchema.Content content : result.content()) {
                String visible = nonTextContent(content);
                if (StringUtils.isNotBlank(visible)) {
                    nonText.add(visible);
                }
            }
        }
        if (!nonText.isEmpty()) {
            return String.join("\n\n", nonText);
        }
        return writePrettyJson(result);
    }

    static String writePrettyJson(Object value) {
        if (value == null) {
            return "null";
        }
        try {
            return OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    private static void appendModelBlocks(List<ModelContentBlock> blocks, McpSchema.Content content) {
        if (content instanceof McpSchema.TextContent text) {
            if (StringUtils.isNotEmpty(text.text())) {
                blocks.add(new TextBlock(text.text()));
            }
            return;
        }
        if (content instanceof McpSchema.ImageContent image) {
            if (StringUtils.isNotEmpty(image.data()) && StringUtils.isNotEmpty(image.mimeType())) {
                blocks.add(new ImageBlock(
                        image.mimeType(),
                        asDataUrl(image.data(), image.mimeType()),
                        null));
            } else {
                blocks.add(new TextBlock("[MCP image content omitted: "
                        + StringUtils.defaultIfBlank(image.mimeType(), "unknown") + "]"));
            }
            return;
        }
        if (content instanceof McpSchema.AudioContent audio) {
            blocks.add(new TextBlock("[MCP audio content omitted: "
                    + StringUtils.defaultIfBlank(audio.mimeType(), "unknown") + "]"));
            return;
        }
        if (content instanceof McpSchema.EmbeddedResource resource) {
            blocks.add(new TextBlock("MCP resource content:\n"
                    + writePrettyJson(resourceJson(resource))));
            return;
        }
        if (content instanceof McpSchema.ResourceLink link) {
            blocks.add(new TextBlock(writePrettyJson(linkJson(link))));
            return;
        }
        blocks.add(new TextBlock(writePrettyJson(content)));
    }

    private static String nonTextContent(McpSchema.Content content) {
        if (content instanceof McpSchema.ImageContent image) {
            return "[MCP image content omitted: "
                    + StringUtils.defaultIfBlank(image.mimeType(), "unknown") + "]";
        }
        if (content instanceof McpSchema.AudioContent audio) {
            return "[MCP audio content omitted: "
                    + StringUtils.defaultIfBlank(audio.mimeType(), "unknown") + "]";
        }
        if (content instanceof McpSchema.EmbeddedResource resource) {
            return "MCP resource content:\n" + writePrettyJson(resourceJson(resource));
        }
        if (content instanceof McpSchema.ResourceLink link) {
            return writePrettyJson(linkJson(link));
        }
        return writePrettyJson(content);
    }

    private static Map<String, Object> resourceJson(McpSchema.EmbeddedResource embedded) {
        McpSchema.ResourceContents resource = embedded == null ? null : embedded.resource();
        if (resource == null) {
            return Map.of();
        }
        Map<String, Object> map = new LinkedHashMap<>();
        putIfPresent(map, "uri", resource.uri());
        putIfPresent(map, "mimeType", resource.mimeType());
        if (resource instanceof McpSchema.TextResourceContents text) {
            putIfPresent(map, "text", text.text());
        } else if (resource instanceof McpSchema.BlobResourceContents blob) {
            putIfPresent(map, "blob", blob.blob());
        }
        return map;
    }

    private static Map<String, Object> linkJson(McpSchema.ResourceLink link) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "resource_link");
        putIfPresent(map, "name", link.name());
        putIfPresent(map, "title", link.title());
        putIfPresent(map, "uri", link.uri());
        putIfPresent(map, "description", link.description());
        putIfPresent(map, "mimeType", link.mimeType());
        if (link.size() != null) {
            map.put("size", link.size());
        }
        return map;
    }

    private static String extractTextContent(List<McpSchema.Content> contents) {
        if (contents == null || contents.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (McpSchema.Content content : contents) {
            if (content instanceof McpSchema.TextContent text
                    && StringUtils.isNotBlank(text.text())) {
                parts.add(text.text());
            }
        }
        return String.join("\n\n", parts);
    }

    private static boolean hasInformativeStructuredContent(Object value) {
        if (value == null) {
            return false;
        }
        if (value instanceof Map<?, ?> map) {
            return !map.isEmpty();
        }
        if (value instanceof Collection<?> collection) {
            return !collection.isEmpty();
        }
        if (value.getClass().isArray()) {
            return Array.getLength(value) > 0;
        }
        return true;
    }

    private static String flattenModelContent(ModelContent content) {
        if (content == null) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (ModelContentBlock block : content.blocks()) {
            if (block instanceof TextBlock text) {
                parts.add(text.getText());
            } else if (block instanceof ImageBlock image) {
                parts.add("[Attached " + StringUtils.defaultIfBlank(image.getMediaType(), "image")
                        + ": MCP image]");
            }
        }
        return String.join("\n\n", parts);
    }

    private static String asDataUrl(String data, String mimeType) {
        return data.startsWith("data:") ? data : "data:" + mimeType + ";base64," + data;
    }

    private static void putIfPresent(Map<String, Object> target, String key, String value) {
        if (StringUtils.isNotEmpty(value)) {
            target.put(key, value);
        }
    }

    private static ToolResultPayload failure(String message) {
        return ToolResultPayload.failure(message, message, null, message);
    }
}
