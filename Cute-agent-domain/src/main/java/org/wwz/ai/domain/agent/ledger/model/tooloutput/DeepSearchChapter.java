package org.wwz.ai.domain.agent.ledger.model.tooloutput;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * deep_search 章节研究结果。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DeepSearchChapter {

    private String chapterId;

    private String title;

    private String content;

    private Integer order;

    private List<String> queries = new ArrayList<>();

    private List<DeepSearchDoc> docs = new ArrayList<>();

    private String summary;

    private String status;

    /** 有界 Review → Search → Edit 轮次；旧数据为空。 */
    private List<DeepSearchIteration> iterations = new ArrayList<>();

    /** 迭代停止原因：SUFFICIENT / NO_ACTION / NO_NEW_EVIDENCE / EDIT_NOOP / MAX_ROUNDS 等。 */
    private String stopReason;

    /** 当前总结版本号；无迭代时为 0 或 null。 */
    private Integer summaryVersion;

    /** 只读视图，避免调用方通过 getter 改动章节内部的查询列表。 */
    public List<String> getQueries() {
        return queries == null ? List.of() : Collections.unmodifiableList(queries);
    }

    /** 只读视图，避免调用方通过 getter 改动章节内部的文档列表。 */
    public List<DeepSearchDoc> getDocs() {
        return docs == null ? List.of() : Collections.unmodifiableList(docs);
    }

    public static DeepSearchChapter of(String chapterId,
                                       String title,
                                       String content,
                                       Integer order,
                                       List<String> queries,
                                       List<DeepSearchDoc> docs,
                                       String summary,
                                       String status) {
        DeepSearchChapter chapter = new DeepSearchChapter();
        chapter.setChapterId(chapterId);
        chapter.setTitle(title);
        chapter.setContent(content);
        chapter.setOrder(order);
        chapter.setQueries(queries == null ? new ArrayList<>() : new ArrayList<>(queries));
        chapter.setDocs(docs == null ? new ArrayList<>() : new ArrayList<>(docs));
        chapter.setSummary(summary);
        chapter.setStatus(status);
        return chapter;
    }
}
