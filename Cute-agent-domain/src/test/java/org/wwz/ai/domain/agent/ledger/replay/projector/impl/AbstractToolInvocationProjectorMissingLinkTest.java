package org.wwz.ai.domain.agent.ledger.replay.projector.impl;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRef;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 空链接不能被 String.valueOf(null) 伪装成 "null" 链接；否则前端会渲染坏链而不是 artifact_not_found。
 */
public class AbstractToolInvocationProjectorMissingLinkTest {

    private final ExposedProjector projector = new ExposedProjector();

    @Test
    public void nullLinksShouldBeMarkedMissing() {
        List<Map<String, Object>> merged = projector.merge(
                List.of(ToolFileRef.builder().fileName("report.md").build()),
                List.of(ArtifactView.builder().fileName("report.md").build()));

        Assert.assertEquals(1, merged.size());
        Assert.assertEquals(Boolean.TRUE, merged.get(0).get("missing"));
        Assert.assertEquals("artifact_not_found", merged.get(0).get("missingReason"));
    }

    @Test
    public void realLinksShouldNotBeMarkedMissing() {
        List<Map<String, Object>> merged = projector.merge(
                List.of(ToolFileRef.builder().fileName("report.md").build()),
                List.of(ArtifactView.builder()
                        .fileName("report.md")
                        .downloadUrl("https://example.com/report.md")
                        .build()));

        Assert.assertEquals(1, merged.size());
        Assert.assertEquals(Boolean.FALSE, merged.get(0).get("missing"));
        Assert.assertFalse(merged.get(0).containsKey("missingReason"));
    }

    @Test
    public void subAgentIdentityShouldBeProjectedFromObservationJson() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolName("Agent")
                .modelContentJson(ModelContent.text("{\"childSessionId\":\"sub_1\",\"childRequestId\":\"sub:1\"}").toJson())
                .build();

        Map<String, Object> tags = projector.nesting(invocation);

        Assert.assertEquals("sub_1", tags.get("childSessionId"));
        Assert.assertEquals("sub:1", tags.get("childRequestId"));
    }

    @Test
    public void runningSubAgentIdentityShouldComeFromLedgerColumnsWithoutToolResult() {
        // 子 Agent 运行期间 tool_result 仍为 NULL；身份必须由派发开始时写入的账本列提供，
        // 否则刷新/重连后的回放卡会落到「历史身份缺失」。
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolName("Agent")
                .childSessionId("sub_ledger")
                .childRequestId("sub:ledger")
                .build();

        Map<String, Object> tags = projector.nesting(invocation);

        Assert.assertEquals("sub_ledger", tags.get("childSessionId"));
        Assert.assertEquals("sub:ledger", tags.get("childRequestId"));
    }

    @Test
    public void ledgerColumnsShouldWinOverObservationJson() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolName("Agent")
                .childSessionId("sub_ledger")
                .childRequestId("sub:ledger")
                .modelContentJson(ModelContent.text("{\"childSessionId\":\"sub_stale\",\"childRequestId\":\"sub:stale\"}").toJson())
                .build();

        Map<String, Object> tags = projector.nesting(invocation);

        Assert.assertEquals("sub_ledger", tags.get("childSessionId"));
        Assert.assertEquals("sub:ledger", tags.get("childRequestId"));
    }

    private static final class ExposedProjector extends AbstractToolInvocationProjector {

        @Override
        public boolean supports(String toolName) {
            return true;
        }

        @Override
        public List<ProjectedReplayEvent> project(ToolInvocationView invocation,
                                                  List<ArtifactView> artifacts,
                                                  AgentStreamAccumulator state) {
            return List.of();
        }

        private List<Map<String, Object>> merge(List<ToolFileRef> fileRefs, List<ArtifactView> artifacts) {
            return mergeFileRefs(fileRefs, artifacts);
        }

        private Map<String, Object> nesting(ToolInvocationView invocation) {
            Map<String, Object> target = new LinkedHashMap<>();
            appendSubAgentNestingTags(target, invocation);
            return target;
        }
    }
}
