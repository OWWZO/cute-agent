import type { CollaborationMode } from "@/utils/agentMode";

export function shouldShowPlanToggle({
  showBtn,
  collaborationMode,
}: {
  showBtn: boolean;
  collaborationMode: CollaborationMode;
}) {
  return !showBtn && collaborationMode === "cluster";
}
