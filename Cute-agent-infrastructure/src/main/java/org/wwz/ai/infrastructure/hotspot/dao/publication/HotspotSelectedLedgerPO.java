package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_selected_ledger", autoResultMap = true)
public class HotspotSelectedLedgerPO {
    @TableId
    private Long seq;
    private String articleId;
    private String op;
    private LocalDateTime changedAt;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object payload;
}
