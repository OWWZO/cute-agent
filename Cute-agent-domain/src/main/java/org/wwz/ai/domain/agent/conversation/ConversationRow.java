package org.wwz.ai.domain.agent.conversation;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 会话展示行（wire v1）。
 *
 * <p>一行必须自包含：渲染这一行不允许再读另一行的正文来补事实。
 * {@code payload} 按 kind 定义，禁止塞入原始 SSE 帧、{@code resultMap} 或
 * {@code eventData} 这类需要前端二次解析的自由 JSON。</p>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ConversationRow {

    public static final String PROTOCOL_VERSION = "3.0";

    private String protocolVersion;

    /** 会话内稳定展示身份；同一业务实体只允许一个 row。 */
    private String rowId;

    /** 业务实体身份：llm:* / tool:* / artifact:* / subagent:* / hitl:* / plan:* / notice:*。 */
    private String entityId;

    private String sessionId;

    private String runId;

    /** 用户可见轮次；续跑 run 与触发它的那一轮共享 turnId。 */
    private String turnId;

    /** 同一模型 response 的正文/思考/工具共享。 */
    private String assistantResponseId;

    @Builder.Default
    private ConversationRowKind kind = ConversationRowKind.SYSTEM_NOTICE;

    @Builder.Default
    private ConversationRowStatus status = ConversationRowStatus.RUNNING;

    /** 稳定排序键；首次分配后不变。 */
    private long orderKey;

    private String parentRowId;

    /** ISO-8601；用字符串而不是时间类型，避免 wire 序列化依赖容器配置。 */
    private String createdAt;

    private String updatedAt;

    @Builder.Default
    private Map<String, Object> payload = new LinkedHashMap<>();

    /**
     * 投影归约内部使用的字段袋，只允许服务端读写，不直接出现在 wire 上。
     */
    @JsonIgnore
    public Map<String, Object> getPayload() {
        return payload;
    }

    /**
     * wire 出口：按 kind 输出封闭 payload；未知键在这里被丢弃。
     */
    @JsonProperty("payload")
    public ConversationRowPayload wirePayload() {
        return ConversationRowPayloads.of(kind, payload);
    }
}
