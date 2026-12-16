package org.wwz.ai.domain.agent.runtime.llm.content;

public sealed interface ModelContentBlock permits
        TextBlock, ImageBlock, FileBlock, VideoBlock, ResourceLinkBlock {

    String type();
}
