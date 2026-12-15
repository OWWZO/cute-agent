package org.wwz.ai.domain.agent.ledger.replay;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.artifact.TaskSummaryArtifactProtocol;
import org.wwz.ai.domain.agent.runtime.llm.LlmControlTagSanitizer;

import java.util.List;

/**
 * 历史回放里的总结结果解析器。
 * 账本保存终答原文（含 {@code $$$} 点名）；不在回放阶段对 artifact 表做交付匹配，
 * 前端用会话文件表按相对路径/文件名映射展示卡片。
 */
public final class SummaryReplayResultResolver {

    private SummaryReplayResultResolver() {
    }

    public static ResolvedSummary resolve(String rawSummaryText) {
        // 历史行可能是清洗逻辑上线前写入的，回放读取时必须再洗一遍，
        // 否则旧会话的 $$$ 文件段会一直被控制标记污染。
        String raw = LlmControlTagSanitizer.sanitize(
                StringUtils.defaultString(rawSummaryText), true);
        List<String> requestedKeys = TaskSummaryArtifactProtocol.extractArtifactKeys(raw);
        return new ResolvedSummary(raw, requestedKeys);
    }

    public static final class ResolvedSummary {

        private final String summaryText;
        private final List<String> artifactKeys;

        public ResolvedSummary(String summaryText, List<String> artifactKeys) {
            this.summaryText = summaryText;
            this.artifactKeys = artifactKeys == null ? List.of() : artifactKeys;
        }

        public String getSummaryText() {
            return summaryText;
        }

        public List<String> getArtifactKeys() {
            return artifactKeys;
        }
    }
}
