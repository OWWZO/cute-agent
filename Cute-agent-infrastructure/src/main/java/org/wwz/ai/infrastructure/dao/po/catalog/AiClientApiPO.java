package org.wwz.ai.infrastructure.dao.po.catalog;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.io.Serializable;
import java.time.LocalDateTime;

/** Catalog 上下文 API 配置持久化对象。 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AiClientApiPO implements Serializable {
    private Long id;
    private String apiId;
    private String baseUrl;
    @ToString.Exclude
    private String apiKey;

    /** spec 034 第 6 批：密钥引用（aes-gcm:v1/legacy-plain），落盘不存明文。 */
    private String secretRef;

    /** spec 034 第 6 批：主密钥加密后的 API Key 密文。 */
    @ToString.Exclude
    private String secretCiphertext;
    private String completionsPath;
    private String apiMode;
    private String responsesPath;
    private String embeddingsPath;
    private Integer status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
