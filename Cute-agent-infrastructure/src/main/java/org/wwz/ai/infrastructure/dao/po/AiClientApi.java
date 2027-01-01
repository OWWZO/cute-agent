package org.wwz.ai.infrastructure.dao.po;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * AI客户端API配置表
 * @description AI客户端API配置表 PO 对象
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class AiClientApi {

    /**
     * 主键ID
     */
    private Long id;

    /**
     * API ID
     */
    private String apiId;

    /**
     * 基础URL
     */
    private String baseUrl;

    /**
     * API密钥
     */
    @ToString.Exclude
    private String apiKey;

    /** spec 034 第 6 批：密钥引用（aes-gcm:v1/legacy-plain），落盘不存明文。 */
    private String secretRef;

    /** spec 034 第 6 批：主密钥加密后的 API Key 密文。 */
    @ToString.Exclude
    private String secretCiphertext;

    /**
     * 对话补全路径
     */
    private String completionsPath;

    /** chat_completions | responses。 */
    private String apiMode;

    /** Responses API 路径。 */
    private String responsesPath;

    /**
     * 嵌入向量路径
     */
    private String embeddingsPath;

    /**
     * 状态(0:禁用,1:启用)
     */
    private Integer status;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

}
