package org.wwz.ai.domain.agent.conversation.favicon;

/**
 * 站点图标资源：字节与规范化后的图片 MIME 类型。
 */
public record FaviconResource(byte[] bytes, String contentType) {
}
