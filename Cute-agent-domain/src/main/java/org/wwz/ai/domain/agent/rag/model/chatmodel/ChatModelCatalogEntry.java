package org.wwz.ai.domain.agent.rag.model.chatmodel;

import lombok.Data;

import java.io.Serializable;

/**
 * 问数模型目录条目。
 * <p>只承载目录页需要的轻量字段，不包含字段明细，避免一次读取把整库 schema 拉进上下文。</p>
 */
@Data
public class ChatModelCatalogEntry implements Serializable {
    private static final long serialVersionUID = 2149868315723341017L;
    private String modelCode;
    private String modelName;
    /** 模型用途说明；当前取 {@code chat_model_info.use_prompt}。 */
    private String description;
    /** table / sql。 */
    private String type;
    private int columnCount;
}
