package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_derived_versions")
public class HotspotCacheVersionPO {
    @TableId
    private String scope;
    private Long version;
    private LocalDateTime updatedAt;
}
