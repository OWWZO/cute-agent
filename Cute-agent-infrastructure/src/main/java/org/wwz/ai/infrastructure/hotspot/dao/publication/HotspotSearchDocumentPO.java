package org.wwz.ai.infrastructure.hotspot.dao.publication;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("runtime_search_documents")
public class HotspotSearchDocumentPO {
    @TableId
    private String articleId;
    private String title;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String summary;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String bodyText;
    private String searchText;
    private LocalDateTime updatedAt;
    private String ownerType = "feed_article";
    private String ownerKey;
    private String titleText;
    private String contentHash;
}
