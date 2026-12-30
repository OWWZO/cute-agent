import { RefreshCw } from "lucide-react";
import { Spinner } from "@/components/ui/spinner";
import { InlineError } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import type { QrPhase } from "./useChannelBindings";

const QR_RENDER_BASE_URL =
  import.meta.env?.VITE_QR_RENDER_BASE_URL?.replace(/\/+$/, "") ||
  "https://api.qrserver.com/v1/create-qr-code";

interface QrBindDialogProps {
  open: boolean;
  qrUrl: string | null;
  phase: QrPhase;
  error: string | null;
  onClose: () => void;
  onRetry: () => void;
}

function renderQrContent(
  phase: QrPhase,
  error: string | null,
  qrImage: string | null,
  onRetry: () => void
) {
  if (phase === "loading" || phase === "idle") {
    return <Spinner className="size-6 text-muted-foreground" />;
  }

  if (phase === "expired") {
    return (
      <div className="text-center">
        <InlineError>{error || "二维码已失效"}</InlineError>
        <Button
          variant="outline"
          size="sm"
          className="mt-3"
          onClick={onRetry}
        >
          <RefreshCw className="mr-1 size-3.5" />
          重新生成
        </Button>
      </div>
    );
  }

  if (!qrImage) {
    return null;
  }

  return (
    <img
      src={qrImage}
      alt="绑定二维码"
      width={240}
      height={240}
      className="rounded-lg border bg-white p-2"
    />
  );
}

/**
 * 扫码弹层。
 *
 * 项目里没有 QR 编码库，默认使用外部渲染服务；部署时可配置
 * VITE_QR_RENDER_BASE_URL 指向自建渲染端点。
 */
export default function QrBindDialog({
  open,
  qrUrl,
  phase,
  error,
  onClose,
  onRetry,
}: QrBindDialogProps) {
  const qrImage = qrUrl
    ? `${QR_RENDER_BASE_URL}/?size=240x240&margin=8&data=${encodeURIComponent(qrUrl)}`
    : null;

  return (
    <Dialog open={open} onOpenChange={(next) => { if (!next) onClose(); }}>
      <DialogContent className="max-w-sm" aria-label="扫码绑定机器人">
        <DialogHeader>
          <DialogTitle>扫码绑定</DialogTitle>
          <DialogDescription>用手机 QQ 扫描下方二维码并确认</DialogDescription>
        </DialogHeader>

        <div className="mx-auto flex h-[256px] w-[256px] items-center justify-center">
          {renderQrContent(phase, error, qrImage, onRetry)}
        </div>

        {phase === "waiting" ? (
          <p className="flex items-center justify-center gap-2 text-ui-sm text-text-muted">
            <Spinner className="size-3.5" />
            等待扫码确认…
          </p>
        ) : null}

        {qrUrl ? (
          <p className="break-all text-center text-ui-sm text-text-muted">
            扫码失败可复制链接在手机 QQ 打开：{qrUrl}
          </p>
        ) : null}
      </DialogContent>
    </Dialog>
  );
}
