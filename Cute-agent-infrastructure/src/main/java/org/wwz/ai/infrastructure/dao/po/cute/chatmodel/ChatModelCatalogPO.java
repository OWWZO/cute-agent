package org.wwz.ai.infrastructure.dao.po.cute.chatmodel;

import lombok.Data;

import java.io.Serializable;

/**
 * 问数模型目录查询结果。
 * <p>只承载目录页需要的轻量字段，不包含模型 content 与字段明细。</p>
 */
@Data
public class ChatModelCatalogPO implements Serializable {

    private static final long serialVersionUID = 2149868315723341017L;

    private String modelCode;
    private String modelName;
    private String description;
    private String type;
    private Integer columnCount;
}
