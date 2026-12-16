package org.wwz.ai.domain.agent.runtime.llm.content;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public final class VideoBlock implements ModelContentBlock {

    private String mediaType;
    private String dataUrl;

    @Override
    public String type() {
        return "video";
    }

    public String getType() {
        return type();
    }
}
