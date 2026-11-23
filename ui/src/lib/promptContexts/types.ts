/**
 * 上下文尾块不参与正文配额，因此单独设一个总字符预算，防止无限堆叠把请求体撑爆。
 * 超过预算时由 `useComposerPromptContexts` 拒绝继续追加（而不是静默截断尾块）。
 */
export const MAX_PROMPT_CONTEXT_TOTAL_CHARS = 24_000;
export const MAX_PROMPT_CONTEXT_COUNT = 24;
