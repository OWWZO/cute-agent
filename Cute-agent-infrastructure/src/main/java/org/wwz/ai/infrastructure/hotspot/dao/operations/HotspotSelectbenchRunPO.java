package org.wwz.ai.infrastructure.hotspot.dao.operations;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import org.wwz.ai.infrastructure.hotspot.dao.typehandler.JsonValueTypeHandler;

import java.time.LocalDateTime;

@Data
@TableName(value = "hotspot_selectbench_run", autoResultMap = true)
public class HotspotSelectbenchRunPO {
    @TableId
    private Long id;
    private String label;
    @TableField("`split`")
    private String split;
    private Integer sampleSize;
    private Long seed;
    private String promptVersion;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object models;
    @TableField(typeHandler = JsonValueTypeHandler.class)
    private Object summary;
    private LocalDateTime createdAt;
    private String importedBy;
}
