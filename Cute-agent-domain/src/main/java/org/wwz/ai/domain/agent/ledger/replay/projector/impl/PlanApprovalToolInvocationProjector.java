package org.wwz.ai.domain.agent.ledger.replay.projector.impl;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.replay.projector.support.PersistedYieldLookup;
import org.wwz.ai.domain.agent.runtime.planmode.IPlanApprovalRepository;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalObservationSupport;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRecord;
import org.wwz.ai.domain.agent.runtime.planmode.PlanArtifactStore;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.TaskToolNames;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * ExitPlanMode 历史回放投影：保留计划正文、审批状态与用户决策，
 * 让刷新后的 HITL dock 仍然拿到自包含的 plan_approval 行。
 */
public class PlanApprovalToolInvocationProjector extends AbstractToolInvocationProjector {

    private final IPlanApprovalRepository planApprovalRepository;

    public PlanApprovalToolInvocationProjector() {
        this(null);
    }

    public PlanApprovalToolInvocationProjector(IPlanApprovalRepository planApprovalRepository) {
        this.planApprovalRepository = planApprovalRepository;
    }

    @Override
    public boolean supports(String toolName) {
        return StringUtils.equalsIgnoreCase(TaskToolNames.EXIT_PLAN_MODE, toolName);
    }

    @Override
    public List<ProjectedReplayEvent> project(ToolInvocationView invocation,
                                              List<ArtifactView> artifacts,
                                              AgentStreamAccumulator state) {
        Map<String, Object> input = readMap(invocation == null ? null : invocation.getInputJson());
        Map<String, Object> observation = readMap(invocation == null ? null : invocation.resolveResultText());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messageType", "plan_approval");
        payload.put("input", input);

        String observedApprovalId = stringValue(observation.get("approvalId"));
        PlanApprovalRecord persisted = findPersistedApproval(observedApprovalId, invocation, state);
        String approvalId = StringUtils.defaultIfBlank(
                observedApprovalId,
                persisted == null ? null : persisted.getApprovalId()
        );
        if (StringUtils.isNotBlank(approvalId)) {
            payload.put("approvalId", approvalId);
        }

        String planContent = persisted == null ? null : persisted.getPlanContent();
        if (StringUtils.isBlank(planContent)) {
            planContent = firstText(
                    observation.get("plan"),
                    observation.get("planContent"),
                    input.get("plan"),
                    input.get("planContent")
            );
        }
        if (StringUtils.isNotBlank(planContent)) {
            payload.put("planContent", planContent);
        }
        if (persisted != null && StringUtils.isNotBlank(persisted.getPlanFilePath())) {
            // 与实时卡片一致：只暴露逻辑文件名，不回传服务器绝对路径。
            payload.put("planFilePath", PlanArtifactStore.RELATIVE_PLAN_PATH);
        }

        if (persisted == null) {
            payload.put("status", "pending");
        } else {
            payload.put("status", PlanApprovalObservationSupport.toClientStatus(persisted.getStatus()));
            if (StringUtils.isNotBlank(persisted.getStatus())) {
                payload.put("persistenceStatus", persisted.getStatus());
            }
            if (persisted.getDecision() != null) {
                payload.put("approved", persisted.getDecision().isApproved());
                payload.put("feedback", persisted.getDecision().getFeedback());
                payload.put("editedPlanContent", persisted.getDecision().getEditedPlanContent());
            }
        }

        return List.of(buildTaskEvent(
                state,
                invocation,
                "plan_approval",
                buildStructuredToolResponse(invocation, "plan_approval", payload),
                buildArtifactRefs(artifacts)
        ));
    }

    private PlanApprovalRecord findPersistedApproval(String approvalId,
                                                     ToolInvocationView invocation,
                                                     AgentStreamAccumulator state) {
        if (planApprovalRepository == null) {
            return null;
        }
        return PersistedYieldLookup.find(
                approvalId,
                invocation,
                id -> planApprovalRepository.findByApprovalId(id).orElse(null),
                planApprovalRepository::listOpenBySessionId,
                PlanApprovalRecord::getToolInvocationId,
                PlanApprovalRecord::getToolCallId,
                state
        );
    }

    private String firstText(Object... values) {
        for (Object value : values) {
            if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return null;
    }
}
