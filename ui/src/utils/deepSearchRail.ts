import type {
  DeepSearchActivityModel,
  DeepSearchCardItem,
} from "@/types/deepSearch";

export function usableDeepSearchSources(sources: DeepSearchCardItem[]) {
  return sources.filter((source) => source.url?.trim() || source.name?.trim());
}

export function activityHasData(activity?: DeepSearchActivityModel): boolean {
  if (!activity) {
    return false;
  }
  return Boolean(
    activity.query?.trim() ||
      activity.queries?.length ||
      activity.reportState ||
      activity.chapters?.some(
        (chapter) =>
          chapter.title?.trim() ||
          chapter.iterations?.length ||
          chapter.hasSummary
      )
  );
}

/** 右栏有没有东西可看：无来源且无活动数据时宿主保持原布局零变化。 */
export function hasDeepSearchRailData(
  sources: DeepSearchCardItem[],
  activity?: DeepSearchActivityModel
): boolean {
  return usableDeepSearchSources(sources).length > 0 || activityHasData(activity);
}
