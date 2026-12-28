import { FC, memo, useEffect, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { HeightTransition } from "@/components/ui/height-transition";
import { Spinner, SpinnerSlot } from "@/components/ui/spinner";
import { ChevronUpIcon, InfoIcon, MinusIcon } from "lucide-react";
import { toast } from "sonner";
import { toastErrorWithRetry } from "@/lib/toastActions";
import {
  dispatchPlanApprovalResume,
  planApprovalApi,
  type PlanApprovalDecideResult,
} from "@/services/planApproval";
import { isHitlNoopAck } from "@/services/agentIngressProtocol";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import {
  buildComposerPlanModel,
  summarizePlanContent,
  type ComposerPlanModel,
  type StructuredPlan,
} from "./planComposerModel";
import type { PlanApprovalHitlCardModel } from "@/conversation/render/hitlCardModel";

type PlanComposerBarProps = {
  /** canonical 行算出的待审批计划。 */
  approval?: PlanApprovalHitlCardModel;
  structuredPlan?: StructuredPlan;
  loading?: boolean;
};

export function hasApprovablePlan(editedPlan: string): boolean {
  return editedPlan.trim().length > 0;
}

/**
 * 依附在输入框上方的计划审批条（ExitPlanMode / PlanSolve stages）。
 *
 * <p>plan_approval 源对齐 ZCode `ElicitationDialog`：只承载审批交互，
 * 计划正文由时间线的只读 `PlanPreviewCard` 展示，避免同一份计划出现两份。</p>
 */
const PlanComposerBar: FC<PlanComposerBarProps> = memo(
  ({ approval, structuredPlan, loading }) => {
    const model = useMemo(
      () =>
        buildComposerPlanModel({
          approval,
          structuredPlan,
        }),
      [approval, structuredPlan]
    );

    // 退场冻结最后一个模型，避免审批结束瞬间先空白再消失。
    const lastModelRef = useRef(model);
    if (model) {
      lastModelRef.current = model;
    }
    const displayModel = model ?? lastModelRef.current;

    // dock 高度容器：计划条进出/换一份计划时高度过渡 + 交叉淡入，
    // 退场快照 inert 不可点，审批按钮不会在淡出期间被误触。
    return (
      <HeightTransition
        contentKey={
          model && displayModel
            ? `plan:${displayModel.source}:${displayModel.approvalId || ""}`
            : "empty"
        }
      >
        {model && displayModel ? (
          <PlanComposerBarInner model={displayModel} loading={loading} />
        ) : null}
      </HeightTransition>
    );
  }
);

const PlanComposerBarInner: FC<{
  model: ComposerPlanModel;
  loading?: boolean;
}> = memo(({ model, loading }) => {
  const [minimized, setMinimized] = useState(false);
  const [summaryExpanded, setSummaryExpanded] = useState(false);
  const [customAnswer, setCustomAnswer] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [pendingAction, setPendingAction] = useState<string | null>(null);
  const [localStatus, setLocalStatus] = useState(model.status);

  useEffect(() => {
    setLocalStatus(model.status);
  }, [model.status]);

  // 只在换了一份待审批计划时清输入：流式更新 planContent/status
  // 不能把正在打的修改意见冲掉。
  useEffect(() => {
    setCustomAnswer("");
    setMinimized(false);
    setSummaryExpanded(false);
  }, [model.approvalId]);

  const status = localStatus || model.status || "pending";
  const isApprovalSkin = model.source === "plan_approval";
  const canApprove =
    isApprovalSkin &&
    Boolean(model.approvalId) &&
    status === "pending" &&
    hasApprovablePlan(model.planContent);

  const runDecision = async (
    action: string,
    execute: () => Promise<PlanApprovalDecideResult>,
    onAccepted: (res: PlanApprovalDecideResult) => void,
    failureText: string
  ) => {
    if (submitting) return;
    setSubmitting(true);
    setPendingAction(action);
    try {
      const res = await execute();
      if (res && res.accepted === false) {
        toast.warning(String(res.message || failureText));
        return;
      }
      onAccepted(res);
    } catch (error) {
      toastErrorWithRetry(
        error instanceof Error ? error.message : failureText,
        () => void runDecision(action, execute, onAccepted, failureText)
      );
    } finally {
      setSubmitting(false);
      setPendingAction(null);
    }
  };

  const approve = async () => {
    if (!model.approvalId || submitting || !canApprove) return;
    const approvalId = model.approvalId;
    await runDecision(
      "approvePlan",
      () => planApprovalApi.approve({ approvalId }),
      (res) => {
        if (isHitlNoopAck(res)) {
          // 已被先到者决议：收起 dock，不重复派发 resume、不冒充本次批准。
          setLocalStatus("answered");
          toast.success("已处理");
          return;
        }
        setLocalStatus("approved");
        const resumeRequestId = String(res?.resumeRequestId || "");
        if (resumeRequestId) {
          dispatchPlanApprovalResume({
            resumeRequestId,
            sessionId: String(res?.sessionId || ""),
            approvalId,
            approved: true,
          });
          toast.success("计划已批准，正在继续执行");
        } else {
          toast.success("计划已批准");
        }
      },
      "批准失败"
    );
  };

  const reject = async (label: string, feedback?: string) => {
    if (!model.approvalId || submitting || status !== "pending") return;
    const approvalId = model.approvalId;
    await runDecision(
      label,
      () =>
        planApprovalApi.reject({
          approvalId,
          feedback: (feedback ?? label).trim() || label,
        }),
      (res) => {
        if (isHitlNoopAck(res)) {
          setLocalStatus("answered");
          toast.success("已处理");
          return;
        }
        setLocalStatus("rejected");
        const resumeRequestId = String(res?.resumeRequestId || "");
        if (resumeRequestId) {
          dispatchPlanApprovalResume({
            resumeRequestId,
            sessionId: String(res?.sessionId || ""),
            approvalId,
            approved: false,
          });
          toast.success("已拒绝，正在继续修订");
        } else {
          toast.success("已拒绝");
        }
      },
      "拒绝失败"
    );
  };

  const submit = async () => {
    const feedback = customAnswer.trim();
    if (!feedback) {
      // 空提交不是拒绝：拒绝必须点明示的「拒绝并退出」。
      return;
    }
    await reject(feedback, feedback);
  };

  const handleAnswerKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (event.nativeEvent.isComposing) return;
    if (event.key === "Enter" && !event.shiftKey) {
      event.preventDefault();
      void submit();
    } else if (event.key === "Escape") {
      // Esc 只收起审批条，绝不等于拒绝；输入内容保留。
      event.preventDefault();
      setMinimized(true);
    }
  };

  if (isApprovalSkin) {
    if (status !== "pending") {
      return null;
    }
    const summary = summarizePlanContent(model.planContent, model.planFilePath);
    const summaryParts = [
      summary.stepCount > 0 ? `共 ${summary.stepCount} 步` : "",
      summary.fileCount > 0 ? `涉及 ${summary.fileCount} 个文件` : "",
      model.planFilePath ? model.planFilePath : "",
    ].filter(Boolean);
    if (minimized) {
      return (
        <div className="w-full shrink-0">
          <div className="cute-approval-pop cute-approval-dock flex w-full items-center gap-3 rounded-[18px] border border-border bg-popover px-3 py-2">
            <span className="min-w-0 flex-1 truncate text-ui-base text-foreground">
              实施计划待审批
              {summaryParts.length ? (
                <span className="text-foreground-subtle">
                  {" · "}
                  {summaryParts.join(" · ")}
                </span>
              ) : null}
            </span>
            <Button
              type="button"
              size="lg"
              variant="outline"
              onClick={() => setMinimized(false)}
            >
              展开审批
            </Button>
          </div>
        </div>
      );
    }
    return (
      <div className="w-full shrink-0">
        <div className="cute-approval-pop cute-approval-dock relative z-1 flex w-full flex-col overflow-hidden rounded-[18px] border border-border bg-popover">
          <div className="flex min-h-0 flex-1 flex-col gap-3 p-3">
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0 flex-1 text-ui-base font-semibold leading-5">
                <Badge
                  variant="outline"
                  className="mr-2 max-w-40 truncate align-baseline text-ui-base"
                >
                  需要权限
                </Badge>
                <span className="whitespace-pre-wrap break-words leading-6 text-foreground">
                  实施计划
                </span>
              </div>
            </div>

            {summaryParts.length || summary.previewSteps.length ? (
              <div className="rounded-xl bg-hover/60 px-3 py-2">
                {summaryParts.length ? (
                  <p className="text-ui-base text-foreground-subtle">
                    {summaryParts.join(" · ")}
                  </p>
                ) : null}
                {summary.previewSteps.length ? (
                  <ol className="mt-1 list-decimal space-y-1 pl-5 text-ui-base leading-normal text-foreground">
                    {(summaryExpanded
                      ? summary.steps
                      : summary.previewSteps
                    ).map((step, index) => (
                      <li key={`${index}-${step}`} className="break-words">
                        {step}
                      </li>
                    ))}
                  </ol>
                ) : null}
                {summary.steps.length > summary.previewSteps.length ? (
                  <button
                    type="button"
                    aria-expanded={summaryExpanded}
                    onClick={() => setSummaryExpanded((value) => !value)}
                    className="mt-1 text-ui-base text-foreground-subtle underline-offset-2 hover:underline"
                  >
                    {summaryExpanded
                      ? "收起步骤"
                      : `展开全部 ${summary.stepCount} 步`}
                  </button>
                ) : null}
              </div>
            ) : null}

            <div
              role="listbox"
              aria-label="实施计划"
              className="space-y-1"
            >
              <button
                type="button"
                role="option"
                aria-selected={false}
                disabled={submitting || !canApprove}
                onClick={() => void approve()}
                className="cute-approval-option flex w-full items-center gap-3 rounded-xl px-3 py-2 text-left outline-none transition-colors hover:bg-hover focus-visible:bg-hover disabled:pointer-events-none disabled:opacity-50"
              >
                <span className="cute-approval-index flex size-6 shrink-0 items-center justify-center self-center rounded-full text-ui-sm font-semibold">
                  1
                </span>
                <span className="min-w-0 flex-1 text-ui-base leading-normal">
                  <span className="text-ui-base font-normal leading-normal text-foreground">
                    批准
                  </span>
                  <span className="ml-2 text-ui-base leading-normal text-foreground-subtle">
                    退出计划模式并开始实施。
                  </span>
                </span>
                <SpinnerSlot pending={pendingAction === "approvePlan"} />
              </button>

              <div className="flex w-full cursor-text items-center gap-3 rounded-xl px-3 py-2 transition-colors hover:bg-hover focus-within:bg-hover">
                <span className="mt-px w-5 shrink-0 self-start text-ui-base font-normal leading-normal text-foreground-subtlest">
                  2.
                </span>
                <textarea
                  rows={1}
                  value={customAnswer}
                  onChange={(event) => setCustomAnswer(event.target.value)}
                  onKeyDown={handleAnswerKeyDown}
                  disabled={submitting}
                  placeholder="输入你的回答..."
                  className="max-h-[5lh] min-h-5 w-full min-w-0 resize-none overflow-y-auto rounded-none border-transparent bg-transparent px-0 py-0 text-ui-base font-normal leading-normal text-foreground outline-none placeholder:text-foreground-subtle focus-visible:ring-0"
                />
              </div>
            </div>

            <div className="flex shrink-0 items-center justify-between gap-2 px-1 max-sm:flex-wrap">
              <p className="flex min-w-0 flex-1 items-center gap-2 text-ui-base text-foreground-subtle max-sm:basis-full">
                <InfoIcon className="size-4 shrink-0 text-foreground" />
                <span className="min-w-0">
                  选择“批准”开始实施，或输入修改意见后提交；Esc 只收起，不会拒绝
                </span>
              </p>
              <div className="flex shrink-0 items-center gap-2">
                <Button
                  type="button"
                  size="lg"
                  variant="outline"
                  disabled={submitting}
                  onClick={() => void reject("Reject and Exit")}
                >
                  <SpinnerSlot pending={pendingAction === "Reject and Exit"} />
                  拒绝并退出
                </Button>
                <Button
                  type="button"
                  size="lg"
                  disabled={submitting || !customAnswer.trim()}
                  onClick={() => void submit()}
                  className="bg-brand text-foreground-inverse hover:bg-brand/80"
                >
                  <SpinnerSlot
                    pending={submitting && pendingAction !== "approvePlan"}
                  />
                  提交
                </Button>
              </div>
            </div>
          </div>
        </div>
      </div>
    );
  }

  // structured_plan：轻量折叠条，不伪装审批卡
  return (
    <div className="pb-2">
    <div className="overflow-hidden rounded-[18px] border border-card-border bg-card">
      <button
        type="button"
        onClick={() => setMinimized((v) => !v)}
        className="flex w-full items-center gap-2 px-3.5 py-2.5 text-left"
      >
        <span className="flex size-6 shrink-0 items-center justify-center text-action">
          {loading && status === "planning" ? (
            <Spinner className="size-4" />
          ) : (
            "≡"
          )}
        </span>
        <span className="min-w-0 flex-1 truncate text-ui-caption font-semibold text-foreground">
          {model.title}
        </span>
        <span className="shrink-0 rounded-full border border-border px-2 py-0.5 text-ui-xs text-foreground-subtle">
          {status === "planning" ? "规划中" : "进行中"}
        </span>
        {minimized ? (
          <ChevronUpIcon className="size-4 text-foreground-subtle" />
        ) : (
          <MinusIcon className="size-4 text-foreground-subtle" />
        )}
      </button>
      {!minimized ? (
        <div className="border-t border-border px-3.5 py-3">
          <pre className="max-h-[200px] overflow-auto whitespace-pre-wrap break-words font-sans text-ui-sm leading-5 text-foreground">
            {model.planContent || "(空计划)"}
          </pre>
        </div>
      ) : null}
    </div>
    </div>
  );
});

PlanComposerBar.displayName = "PlanComposerBar";
PlanComposerBarInner.displayName = "PlanComposerBarInner";

export default PlanComposerBar;
