package org.wwz.ai.domain.agent.runtime.llm.content;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public final class FileBlock implements ModelContentBlock {

    private String mediaType;
    private String name;
    private String uri;
    private String dataUrl;
    private String text;

    @Override
    public String type() {
        return "file";
    }

    public String getType() {
        return type();
    }
}
