import { FC, memo, useState } from "react";
import { SpinnerSlot } from "@/components/ui/spinner";
import { MonitorIcon, PanelRightOpen } from "lucide-react";
import { toast } from "sonner";
import { toastErrorWithRetry } from "@/lib/toastActions";
import type { DesktopHitlCardModel } from "@/conversation/render/hitlCardModel";
import {
  desktopControlApi,
  dispatchDesktopControlClose,
  dispatchDesktopControlPreview,
  dispatchDesktopControlResume,
} from "@/services/desktopControl";
import { isHitlNoopAck } from "@/services/agentIngressProtocol";

type DesktopControlCardProps = {
  model: DesktopHitlCardModel;
};

const DesktopControlCard: FC<DesktopControlCardProps> = memo(({ model }) => {
  const fields = model;
  const alreadyDone = fields.done;
  const [submitting, setSubmitting] = useState(false);
  const [submitted, setSubmitted] = useState(alreadyDone);
  const busy = submitting;
  const done = submitted || alreadyDone;

  const openDesktop = () => {
    if (!fields.streamUrl) {
      toast.warning("桌面地址不可用，请刷新后重试");
      return;
    }
    dispatchDesktopControlPreview();
  };

  const complete = async () => {
    if (!fields.controlId || busy || done) return;
    setSubmitting(true);
    try {
      const res = await desktopControlApi.complete({ controlId: fields.controlId });
      if (res && res.accepted === false) {
        toast.warning(String(res.message || "提交失败，桌面控制可能已结束"));
        return;
      }
      setSubmitted(true);
      if (isHitlNoopAck(res)) {
        // 已被先到者完成：收起卡片，不重复派发 resume。
        dispatchDesktopControlClose({
          taskKey: fields.identity,
          controlId: fields.controlId,
        });
        toast.success("已处理");
        return;
      }
      dispatchDesktopControlClose({
        taskKey: fields.identity,
        controlId: fields.controlId,
      });
      const resumeRequestId = String(res?.resumeRequestId || "");
      if (resumeRequestId) {
        dispatchDesktopControlResume({
          resumeRequestId,
          sessionId: fields.sessionId,
          controlId: fields.controlId,
        });
        toast.success("已完成，正在继续执行");
      } else {
        toast.success("已完成");
      }
    } catch (error) {
      toastErrorWithRetry(error instanceof Error ? error.message : "提交失败", () => void complete());
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div className="cute-ui-card cute-question-card" data-testid="desktop-control-card">
      <div className="cute-ui-card__head">
        <span className="cute-question-card-ic" aria-hidden>
          <MonitorIcon />
        </span>
        <span className="cute-question-card-title">桌面控制</span>
        <span className="cute-approval-badge ml-auto">
          {done ? "已完成" : "待操作"}
        </span>
      </div>
      <div className="cute-ui-card__body flex flex-col gap-2">
        {fields.reason ? <div className="text-ui-caption leading-6">{fields.reason}</div> : null}
        <div className="flex flex-wrap gap-2">
          {fields.streamUrl && !done ? (
            <button
              type="button"
              className="cute-question-card-btn"
              onClick={openDesktop}
            >
              <PanelRightOpen className="h-3.5 w-3.5" aria-hidden="true" />
              在工作区查看
            </button>
          ) : null}
          <button
            type="button"
            className="cute-question-card-btn is-primary"
            disabled={!fields.controlId || busy || done}
            onClick={() => void complete()}
          >
            <SpinnerSlot pending={busy} />
            {done ? "已完成" : "我已完成"}
          </button>
        </div>
      </div>
    </div>
  );
});

DesktopControlCard.displayName = "DesktopControlCard";

export default DesktopControlCard;


