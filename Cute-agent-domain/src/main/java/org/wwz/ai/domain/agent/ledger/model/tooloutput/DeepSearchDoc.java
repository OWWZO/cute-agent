package org.wwz.ai.domain.agent.ledger.model.tooloutput;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * deep_search 文档摘要。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DeepSearchDoc {

    private String title;

    private String link;

    private String summary;

    private String docType;

    private String publishedDate;

    private String faviconUrl;

    private String author;

    public DeepSearchDoc(String title, String link, String summary) {
        this(title, link, summary, null, null, null, null);
    }

    public DeepSearchDoc(String title, String link, String summary, String docType) {
        this(title, link, summary, docType, null, null, null);
    }

    /**
     * 统一工厂，避免运行时依赖 Lombok Builder 内部类。
     */
    public static DeepSearchDoc of(String title, String link, String summary) {
        return of(title, link, summary, null);
    }

    public static DeepSearchDoc of(String title, String link, String summary, String docType) {
        return new DeepSearchDoc(title, link, summary, docType, null, null, null);
    }

    public static DeepSearchDoc of(String title,
                                   String link,
                                   String summary,
                                   String docType,
                                   String publishedDate,
                                   String faviconUrl,
                                   String author) {
        return new DeepSearchDoc(title, link, summary, docType, publishedDate, faviconUrl, author);
    }
}
