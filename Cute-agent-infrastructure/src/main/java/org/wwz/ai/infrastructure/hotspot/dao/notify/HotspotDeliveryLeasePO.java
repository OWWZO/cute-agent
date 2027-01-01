package org.wwz.ai.infrastructure.hotspot.dao.notify;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_work_items")
public class HotspotDeliveryLeasePO {
    @TableId
    private String leaseKey;
    private String holder;
    private LocalDateTime expiresAt;
    private String workClass = "delivery_lease";
    private String source = "system";
    private String state = "running";
}
