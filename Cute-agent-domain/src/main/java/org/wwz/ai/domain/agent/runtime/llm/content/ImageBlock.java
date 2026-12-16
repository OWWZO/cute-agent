package org.wwz.ai.domain.agent.runtime.llm.content;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public final class ImageBlock implements ModelContentBlock {

    private String mediaType;
    private String dataUrl;
    private String detail;

    @Override
    public String type() {
        return "image";
    }

    public String getType() {
        return type();
    }
}
