package org.wwz.ai.infrastructure.hotspot.dao.notify;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_delivery_lease")
public class HotspotDeliveryLeasePO {
    @TableId
    private String leaseKey;
    private String holder;
    private LocalDateTime expiresAt;
}
