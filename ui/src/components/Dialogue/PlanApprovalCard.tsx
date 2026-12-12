import { FC, memo, useEffect, useRef, useState } from "react";
import {
  ChevronUpIcon,
  LoaderCircleIcon,
  MinusIcon,
} from "lucide-react";
import { toast } from "sonner";
import {
  dispatchPlanApprovalResume,
  planApprovalApi,
} from "@/services/planApproval";
import MarkdownRenderer from "@/components/ActionPanel/MarkdownRenderer";
import {
  isPlanApprovalApproved,
  pickPlanApprovalFields,
} from "@/components/ChatView/planComposerModel";
import type { PlanApprovalHitlCardModel } from "@/conversation/render/hitlCardModel";
import { cn } from "@/lib/utils";

type PlanApprovalCardProps = {
  tool?: CHAT.Task;
  model?: PlanApprovalHitlCardModel;
};

/**
 * 拒绝动作的文案同时承担两个职责：作为 `feedback` 发给后端、作为 `pendingAction`
 * 标识前端 spinner。抽成常量避免两处字面量漂移。
 */
const REJECT_AND_EXIT = "Reject and Exit";
const REVISE = "Revise";

export function shouldHandlePlanApprovalShortcut(
  container: Pick<HTMLElement, "contains"> | null,
  activeElement: Element | null
): boolean {
  return Boolean(container && activeElement && container.contains(activeElement));
}

export function buildPlanApprovalApprovePayload({
  approvalId,
  planContent,
  editedPlan,
  feedback,
}: {
  approvalId: string;
  planContent: string;
  editedPlan: string;
  feedback: string;
}) {
  return {
    approvalId,
    editedPlanContent: editedPlan !== planContent ? editedPlan : undefined,
    feedback: feedback.trim() || undefined,
  };
}

export function resolvePlanApprovalSessionId(
  responseSessionId: string | undefined,
  resultMap: Record<string, unknown>
): string {
  return String(
    responseSessionId || resultMap.sessionId || ""
  );
}

/**
 * ExitPlanMode 挂起卡片（对标 Kimi ApprovalCard plan_review）。
 * 用户批准/拒绝后 POST /api/agent/plan-approval/*，唤醒后端 Agent 线程。
 */
function pickPlanFields(tool: CHAT.Task) {
  const fields = pickPlanApprovalFields(tool);
  const resultMap = (tool) as Record<string, unknown>;
  const editedPlanContent = String(
    resultMap.editedPlanContent || ""
  );
  return {
    resultMap,
    approvalId: fields.approvalId,
    planContent: fields.planContent,
    status: fields.status,
    editedPlanContent,
    approved: fields.approved,
  };
}

function resolveDecision(
  status: string,
  approved: boolean | undefined
): "approved" | "rejected" | null {
  if (status === "approved" || status === "rejected") {
    return status;
  }
  if (status === "decided") {
    return approved === false ? "rejected" : "approved";
  }
  return null;
}

const PlanApprovalCard: FC<PlanApprovalCardProps> = memo(({ tool, model }) => {
  const {
    resultMap,
    approvalId,
    planContent,
    status,
    editedPlanContent,
    approved,
  } = model
    ? {
        resultMap: { isFinal: model.isFinal },
        approvalId: model.approvalId,
        planContent: model.planContent,
        status: model.status,
        editedPlanContent: model.editedPlanContent,
        approved: model.approved,
      }
    : tool
      ? pickPlanFields(tool)
      : {
          resultMap: {},
          approvalId: "",
          planContent: "",
          status: "",
          editedPlanContent: "",
          approved: undefined,
        };
  const alreadyDone =
    status === "approved" ||
    status === "rejected" ||
    status === "decided" ||
    status === "cancelled" ||
    status === "timeout" ||
    Boolean(resultMap.isFinal && status !== "pending");

  const [minimized, setMinimized] = useState(false);
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const [feedback, setFeedback] = useState("");
  const [editedPlan, setEditedPlan] = useState(
    editedPlanContent || planContent
  );
  const [submitting, setSubmitting] = useState(false);
  const [pendingAction, setPendingAction] = useState<string | null>(null);
  const [decision, setDecision] = useState<"approved" | "rejected" | null>(
    resolveDecision(status, approved)
  );
  const containerRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    setEditedPlan(editedPlanContent || planContent);
  }, [editedPlanContent, planContent, approvalId]);

  useEffect(() => {
    if (status === "approved" || status === "rejected") {
      setDecision(status);
    } else if (status === "decided" && typeof approved === "boolean") {
      setDecision(approved ? "approved" : "rejected");
    }
  }, [approved, status]);

  const submitted = alreadyDone || decision !== null;

  const afterDecide = (
    kind: "approved" | "rejected",
    res:
      | {
          accepted?: boolean;
          resumeRequestId?: string;
          sessionId?: string;
          message?: string;
        }
      | undefined
  ) => {
    if (res && res.accepted === false) {
      toast.warning(String(res.message || "操作失败，请求可能已结束"));
      return;
    }
    setDecision(kind);
    const resumeRequestId = String(res?.resumeRequestId || "");
    if (resumeRequestId) {
      dispatchPlanApprovalResume({
        resumeRequestId,
        sessionId: resolvePlanApprovalSessionId(res?.sessionId, resultMap),
        approvalId,
        approved: kind === "approved",
      });
      toast.success(
        kind === "approved" ? "计划已批准，正在继续执行" : "已拒绝，正在继续修订"
      );
      return;
    }
    toast.success(kind === "approved" ? "计划已批准" : "已拒绝");
  };

  const approve = async () => {
    if (!approvalId || submitting || submitted) return;
    setSubmitting(true);
    setPendingAction("approvePlan");
    try {
      const res = await planApprovalApi.approve(buildPlanApprovalApprovePayload({
        approvalId,
        planContent,
        editedPlan,
        feedback,
      }));
      afterDecide("approved", res);
    } catch (error) {
      toast.error(error instanceof Error ? error.message : "批准失败");
    } finally {
      setSubmitting(false);
      setPendingAction(null);
    }
  };

  const reject = async (label: string, fb?: string) => {
    if (!approvalId || submitting || submitted) return;
    setSubmitting(true);
    setPendingAction(label);
    try {
      const res = await planApprovalApi.reject({
        approvalId,
        feedback: (fb ?? feedback).trim() || label,
      });
      afterDecide("rejected", res);
      setFeedbackOpen(false);
    } catch (error) {
      toast.error(error instanceof Error ? error.message : "拒绝失败");
    } finally {
      setSubmitting(false);
      setPendingAction(null);
    }
  };

  const decisionActionsRef = useRef({ approve, reject });
  decisionActionsRef.current = { approve, reject };

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (submitted || submitting || minimized || feedbackOpen) return;
      if (
        !shouldHandlePlanApprovalShortcut(
          containerRef.current,
          document.activeElement
        )
      ) {
        return;
      }
      const tag = (document.activeElement?.tagName ?? "").toLowerCase();
      if (tag === "input" || tag === "textarea") return;
      if (e.key === "1") {
        e.preventDefault();
        void decisionActionsRef.current.approve();
      } else if (e.key === "2") {
        e.preventDefault();
        setFeedbackOpen(true);
      } else if (e.key === "3") {
        e.preventDefault();
        void decisionActionsRef.current.reject(REJECT_AND_EXIT);
      }
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [submitted, submitting, minimized, feedbackOpen]);

  if (decision === "approved" || isPlanApprovalApproved(status, approved)) {
    return null;
  }

  if (!approvalId) {
    return (
      <div className="kimi-ui-card kimi-appr">
        <div className="kimi-ui-card__head">
          <span className="kimi-appr-ic">!</span>
          <span className="kimi-appr-title">计划审批</span>
        </div>
        <div className="kimi-ui-card__body">计划标识缺失，暂时无法提交审批</div>
      </div>
    );
  }

  const title = decision === "rejected" ? "计划已拒绝" : "按这份计划开始执行？";

  return (
    <div
      ref={containerRef}
      className={cn("kimi-ui-card kimi-appr", minimized && "is-minimized")}
    >
      <div className="kimi-ui-card__head">
        <span className="kimi-appr-ic">!</span>
        <span className="kimi-appr-title">{title}</span>
        {!minimized && !submitted ? (
          <span className="kimi-appr-badge">需要确认</span>
        ) : null}
        {submitted ? (
          <span className="kimi-appr-badge">
            {decision === "rejected" ||
            status === "rejected" ||
            approved === false
              ? "只读 · 已拒绝"
              : "只读 · 已批准"}
          </span>
        ) : null}
        <button
          type="button"
          className="kimi-appr-min"
          aria-label={minimized ? "展开" : "收起"}
          onClick={() => setMinimized((v) => !v)}
        >
          {minimized ? (
            <ChevronUpIcon className="size-4" />
          ) : (
            <MinusIcon className="size-4" />
          )}
        </button>
      </div>

      {!minimized ? (
        <>
          <div className="kimi-ui-card__body">
            <div className="kimi-appr-plan">
              {submitted ? (
                <MarkdownRenderer
                  markDownContent={editedPlan || planContent || "(空计划)"}
                  className="chat-markdown"
                />
              ) : (
                <textarea
                  value={editedPlan}
                  onChange={(event) => setEditedPlan(event.target.value)}
                  disabled={submitting}
                  rows={12}
                  placeholder="计划 Markdown 正文（可编辑后执行）"
                />
              )}
            </div>

            {feedbackOpen && !submitted ? (
              <div className="kimi-appr-feedback">
                <textarea
                  value={feedback}
                  onChange={(event) => setFeedback(event.target.value)}
                  rows={2}
                  placeholder="说明需要如何修订计划…"
                  disabled={submitting}
                  onKeyDown={(e) => {
                    if (e.key === "Enter" && !e.shiftKey) {
                      e.preventDefault();
                      void reject(REVISE, feedback);
                    } else if (e.key === "Escape") {
                      e.preventDefault();
                      setFeedbackOpen(false);
                      setFeedback("");
                    }
                  }}
                />
                <div className="kimi-appr-hint">Enter 提交修订 · Esc 取消</div>
              </div>
            ) : null}
          </div>

          {!submitted ? (
            <div className="kimi-ui-card__foot">
              <div className="kimi-appr-actions">
                <button
                  type="button"
                  className="kimi-appr-btn is-primary"
                  disabled={submitting || !(editedPlan || planContent).trim()}
                  onClick={() => void approve()}
                >
                  {pendingAction === "approvePlan" ? (
                    <LoaderCircleIcon className="size-3.5 animate-spin" />
                  ) : null}
                  执行计划
                  <span className="kimi-appr-kbd">1</span>
                </button>
                <button
                  type="button"
                  className="kimi-appr-btn"
                  disabled={submitting}
                  onClick={() => setFeedbackOpen(true)}
                >
                  修改计划
                  <span className="kimi-appr-kbd">2</span>
                </button>
                <button
                  type="button"
                  className="kimi-appr-btn is-danger"
                  disabled={submitting}
                  onClick={() => void reject(REJECT_AND_EXIT)}
                >
                  {pendingAction === REJECT_AND_EXIT ? (
                    <LoaderCircleIcon className="size-3.5 animate-spin" />
                  ) : null}
                  拒绝并退出
                  <span className="kimi-appr-kbd">3</span>
                </button>
              </div>
            </div>
          ) : null}
        </>
      ) : null}
    </div>
  );
});

PlanApprovalCard.displayName = "PlanApprovalCard";

export default PlanApprovalCard;
