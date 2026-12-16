package org.wwz.ai.domain.agent.runtime.llm.content;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public final class ResourceLinkBlock implements ModelContentBlock {

    private String uri;
    private String name;
    private String title;

    @Override
    public String type() {
        return "resource_link";
    }

    public String getType() {
        return type();
    }
}
