package org.wwz.ai.infrastructure.hotspot.dao.operations;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_english_copy")
public class HotspotEnglishCopyPO {
    @TableId
    private String zhHash;
    private String zh;
    private String kind;
    private String en;
    private String originalOf;
    private Integer failures;
    private Long heldBy;
    private LocalDateTime updatedAt;
}
