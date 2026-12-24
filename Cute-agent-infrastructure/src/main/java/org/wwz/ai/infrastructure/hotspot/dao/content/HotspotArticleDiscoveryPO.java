package org.wwz.ai.infrastructure.hotspot.dao.content;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("hotspot_article_discovery")
public class HotspotArticleDiscoveryPO {
    private String articleId;
    private String sourceId;
    private String via;
    private LocalDateTime discoveredAt;
}
