import { ExternalLink, Monitor, X } from "lucide-react";
import { SimpleTooltip } from "@/components/ui/tooltip";
import { resolveDesktopPreviewUrl } from "./desktopPreviewUrl";

type DesktopPreviewPanelProps = {
  streamUrl: string;
  onClose: () => void;
};

const iconButtonClass =
  "cute-action-icon flex h-8 w-8 items-center justify-center rounded-full text-text-muted transition-colors hover:bg-hover hover:text-text";

const DesktopPreviewPanel: CuteType.FC<DesktopPreviewPanelProps> = ({
  streamUrl,
  onClose,
}) => {
  const safeStreamUrl = resolveDesktopPreviewUrl(streamUrl);
  if (!safeStreamUrl) {
    return null;
  }
  return (
    <section
      className="flex h-full min-h-0 w-full flex-col overflow-hidden bg-cute-bg"
      data-testid="desktop-preview-panel"
    >
      <header className="flex shrink-0 items-center justify-between gap-3 border-b border-line px-3 py-2.5">
        <div className="flex min-w-0 items-center gap-2">
          <Monitor
            className="h-4 w-4 shrink-0 text-text-muted"
            aria-hidden="true"
          />
          <h2 className="truncate text-ui-caption font-semibold text-text">
            桌面预览
          </h2>
        </div>
        <div className="flex shrink-0 items-center gap-1">
          <SimpleTooltip label="在新窗口打开桌面">
            <a
              href={safeStreamUrl}
              target="_blank"
              rel="noopener noreferrer"
              className={iconButtonClass}
              aria-label="在新窗口打开桌面"
            >
              <ExternalLink className="h-4 w-4" aria-hidden="true" />
            </a>
          </SimpleTooltip>
          <SimpleTooltip label="关闭桌面预览">
            <button
              type="button"
              onClick={onClose}
              className={iconButtonClass}
              aria-label="关闭桌面预览"
            >
              <X className="h-4 w-4" aria-hidden="true" />
            </button>
          </SimpleTooltip>
        </div>
      </header>
      <div className="min-h-0 flex-1 bg-black">
        <iframe
          title="E2B 桌面实时预览"
          src={safeStreamUrl}
          allow="clipboard-read; clipboard-write"
          className="h-full w-full border-0 bg-black"
        />
      </div>
    </section>
  );
};

export default DesktopPreviewPanel;
