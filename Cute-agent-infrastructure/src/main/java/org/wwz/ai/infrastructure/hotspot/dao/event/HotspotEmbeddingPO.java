package org.wwz.ai.infrastructure.hotspot.dao.event;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_embedding")
public class HotspotEmbeddingPO {
    private String kind;
    private String refId;
    private String model;
    private String textHash;
    private byte[] vecI8;
    private LocalDateTime createdAt;
}
