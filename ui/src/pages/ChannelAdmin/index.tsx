import { Bot, RefreshCw, Unlink } from "lucide-react";
import { AnimatePresence, motion } from "motion/react";
import { useListItemMotion } from "@/components/ui/content-swap";
import { Spinner } from "@/components/ui/spinner";
import { InlineError } from "@/components/ui/alert";
import WorkspaceAdminHeader from "@/components/WorkspaceAdminHeader";
import { Button } from "@/components/ui/button";
import { confirm } from "@/components/ui/confirm-dialog";
import { EmptyState } from "@/components/ui/empty-state";
import { cn } from "@/lib/utils";
import type { ChannelBindingStatus } from "@/services/channel";
import QrBindDialog from "./QrBindDialog";
import { useChannelBindings } from "./useChannelBindings";

const STATUS_STYLE: Record<ChannelBindingStatus, string> = {
  ACTIVE: "bg-success",
  ERROR: "bg-destructive",
  PENDING: "bg-warning",
  DISABLED: "bg-muted-foreground",
};

const STATUS_LABEL: Record<ChannelBindingStatus, string> = {
  ACTIVE: "已连接",
  ERROR: "连接失败",
  PENDING: "连接中",
  DISABLED: "已停用",
};

interface ChannelAdminProps {
  embedded?: boolean;
}

export default function ChannelAdmin({ embedded }: ChannelAdminProps) {
  const {
    loading,
    loadError,
    mine,
    qr,
    qrPhase,
    qrError,
    startBind,
    closeQr,
    retry,
    unbind,
    reload,
  } = useChannelBindings();

  const binding = mine?.binding ?? null;
  const listItem = useListItemMotion();

  const handleUnbind = () => {
    confirm({
      title: "解绑机器人",
      content:
        "解绑后机器人会下线，QQ 侧无法再接续之前的对话。历史会话仍可在 Web UI 查看。",
      okText: "解绑",
      danger: true,
      onOk: unbind,
    });
  };

  return (
    <div className="workspace-admin-shell">
      <WorkspaceAdminHeader
        title="机器人管理"
        description="绑定你自己的 QQ 机器人，任何 QQ 用户都可以私聊或 @ 它对话"
        icon={Bot}
        embedded={embedded}
      />

      <div className="workspace-admin-body">
        <div className="workspace-admin-body-inner">
        <div className="mx-auto w-full max-w-[var(--container-reading)] space-y-4">
          <AnimatePresence initial={false} mode="popLayout">
          {loading && !mine ? (
            <motion.div key="loading" {...listItem()} className="flex items-center gap-2 text-ui-base text-text-muted">
              <Spinner className="size-4" />
              加载中…
            </motion.div>
          ) : loadError && !mine ? (
            <motion.div key="error" {...listItem()} className="rounded-xl border border-line bg-surface-raised">
              <EmptyState
                icon={Bot}
                title="绑定状态加载失败"
                description={loadError}
                action={
                  <Button
                    variant="action-outline"
                    onClick={() => void reload()}
                  >
                    <RefreshCw className="mr-1 size-3.5" />
                    重新加载
                  </Button>
                }
              />
            </motion.div>
          ) : binding ? (
            <motion.div key={`binding-${binding.appId}`} {...listItem()} className="rounded-xl border border-line bg-surface-raised p-5">
              <div className="flex items-start justify-between gap-4">
                <div className="min-w-0">
                  <div className="flex items-center gap-2">
                    <span
                      className={cn(
                        "size-2 rounded-full",
                        STATUS_STYLE[binding.status]
                      )}
                      aria-hidden="true"
                    />
                    <span className="text-ui-base font-normal text-text">
                      {STATUS_LABEL[binding.status]}
                    </span>
                  </div>
                  <p className="mt-2 truncate text-ui-sm text-text-muted">
                    AppID：{binding.appId}
                  </p>
                  {binding.connectedAt ? (
                    <p className="mt-1 text-ui-sm text-text-muted">
                      连接时间：{binding.connectedAt}
                    </p>
                  ) : null}
                  {binding.lastError ? (
                    <InlineError className="mt-1 text-ui-sm text-danger">
                      {binding.lastError}
                    </InlineError>
                  ) : null}
                </div>

                <div className="flex shrink-0 gap-2">
                  {binding.status === "ERROR" ? (
                    <Button variant="outline" size="sm" onClick={() => void retry()}>
                      <RefreshCw className="mr-1 size-3.5" />
                      重试
                    </Button>
                  ) : null}
                  <Button variant="outline" size="sm" onClick={handleUnbind}>
                    <Unlink className="mr-1 size-3.5" />
                    解绑
                  </Button>
                </div>
              </div>

            </motion.div>
          ) : (
            <motion.div key="empty" {...listItem()} className="rounded-xl border border-line bg-surface-raised">
              <EmptyState
                icon={Bot}
                title="还没有绑定机器人"
                description={`已用 ${mine?.globalBindingCount ?? 0}/${mine?.maxBindings ?? 0}，扫码绑定后即可在 QQ 里对话`}
                action={
                  <Button onClick={() => void startBind()}>扫码绑定</Button>
                }
              />
            </motion.div>
          )}
          </AnimatePresence>
        </div>
        </div>
      </div>

      <QrBindDialog
        open={qrPhase !== "idle"}
        qrUrl={qr?.qrUrl ?? null}
        phase={qrPhase}
        error={qrError}
        onClose={closeQr}
        onRetry={() => void startBind()}
      />
    </div>
  );
}
