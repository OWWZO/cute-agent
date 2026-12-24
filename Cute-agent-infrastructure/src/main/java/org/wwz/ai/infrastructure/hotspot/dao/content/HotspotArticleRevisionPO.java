package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_article_revision")
public class HotspotArticleRevisionPO {
    private String articleId;
    private Integer revision;
    private String contentHash;
    private String title;
    private String bodyText;
    private LocalDateTime createdAt;
}
