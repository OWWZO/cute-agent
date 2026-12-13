package org.wwz.ai.domain.agent.runtime.llm;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 上下文分项估算。仅用于 ContextMeter 展示，不参与压缩预算。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ContextUsageBreakdownItem {

    private String source;

    private int chars;

    private int tokens;

    private String tokenMethod;

    private String confidence;

    private String tokenizer;
}
