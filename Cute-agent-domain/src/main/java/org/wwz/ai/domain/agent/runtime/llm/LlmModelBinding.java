package org.wwz.ai.domain.agent.runtime.llm;

import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import lombok.Value;

/**
 * 一次出站调用所需的模型绑定（来自 DB 管理台，不含 yml）。
 * <p>
 * [id] 是配置行唯一标识；[modelId] 是前端/角色配置使用的模型引用，可重复；[modelName] 是上游模型名。
 */
@Value
@Builder
public class LlmModelBinding {

    Long id;
    String modelId;
    String modelName;
    String apiId;
    /** 模型用途；使用 fallback/backup/备用模型标记备用模型。 */
    String modelUsage;
    /** 对外展示的模型类型。 */
    String modelType;
    /**
     * 是否支持深度思考（reasoning_effort）：{@code 1}=支持，{@code 0}=不支持，
     * {@code null}=未配置（调用方不能直接拆箱，按不支持处理）。
     */
    Integer supportsThinking;
    /** 是否支持图片输入：{@code 1}=支持，{@code 0}=不支持，{@code null}=未配置按不支持处理。 */
    Integer supportsImage;
    String baseUrl;
    /** 明文凭证，禁止进入 toString / equals / hashCode。 */
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    String apiKey;
    /** 对话补全路径；空则由 {@link LlmModelCatalog#toSettings(LlmModelBinding)} 回落到默认 /chat/completions。 */
    String completionsPath;
    /** 所属 API 连接选择的协议；旧配置为空时按 responses。 */
    String apiMode;
    /** Responses 请求路径。 */
    String responsesPath;
    /** 模型级 Responses 探测状态。 */
    String responsesProbeStatus;
    /** 上下文窗口（输入侧 token 上限）。 */
    Integer contextWindow;
}
