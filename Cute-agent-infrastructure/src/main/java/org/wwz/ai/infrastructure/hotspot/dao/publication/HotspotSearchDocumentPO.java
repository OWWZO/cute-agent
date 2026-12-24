package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_search_document")
public class HotspotSearchDocumentPO {
    @TableId
    private String articleId;
    private String title;
    private String summary;
    private String bodyText;
    private String searchText;
    private LocalDateTime updatedAt;
}
