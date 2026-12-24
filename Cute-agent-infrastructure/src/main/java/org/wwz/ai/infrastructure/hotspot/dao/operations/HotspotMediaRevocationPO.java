package org.wwz.ai.infrastructure.hotspot.dao.operations;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_media_revocation")
public class HotspotMediaRevocationPO {
    @TableId
    private String urlHash;
    private LocalDateTime expiresAt;
}
