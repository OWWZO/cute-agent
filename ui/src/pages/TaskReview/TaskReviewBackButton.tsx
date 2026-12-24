import { ChevronLeft } from "lucide-react";
import { Button } from "@/components/ui/button";

/**
 * Apple-style back button shared by the task-review list and detail pages:
 * chevron.left + label, system-blue text on a translucent pill, with hover,
 * press (Button base scale) and keyboard focus feedback.
 */
export function TaskReviewBackButton({ onBack }: { onBack: () => void }) {
  return (
    <Button
      variant="plain"
      size="sm"
      type="button"
      onClick={onBack}
      aria-label="返回上一页"
      className="mb-5 inline-flex h-9 items-center gap-0.5 rounded-full border border-chat-border bg-chat-surface/65 pl-2 pr-3 text-ui-caption font-normal text-chat-accent shadow-xs transition hover:bg-chat-surface active:opacity-70"
    >
      <ChevronLeft className="size-4" aria-hidden="true" />
      返回
    </Button>
  );
}
