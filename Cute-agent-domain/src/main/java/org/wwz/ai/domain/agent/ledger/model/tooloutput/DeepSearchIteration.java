package org.wwz.ai.domain.agent.ledger.model.tooloutput;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * DeepSearch 单章的一轮 Review → Search → Edit 迭代记录。
 *
 * <p>只承载展示需要的短摘要；正文片段已在投影层截断，不能塞入整篇总结。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DeepSearchIteration {

    private Integer round;

    private Review review;

    private Search search;

    private Edit edit;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Review {
        private Boolean sufficient;
        private java.util.List<String> gaps;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Search {
        private java.util.List<String> queries;
        private java.util.List<Source> addedSources;
        private java.util.List<String> droppedSourceIds;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Source {
        private String id;
        private String title;
        private String url;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Edit {
        private Boolean applied;
        private Integer baseVersion;
        private Integer summaryVersion;
        private java.util.List<Op> ops;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Op {
        private String action;
        private String reason;
        private String before;
        private String after;
    }
}
