package org.wwz.ai.infrastructure.hotspot.dao.notify;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("scheduler_delivery_targets")
public class HotspotNotifyTargetPO {
    @TableId("`key`")
    private String key;
    private String purpose;
    private String kind;
    private Boolean enabled;
    private LocalDateTime enabledAt;
    private String configRef;
    private String note;
    private LocalDateTime updatedAt;
    private String targetKind;
    private String status;
}
