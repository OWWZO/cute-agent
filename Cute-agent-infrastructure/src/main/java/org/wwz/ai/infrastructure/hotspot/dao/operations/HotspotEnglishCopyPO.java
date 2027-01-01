package org.wwz.ai.infrastructure.hotspot.dao.operations;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("feed_content_variants")
public class HotspotEnglishCopyPO {
    private String sourceKind;
    private String sourceKey;
    private String locale;
    private String variantKind = "english_copy";
    private String variantText;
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
