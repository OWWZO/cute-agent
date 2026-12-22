import { ArrowLeft, ArrowUpRight } from "lucide-react";

import { Button } from "@/components/ui/button";

import type { ToolCatalogItem, ToolFunction } from "./toolCatalog";
import { getToolCatalogIcon } from "./toolCatalogIcons";

export type ToolDetailProps = {
  tool: ToolCatalogItem;
  onBack: () => void;
  onSelectFunction: (toolFunction: ToolFunction) => void;
};

function getCommandKindLabel(kind: ToolCatalogItem["kind"]): string {
  return kind === "opencli-site" ? "OpenCLI 命令" : "BaseTool 名称";
}

export default function ToolDetail({ tool, onBack, onSelectFunction }: ToolDetailProps) {
  const Icon = getToolCatalogIcon(tool.iconKey);

  return (
    <section className="min-w-0 space-y-5" aria-labelledby="tool-detail-title">
      <Button
        type="button"
        variant="ghost"
        className="-ml-2 text-text-muted"
        onClick={onBack}
      >
        <ArrowLeft aria-hidden="true" />
        返回工具列表
      </Button>

      <div className="flex min-w-0 items-start gap-3 border-b border-line pb-4">
        <span className="inline-flex h-10 w-10 shrink-0 items-center justify-center rounded-md border border-line bg-surface-raised text-action">
          <Icon aria-hidden="true" className="h-5 w-5" />
        </span>
        <div className="min-w-0">
          <h2 id="tool-detail-title" className="text-base font-semibold text-text">
            {tool.title}
          </h2>
          <p className="mt-1 max-w-3xl break-words text-ui-caption leading-5 text-text-muted">
            {tool.description}
          </p>
        </div>
      </div>

      <div className="flex items-center justify-between gap-3">
        <h3 className="workspace-admin-section-title">功能</h3>
        <span className="workspace-admin-section-meta">{tool.functions.length} 项</span>
      </div>
      <div className="grid grid-cols-[repeat(auto-fill,minmax(min(100%,270px),1fr))] gap-3">
        {tool.functions.map((toolFunction) => (
          <button
            key={toolFunction.id}
            type="button"
            aria-label={`配置任务：${toolFunction.title}`}
            onClick={() => onSelectFunction(toolFunction)}
            className="flex min-h-[192px] min-w-0 flex-col items-start rounded-md border border-line bg-surface-raised p-4 text-left transition-[border-color,background-color,box-shadow,transform] duration-[var(--duration-base)] hover:border-line-strong hover:bg-surface hover:-translate-y-0.5 hover:shadow-md motion-reduce:translate-none focus-visible:outline-none focus-visible:shadow-[var(--focus-ring)]"
          >
            <span className="flex w-full items-start justify-between gap-3">
              <span className="text-sm font-medium leading-5 text-text">
                {toolFunction.title}
              </span>
              <ArrowUpRight aria-hidden="true" className="h-4 w-4 shrink-0 text-text-faint" />
            </span>
            {toolFunction.access === "write" ? (
              <span className="mt-2 rounded-full border border-danger bg-danger-soft px-2 py-0.5 text-ui-sm font-semibold text-danger">
                写入操作
              </span>
            ) : null}
            <span className="mt-2 line-clamp-3 min-h-[60px] w-full break-words text-ui-sm leading-5 text-text-muted">
              {toolFunction.description}
            </span>
            <span className="mt-auto w-full border-t border-line pt-3 text-left">
              <span className="block text-ui-xs font-medium uppercase text-text-faint">
                {getCommandKindLabel(tool.kind)}
              </span>
              <code className="mt-1 block break-all font-mono text-ui-sm text-text">
                {toolFunction.command ?? toolFunction.id}
              </code>
            </span>
          </button>
        ))}
      </div>
    </section>
  );
}
