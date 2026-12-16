package org.wwz.ai.test.spring.ai;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.test.util.ReflectionTestUtils;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCall;
import org.wwz.ai.domain.agent.runtime.llm.content.FileBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.ResourceLinkBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.VideoBlock;
import org.wwz.ai.infrastructure.llm.springai.SpringAiMessageMapper;

import java.util.List;

public class SpringAiMessageMapperMediaTest {

    @Test
    public void toolImageIsSentAsMediaWhileUnsupportedBlocksBecomeText() {
        SpringAiMessageMapper converter = newConverter();
        ModelContent content = ModelContent.of(
                new TextBlock("tool result"),
                new ImageBlock("image/png", "data:image/png;base64,AAAA", null),
                new VideoBlock("video/mp4", "data:video/mp4;base64,BBBB"),
                new FileBlock("application/pdf", "report.pdf", "https://file.example.com/report.pdf",
                        "data:application/pdf;base64,CCCC", null),
                new ResourceLinkBlock("https://file.example.com/image.png", "image.png", "Generated image"));

        List<org.springframework.ai.chat.messages.Message> converted = converter.convert(List.of(
                LlmMessage.builder().role(RoleType.ASSISTANT).content("read")
                        .toolCalls(List.of(toolCall())).build(),
                LlmMessage.builder().role(RoleType.TOOL).toolCallId("call-media")
                        .content(content.text()).modelContent(content).build()));

        Assert.assertEquals(3, converted.size());
        ToolResponseMessage response = (ToolResponseMessage) converted.get(1);
        String responseData = response.getResponses().get(0).responseData();
        Assert.assertTrue(responseData.contains("tool result"));
        Assert.assertTrue(responseData.contains("[video omitted"));
        Assert.assertTrue(responseData.contains("[file omitted"));
        Assert.assertTrue(responseData.contains("[resource_link]"));

        UserMessage mediaMessage = (UserMessage) converted.get(2);
        Assert.assertEquals(1, mediaMessage.getMedia().size());
        Assert.assertEquals("image/png", mediaMessage.getMedia().get(0).getMimeType().toString());
    }

    @Test
    public void userMessageKeepsOnlyImageMediaAndDescribesOtherBlocks() {
        SpringAiMessageMapper converter = newConverter();
        ModelContent content = ModelContent.of(
                new TextBlock("请处理附件"),
                new ImageBlock("image/png", "data:image/png;base64,AAAA", null),
                new VideoBlock("video/mp4", "data:video/mp4;base64,BBBB"),
                new FileBlock("application/pdf", "report.pdf", "https://file.example.com/report.pdf", null, null),
                new ResourceLinkBlock("https://file.example.com/image.png", "image.png", "Generated image"));

        List<org.springframework.ai.chat.messages.Message> converted = converter.convert(List.of(
                LlmMessage.builder().role(RoleType.USER).content(content.text()).modelContent(content).build()));

        Assert.assertEquals(1, converted.size());
        UserMessage message = (UserMessage) converted.get(0);
        Assert.assertEquals(1, message.getMedia().size());
        Assert.assertTrue(message.getText().contains("请处理附件"));
        Assert.assertTrue(message.getText().contains("[video omitted"));
        Assert.assertTrue(message.getText().contains("[file omitted"));
        Assert.assertTrue(message.getText().contains("[resource_link]"));
    }

    @Test
    public void multipleToolImagesKeepOrder() {
        SpringAiMessageMapper converter = newConverter();
        ModelContent content = ModelContent.of(
                new TextBlock("two images"),
                new ImageBlock("image/png", "data:image/png;base64,AAAA", null),
                new ImageBlock("image/jpeg", "data:image/jpeg;base64,BBBB", null));

        List<org.springframework.ai.chat.messages.Message> converted = converter.convert(List.of(
                LlmMessage.builder().role(RoleType.ASSISTANT).content("read")
                        .toolCalls(List.of(toolCall())).build(),
                LlmMessage.builder().role(RoleType.TOOL).toolCallId("call-media")
                        .content(content.text()).modelContent(content).build()));

        Assert.assertEquals(3, converted.size());
        UserMessage mediaMessage = (UserMessage) converted.get(2);
        Assert.assertEquals(2, mediaMessage.getMedia().size());
        Assert.assertEquals("image/png", mediaMessage.getMedia().get(0).getMimeType().toString());
        Assert.assertEquals("image/jpeg", mediaMessage.getMedia().get(1).getMimeType().toString());
    }

    private LlmToolCall toolCall() {
        return LlmToolCall.builder()
                .id("call-media")
                .type("function")
                .name("workspace_read")
                .arguments("{}")
                .build();
    }

    private SpringAiMessageMapper newConverter() {
        SpringAiMessageMapper converter = new SpringAiMessageMapper();
        CuteConfig cuteConfig = new CuteConfig();
        cuteConfig.setSensitivePatterns("{}");
        ReflectionTestUtils.setField(converter, "cuteConfig", cuteConfig);
        return converter;
    }
}
