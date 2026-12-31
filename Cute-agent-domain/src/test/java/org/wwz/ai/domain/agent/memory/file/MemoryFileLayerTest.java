package org.wwz.ai.domain.agent.memory.file;

import org.junit.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * spec 034 第 4 批 T049：文件层解析/纠正取代/过期/forget/路径穿越。
 * 投影落库语义（同 subject supersede、消失退场）由解析层 subject_key
 * 稳定性保证，此处钉死解析契约。
 */
public class MemoryFileLayerTest {

    @Test
    public void correctionKeepsSubjectKeySoOldClaimSupersedes() {
        MemoryMarkdown.Parsed before = MemoryMarkdown.parse("MEMORY.md",
                "# 长期记忆\n\n## 偏好\n\n- **回复风格**: 用户喜欢长篇大论\n");
        MemoryMarkdown.Parsed after = MemoryMarkdown.parse("MEMORY.md",
                "# 长期记忆\n\n## 偏好\n\n- **回复风格**: 用户喜欢简洁回复\n");
        assertEquals(1, before.claims().size());
        assertEquals(1, after.claims().size());
        // 同 subject、不同 hash：投影器据此把旧 active 标 superseded，旧说法零命中
        assertEquals(before.claims().get(0).subjectKey(),
                after.claims().get(0).subjectKey());
        assertNotEquals(before.claims().get(0).contentHash(),
                after.claims().get(0).contentHash());
    }

    @Test
    public void validUntilParsedAndStripped() {
        MemoryMarkdown.Parsed parsed = MemoryMarkdown.parse("memory/topics/x.md",
                "## 临时\n\n- **考试**: 编译原理 12 月 31 日 valid_until: 2026-12-31\n");
        assertEquals(1, parsed.claims().size());
        assertEquals(LocalDateTime.of(2027, 1, 1, 0, 0),
                parsed.claims().get(0).validUntil());
        assertFalse(parsed.claims().get(0).text().contains("valid_until"));
    }

    @Test
    public void chunksSplitByHeadingWithStableIds() {
        MemoryMarkdown.Parsed parsed = MemoryMarkdown.parse("MEMORY.md",
                "# 核心\n\n## 身份\n\n- **角色**: 学生\n\n## 偏好\n\n- **风格**: 简洁\n");
        assertEquals(3, parsed.chunks().size());
        assertEquals(2, parsed.claims().size());
        MemoryMarkdown.Parsed again = MemoryMarkdown.parse("MEMORY.md",
                "# 核心\n\n## 身份\n\n- **角色**: 学生\n\n## 偏好\n\n- **风格**: 简洁\n");
        assertEquals(parsed.chunks().get(1).contentHash(),
                again.chunks().get(1).contentHash());
    }

    @Test
    public void coreSinkKeepsPointerAndRespectsLimit() {
        StringBuilder big = new StringBuilder("# 核心\n\n## 细节\n\n");
        for (int i = 0; i < 600; i++) {
            big.append("- **条目").append(i).append("**: ")
                    .append("很长的细节内容".repeat(20)).append("\n");
        }
        MemoryMarkdown.SinkResult result = MemoryMarkdown.sinkCore(
                big.toString(), MemoryPaths.CORE_CHAR_LIMIT,
                "memory/topics/core-overflow-2027-01-01.md");
        assertTrue(result.core().length() <= MemoryPaths.CORE_CHAR_LIMIT);
        assertTrue(result.core().contains("core-overflow"));
        assertFalse(result.sunk().isBlank());
    }

    @Test
    public void forgetRemovesMatchingLinesOnly() {
        String content = "# 核心\n\n## 身份\n\n- **学校**: 集美大学\n- **专业**: 软件工程\n";
        String cleaned = MemoryMarkdown.removeMatchingLines(content, List.of("集美大学"));
        assertFalse(cleaned.contains("集美大学"));
        assertTrue(cleaned.contains("软件工程"));
        assertTrue(cleaned.contains("## 身份"));
    }

    @Test
    public void pathWhitelistRejectsTraversal() {
        assertEquals("MEMORY.md", MemoryPaths.normalize("MEMORY.md"));
        assertEquals("memory/topics/a.md", MemoryPaths.normalize("memory/topics/a.md"));
        assertEquals("memory/people/b.md", MemoryPaths.normalize("memory/people/b.md"));
        assertEquals("memory/2027-01-01.md", MemoryPaths.normalize("memory/2027-01-01.md"));
        assertNull(MemoryPaths.normalize("../MEMORY.md"));
        assertNull(MemoryPaths.normalize("memory/../../etc/passwd.md"));
        assertNull(MemoryPaths.normalize("/etc/passwd.md"));
        assertNull(MemoryPaths.normalize("C:\\MEMORY.md"));
        assertNull(MemoryPaths.normalize("workspace/secret.md"));
        assertNull(MemoryPaths.normalize("memory/topics/a.txt"));
        assertNull(MemoryPaths.normalize("memory/secret/a.md"));
        assertNull(MemoryPaths.normalize(""));
        assertNull(MemoryPaths.normalize(null));
    }
}
