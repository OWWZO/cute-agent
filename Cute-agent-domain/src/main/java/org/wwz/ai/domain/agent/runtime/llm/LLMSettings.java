package org.wwz.ai.domain.agent.runtime.llm;

import com.alibaba.fastjson.annotation.JSONField;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.util.Map;

/**
 * LLM 配置类。
 * 与 application-dev.yml 中 llm.settings 的 JSON 键一致：使用 snake_case（base_url 等），通过 @JSONField 映射到 camelCase 字段。
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class LLMSettings {
    private String model;

    @JSONField(name = "max_tokens")
    private int maxTokens;

    private double temperature;

    @JSONField(name = "api_type")
    private String apiType;

    /** 明文凭证，禁止进入 toString / equals / hashCode。JSON 字段名 apikey 是对外契约，保持不变。 */
    @JSONField(name = "apikey")
    @ToString.Exclude
    @EqualsAndHashCode.Exclude
    private String apiKey;

    @JSONField(name = "api_version")
    private String apiVersion;

    @JSONField(name = "base_url")
    private String baseUrl;

    @JSONField(name = "interface_url")
    private String interfaceUrl;

    /** chat_completions | responses；旧配置为空时按 responses。 */
    @JSONField(name = "api_mode")
    private String apiMode;

    /** responses 协议使用的请求路径。 */
    @JSONField(name = "responses_path")
    private String responsesPath;

    /** API 连接标识，用于校验隐藏续接状态是否仍属于同一连接。 */
    @JSONField(name = "api_id")
    private String apiId;

    /** 模型级 Responses 探测状态。 */
    @JSONField(name = "responses_probe_status")
    private String responsesProbeStatus;

    @JSONField(name = "function_call_type")
    private String functionCallType;

    @JSONField(name = "max_input_tokens")
    private int maxInputTokens;

    @JSONField(name = "reasoning_effort")
    private String reasoningEffort;

    @JSONField(name = "ext_params")
    private Map<String, Object> extParams;

    /** 当前模型是否支持图片输入（来自模型管理台，默认 false）。 */
    @JSONField(name = "supports_image")
    @Builder.Default
    private boolean supportsImage = false;
}
