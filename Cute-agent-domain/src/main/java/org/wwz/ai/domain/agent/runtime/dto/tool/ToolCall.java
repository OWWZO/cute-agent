package org.wwz.ai.domain.agent.runtime.dto.tool;

import com.alibaba.fastjson.annotation.JSONField;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 工具调用类
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ToolCall {
    private String id;
    private String type;
    private Function function;
    /** 流式工具卡的临时身份；只用于同一轮 SSE 合并，不进入工具调用 JSON。 */
    @JSONField(serialize = false)
    private String streamKey;
    /** Responses 的 function_call item id；只用于同一轮 SSE 合并，不进入工具调用 JSON。 */
    @JSONField(serialize = false)
    private String itemId;

    /**
     * 函数信息类
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @Builder
    public static class Function {
        private String name;
        private String arguments;
    }
}
