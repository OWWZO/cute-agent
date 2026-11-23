import type { CollaborationMode } from "@/utils/agentMode";

export function shouldShowPlanToggle({
  showBtn,
  isDataAgent,
  collaborationMode,
}: {
  showBtn: boolean;
  isDataAgent: boolean;
  collaborationMode: CollaborationMode;
}) {
  return !showBtn && !isDataAgent && collaborationMode === "cluster";
}
