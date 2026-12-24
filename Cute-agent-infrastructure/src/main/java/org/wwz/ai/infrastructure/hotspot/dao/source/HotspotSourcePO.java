package org.wwz.ai.infrastructure.hotspot.dao.source;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_source", autoResultMap = true)
public class HotspotSourcePO {
    @TableId
    private String id;
    private String name;
    private String kind;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object config;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object tags;
    private String ownerEntityId;
    private String tier;
    private String selectionClass;
    private String participationMode;
    private String signalGroupId;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object uses;
    private Integer intervalMinutes;
    private Boolean siteFulltext;
    private Boolean syndicateFulltext;
    private Boolean enabled;
    private String health;
    private Integer failCount;
    private LocalDateTime lastFetchAt;
    private LocalDateTime lastOkAt;
    private String lastError;
    @TableField(value = "`cursor`", typeHandler = JsonValueTypeHandler.class)
    private Object cursor;
    private LocalDateTime nextFetchAt;
    private String iconUrl;
    private LocalDateTime iconCheckedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
