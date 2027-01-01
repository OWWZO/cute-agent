package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("memory_embeddings")
public class HotspotEmbeddingPO {
    private String kind;
    private String refId;
    private String model;
    private String textHash;
    private byte[] vecI8;
    private LocalDateTime createdAt;
}
