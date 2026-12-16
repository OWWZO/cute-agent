package org.wwz.ai.domain.agent.runtime.llm.content;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public final class TextBlock implements ModelContentBlock {

    private String text;

    @Override
    public String type() {
        return "text";
    }

    public String getType() {
        return type();
    }
}
