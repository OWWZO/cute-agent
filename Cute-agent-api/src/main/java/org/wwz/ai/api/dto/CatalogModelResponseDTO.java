package org.wwz.ai.api.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * 登录用户可见的模型安全元数据。
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class CatalogModelResponseDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private String modelId;

    private String modelName;

    private String modelType;

    /** 用途标记原值；普通模型为 default/缺省的/默认等，展示层不挂徽标。 */
    private String modelUsage;

    private Integer supportsThinking;

    private Integer supportsImage;

    private Integer contextWindow;

    /** 1 表示当前可用于对话选择。 */
    private Integer status;
}
