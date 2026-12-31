package org.wwz.ai.domain.agent.memory.ltm;

/**
 * 长期记忆写入规范的唯一文本源（spec 034 第 4 批：Markdown 文件层为源）。
 * 记忆写入经通用文本文件工具（workspace_read/write/edit）读写 Home 记忆目录，
 * 不再有专用 memory 读写工具，检索走 memory_search。
 */
public final class LtmPromptGuidance {

    public static final String LAYOUT =
            "Memory files (your Home): MEMORY.md = core layer (identity, preferences, rules, "
                    + "key conclusions; 40000 char cap, overflow detail sinks to topic files with a pointer); "
                    + "memory/topics/*.md = topic detail; memory/people/*.md and memory/groups/*.md = "
                    + "people/group pages; memory/YYYY-MM-DD.md = daily distillation notes. "
                    + "Side chats keep isolated memory under memory/side-chats/<chatId>/.";

    public static final String WHEN =
            "Write immediately, before replying, when the user says remember/corrects/decides, "
                    + "or a task produces a durable result. Corrections supersede, never overwrite history: "
                    + "append the new conclusion with a trailing "
                    + "<!-- claim kind=correction subject=<key> supersedes=<old content_hash> --> comment "
                    + "(hash from memory_search/memory_explain). Time-boxed facts carry valid_until=YYYY-MM-DD "
                    + "in the same comment. Quote the user's words when available.";

    public static final String PRIORITY =
            "Priority: user preferences & corrections > environment facts > procedures. "
                    + "The best memory stops the user repeating themselves / re-steering you.";

    public static final String SKIP =
            "SKIP: trivial/obvious info; easily re-discovered facts; raw data dumps; task progress; "
                    + "session outcomes; completed-work logs; temporary TODO; PR/issue numbers; commit SHAs; "
                    + "tool流水账; unresolved failures; full how-to procedures (skills/SOP). "
                    + "Use memory_search for past-turn details. "
                    + "If a fact will be stale in 7 days, it does not belong in memory.";

    public static final String STYLE =
            "Write declarative facts, not self-instructions. "
                    + "One conclusion per bullet line under a clear heading.";

    public static final String MEMORY_GUIDANCE =
            "You have persistent memory across sessions, stored as Markdown files you can read and edit. "
                    + "Core memory (MEMORY.md) is injected every turn — keep it compact and high-signal.\n"
                    + LAYOUT + "\n" + WHEN + "\n" + PRIORITY + "\n" + SKIP + "\n"
                    + STYLE + " Procedures and workflows belong in skills/SOP, not memory.";

    public static final String MEMORY_SEARCH_GUIDANCE =
            "When the user references something from a past conversation or you suspect "
                    + "relevant cross-session context exists, use memory_search (distilled conclusions "
                    + "first, original user/final-assistant text after) before asking them to repeat "
                    + "themselves. Use memory_explain for provenance, chat_read_messages for original "
                    + "message context, and ledger_sql only for execution traces. "
                    + "To forget, call forget_plan, show the plan, and forget_confirm only after "
                    + "the user explicitly confirms.";


    public static final String FORK_RUNTIME_TOOL_NOTE_MEMORY =
            "You may only call workspace_read/workspace_write/workspace_edit on memory files "
                    + "(MEMORY.md, memory/**.md). Other tools remain listed for request parity "
                    + "but will be denied at runtime — do not attempt them.";

    public static final String FORK_RUNTIME_TOOL_NOTE_CURATOR =
            "You may only call curator tools that succeed at runtime: workspace_* (memory files "
                    + "and skills/), memory_search, memory_get, skill_view, skills_search, and "
                    + "exec_command/write_stdin (Skill Creator / skill scripts). "
                    + "Other tools remain listed for request parity but will be denied — do not attempt them.";

    public static final String REVIEW_SKILL_GUIDANCE =
            "Also update the skill library when warranted. Reusable workflows belong in skills, not memory. "
                    + "Inspect with skill_view / skills_search / workspace_list|glob|grep|read under skills/; "
                    + "create or patch via workspace_write|edit on skills/<name>/SKILL.md. "
                    + "Skill names must be class-level. Do NOT put task progress into skills.";

    public static final String REVIEW_DIRECTIVE =
            "Review the conversation above and improve durable memory and/or skills if appropriate.\n\n"
                    + "Memory focus:\n"
                    + "1. User persona, desires, preferences, personal details -> MEMORY.md core layer\n"
                    + "2. Behavioral / work-style expectations -> MEMORY.md core layer\n"
                    + "3. Stable environment/project conventions -> memory/topics/*.md\n"
                    + LAYOUT + "\n" + WHEN + "\n" + PRIORITY + "\n" + STYLE + "\n" + SKIP + "\n\n"
                    + REVIEW_SKILL_GUIDANCE + "\n\n" + FORK_RUNTIME_TOOL_NOTE_CURATOR + "\n"
                    + "If something stands out, save it by editing the memory files (and/or skills). "
                    + "If nothing new is worth saving, say 'Nothing to save.' and stop without tool calls.";

    public static final String FLUSH_DIRECTIVE =
            "The conversation window above is about to be compacted. "
                    + "Save durable memories NOW by editing memory files before they are lost.\n\n"
                    + "1. User persona / preferences / personal details -> MEMORY.md\n"
                    + "2. Behavioral or work-style expectations -> MEMORY.md\n"
                    + "3. Stable environment/project conventions -> memory/topics/*.md\n"
                    + LAYOUT + "\n" + WHEN + "\n" + PRIORITY + "\n" + STYLE + "\n" + SKIP + "\n\n"
                    + FORK_RUNTIME_TOOL_NOTE_MEMORY + "\n"
                    + "If nothing durable is missing from memory, call nothing and finish.";

    public static final String FLUSH_INLINE_NUDGE =
            "Context is about to be compacted. If any durable user preferences, identity facts, "
                    + "or environment conventions are not yet saved, edit MEMORY.md / memory/topics/*.md "
                    + "now before they are lost. " + PRIORITY + " " + SKIP;

    public static final String POST_COMPACT_REMINDER =
            "Older turns were compacted into a shorter working memory. "
                    + "You remain the task assistant — do NOT emit analysis/summary XML markup "
                    + "and do NOT re-run conversation summarization. "
                    + "Edit memory files for durable facts; use memory_search for past conversation. "
                    + SKIP;

    private LtmPromptGuidance() {
    }

    public static String forLoadedTools(boolean memoryToolsPresent, boolean memorySearchPresent) {
        if (!memoryToolsPresent && !memorySearchPresent) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (memoryToolsPresent) {
            sb.append(MEMORY_GUIDANCE);
        }
        if (memorySearchPresent) {
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(MEMORY_SEARCH_GUIDANCE);
        }
        return sb.toString();
    }

    public static String forkSystemPrompt(String parentSystemPrompt) {
        if (parentSystemPrompt == null || parentSystemPrompt.isBlank()) {
            return null;
        }
        return parentSystemPrompt;
    }
}
