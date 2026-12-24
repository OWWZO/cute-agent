import type { CuteUiRepairBlock } from '@/services/cuteUiRepair';

export interface RepairApplyFailure {
  index: number;
  reason: 'not_found' | 'not_unique';
}

export interface RepairApplyResult {
  source: string;
  failures: RepairApplyFailure[];
}

/** 依次应用后端返回的最小补丁；任何一块不唯一时整块作废并反馈。 */
export function applyCuteUiRepair(
  source: string,
  blocks: CuteUiRepairBlock[],
): RepairApplyResult {
  let result = source;
  const failures: RepairApplyFailure[] = [];
  for (let index = 0; index < blocks.length; index++) {
    const search = blocks[index].searchText;
    if (!search) {
      failures.push({ index, reason: 'not_found' });
      continue;
    }
    const first = result.indexOf(search);
    if (first < 0) {
      failures.push({ index, reason: 'not_found' });
      continue;
    }
    if (result.indexOf(search, first + search.length) >= 0) {
      failures.push({ index, reason: 'not_unique' });
      continue;
    }
    result = result.slice(0, first) + blocks[index].replaceText + result.slice(first + search.length);
  }
  return { source: result, failures };
}
