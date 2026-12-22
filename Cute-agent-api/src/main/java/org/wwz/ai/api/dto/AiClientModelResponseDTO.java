package org.wwz.ai.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * AI客户端模型配置响应 DTO
 * @description AI客户端模型配置响应数据传输对象
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class AiClientModelResponseDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 自增主键ID
     */
    private Long id;

    /**
     * 模型引用标识；允许多条配置共用
     */
    private String modelId;

    /**
     * 关联的API配置ID
     */
    private String apiId;

    /**
     * 模型名称
     */
    private String modelName;

    /**
     * 模型类型：openai、deepseek、claude
     */
    private String modelType;

    /**
     * 模型用途
     */
    private String modelUsage;

    /** 是否支持深度思考：0/1 */
    private Integer supportsThinking;

    /** 是否支持图片输入：0/1 */
    private Integer supportsImage;

    /** 上下文窗口 token */
    private Integer contextWindow;

    /** Responses 模型级探测状态。 */
    private String responsesProbeStatus;

    private LocalDateTime responsesProbeAt;

    private String responsesProbeError;

    /**
     * 状态：0-禁用，1-启用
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
