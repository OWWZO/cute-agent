package org.wwz.ai.domain.agent.runtime.tool.common.websearch;

/**
 * 搜索结果附带的一张图片 URL，不包含图片二进制。
 */
public record SearchImage(String imageUrl,
                          String thumbnailUrl,
                          String pageUrl,
                          String title,
                          String sourceDomain) {
}
