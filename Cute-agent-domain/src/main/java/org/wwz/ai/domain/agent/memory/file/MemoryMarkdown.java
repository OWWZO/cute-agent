package org.wwz.ai.domain.agent.memory.file;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 记忆 Markdown 解析（spec 034 第 4 批投影规则，纯函数可单测）：
 * <ul>
 *   <li>切块：按标题分节，一节一块（无标题整文件一块）；chunk_id 由标题路径派生，
 *       只重建 content_hash 变化的段。</li>
 *   <li>claim 抽取：列表条目级与段落级。条目带 {@code **主题**: 值} 标签时
 *       subject_key = 路径#标题/主题——纠正时保留同一主题改值，新条目取代旧
 *       active；无标签条目 subject 由路径+标题+正文前缀哈希派生（改字即新结论，
 *       旧条目随投影消失退场）。显式 {@code subject: xxx} 标记优先。</li>
 *   <li>{@code valid_until: YYYY-MM-DD} 标记解析为有效期并从结论中剥离。</li>
 *   <li>核心层超限下沉：保留标题与每节首段/指针，细节段落移出。</li>
 * </ul>
 */
public final class MemoryMarkdown {

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.*\\S)\\s*$");
    private static final Pattern LIST_ITEM = Pattern.compile("^\\s*(?:[-*+]|\\d+[.)])\\s+(.*\\S)\\s*$");
    private static final Pattern LABEL = Pattern.compile("^\\*\\*([^*]{1,80})\\*\\*\\s*[:：]\\s*(.*)$");
    private static final Pattern SUBJECT_MARK = Pattern.compile("(?i)\\bsubject\\s*[:=]\\s*([A-Za-z0-9_\\-/\\u4e00-\\u9fff]+)");
    private static final Pattern VALID_UNTIL = Pattern.compile("(?i)\\bvalid_until\\s*[:=]\\s*(\\d{4}-\\d{2}-\\d{2})");
    private static final Pattern KIND_MARK = Pattern.compile("(?i)\\bkind\\s*[:=]\\s*(preference|decision|fact|commitment|correction)");
    private static final Pattern QUOTE_MARK = Pattern.compile("(?i)\\bquote\\s*[:=]\\s*(?:\"([^\"]{1,1000})\"|“([^”]{1,1000})”)");
    private static final Pattern SPEAKER_MARK = Pattern.compile("(?i)\\bspeaker\\s*[:=]\\s*([A-Za-z_]+)");
    private static final Pattern SUPERSEDES_MARK = Pattern.compile("(?i)\\bsupersedes\\s*[:=]\\s*([A-Za-z0-9_#\\-/\\u4e00-\\u9fff]+)");

    private MemoryMarkdown() {
    }

    public record Chunk(String chunkId, String title, String body,
                        int lineStart, int lineEnd, String contentHash) {
    }

    public record Claim(String subjectKey, String text, String kind,
                        LocalDateTime validUntil, int line, String contentHash,
                        String quote, String speaker, String supersedesRef) {
    }

    public record Parsed(List<Chunk> chunks, List<Claim> claims) {
    }

    public record SinkResult(String core, String sunk) {
    }

    public static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static Parsed parse(String path, String content) {
        String text = content == null ? "" : content.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = text.split("\n", -1);
        List<Chunk> chunks = new ArrayList<>();
        List<Claim> claims = new ArrayList<>();

        List<String> headingStack = new ArrayList<>();
        String currentTitle = "";
        int chunkStart = 1;
        StringBuilder chunkBody = new StringBuilder();
        StringBuilder paragraph = new StringBuilder();
        int paragraphLine = 1;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int lineNo = i + 1;
            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                flushParagraph(path, headingStack, paragraph, paragraphLine, claims);
                paragraph.setLength(0);
                flushChunk(chunks, currentTitle, chunkBody, chunkStart, lineNo - 1);
                int level = heading.group(1).length();
                while (headingStack.size() >= level) {
                    headingStack.remove(headingStack.size() - 1);
                }
                while (headingStack.size() < level - 1) {
                    headingStack.add("");
                }
                headingStack.add(heading.group(2).trim());
                currentTitle = String.join(" / ", headingStack.stream()
                        .filter(s -> !s.isBlank()).toList());
                chunkStart = lineNo;
                chunkBody.setLength(0);
                chunkBody.append(line).append('\n');
                continue;
            }
            chunkBody.append(line).append('\n');
            Matcher item = LIST_ITEM.matcher(line);
            if (item.matches()) {
                flushParagraph(path, headingStack, paragraph, paragraphLine, claims);
                paragraph.setLength(0);
                addClaim(path, headingStack, item.group(1).trim(), lineNo, claims);
            } else if (line.isBlank()) {
                flushParagraph(path, headingStack, paragraph, paragraphLine, claims);
                paragraph.setLength(0);
            } else if (!line.trim().startsWith("<!--")) {
                if (paragraph.isEmpty()) {
                    paragraphLine = lineNo;
                } else {
                    paragraph.append(' ');
                }
                paragraph.append(line.trim());
            }
        }
        flushParagraph(path, headingStack, paragraph, paragraphLine, claims);
        flushChunk(chunks, currentTitle, chunkBody, chunkStart, lines.length);
        return new Parsed(List.copyOf(chunks), List.copyOf(claims));
    }

    private static void flushChunk(List<Chunk> chunks, String title, StringBuilder body,
                                   int lineStart, int lineEnd) {
        String text = body.toString().strip();
        if (text.isBlank()) {
            return;
        }
        String chunkId = title.isBlank() ? "root" : slug(title);
        // 同名标题重复出现时以行号消歧，避免唯一键冲突吞段
        String base = chunkId;
        int n = 2;
        java.util.Set<String> usedIds = new java.util.HashSet<>();
        for (Chunk c : chunks) { usedIds.add(c.chunkId()); }
        while (usedIds.contains(chunkId)) {
            chunkId = base + "-" + n++;
        }
        chunks.add(new Chunk(chunkId, title.isBlank() ? null : title, text,
                lineStart, Math.max(lineStart, lineEnd), sha256(text)));
    }

    private static void flushParagraph(String path, List<String> headingStack,
                                       StringBuilder paragraph, int line,
                                       List<Claim> claims) {
        String text = paragraph.toString().trim();
        // 无标题的导语段落不抽 claim（多为说明文字）；标题下段落才算结论
        if (text.isBlank() || headingStack.stream().allMatch(String::isBlank)) {
            return;
        }
        addClaim(path, headingStack, text, line, claims);
    }

    private static void addClaim(String path, List<String> headingStack, String raw,
                                 int line, List<Claim> claims) {
        String text = raw.trim();
        if (text.isBlank() || text.startsWith("<!--")) {
            return;
        }
        LocalDateTime validUntil = null;
        Matcher vu = VALID_UNTIL.matcher(text);
        if (vu.find()) {
            try {
                validUntil = LocalDate.parse(vu.group(1)).plusDays(1).atStartOfDay();
            } catch (Exception ignored) {
                // 日期写坏不阻断投影，按无有效期处理
            }
            text = VALID_UNTIL.matcher(text).replaceAll("").trim();
        }
        String kind = "fact";
        Matcher km = KIND_MARK.matcher(text);
        if (km.find()) {
            kind = km.group(1).toLowerCase(Locale.ROOT);
            text = KIND_MARK.matcher(text).replaceAll("").trim();
        }
        String quote = null;
        Matcher qm = QUOTE_MARK.matcher(text);
        if (qm.find()) {
            quote = qm.group(1) != null ? qm.group(1).trim() : qm.group(2).trim();
            text = QUOTE_MARK.matcher(text).replaceAll("").trim();
        }
        String speaker = null;
        Matcher spm = SPEAKER_MARK.matcher(text);
        if (spm.find()) {
            speaker = spm.group(1).toLowerCase(Locale.ROOT);
            text = SPEAKER_MARK.matcher(text).replaceAll("").trim();
        }
        String supersedesRef = null;
        Matcher supm = SUPERSEDES_MARK.matcher(text);
        if (supm.find()) {
            supersedesRef = supm.group(1).trim();
            text = SUPERSEDES_MARK.matcher(text).replaceAll("").trim();
        }
        String headingPath = String.join("/", headingStack.stream()
                .filter(s -> !s.isBlank()).map(MemoryMarkdown::slug).toList());
        String subject;
        Matcher sm = SUBJECT_MARK.matcher(text);
        Matcher label = LABEL.matcher(text);
        if (sm.find()) {
            subject = path + "#" + sm.group(1);
            text = SUBJECT_MARK.matcher(text).replaceAll("").trim();
        } else if (label.matches()) {
            subject = path + "#" + headingPath + "/" + slug(label.group(1).trim());
            // 蒸馏条目 **用户**/**结论** 标签即说话者；其值即原话/结论原文，
            // 未显式标注 quote/speaker 时据此真填，不硬编码 user。
            String labelName = label.group(1).trim();
            if (speaker == null && ("用户".equals(labelName) || "user".equalsIgnoreCase(labelName))) {
                speaker = "user";
            } else if (speaker == null && ("结论".equals(labelName) || "助手".equals(labelName)
                    || "assistant".equalsIgnoreCase(labelName))) {
                speaker = "assistant";
            }
            if (quote == null && speaker != null) {
                quote = label.group(2).trim();
            }
        } else {
            String prefix = text.length() > 40 ? text.substring(0, 40) : text;
            subject = path + "#" + headingPath + "/" + sha256(prefix).substring(0, 12);
        }
        text = text.replaceAll("\\s+", " ").trim();
        if (text.isBlank()) {
            return;
        }
        claims.add(new Claim(subject, text, kind, validUntil, line,
                sha256(subject + "|" + text), quote, speaker, supersedesRef));
    }

    static String slug(String text) {
        String s = text.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\u4e00-\\u9fff]+", "-")
                .replaceAll("^-+|-+$", "");
        return s.isBlank() ? "section" : s;
    }

    /**
     * 核心层超限下沉：逐节保留标题与前 {@code keepLinesPerSection} 行要点，
     * 其余移入 sunk（调用方写入 memory/topics 并在核心留指针）。
     * 未超限返回原样、sunk 为空。
     */
    public static SinkResult sinkCore(String content, int limit, String sunkPointerPath) {
        String text = content == null ? "" : content;
        if (text.length() <= limit) {
            return new SinkResult(text, "");
        }
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        StringBuilder core = new StringBuilder();
        StringBuilder sunk = new StringBuilder();
        int keptInSection = 0;
        boolean inSection = false;
        for (String line : lines) {
            if (HEADING.matcher(line).matches()) {
                inSection = true;
                keptInSection = 0;
                core.append(line).append('\n');
                sunk.append(line).append('\n');
                continue;
            }
            if (!inSection || line.isBlank()) {
                core.append(line).append('\n');
                continue;
            }
            if (keptInSection < 6) {
                core.append(line).append('\n');
                keptInSection++;
            } else {
                sunk.append(line).append('\n');
            }
        }
        String pointer = "\n> 细节已下沉至 `" + sunkPointerPath + "`（核心层 "
                + limit + " 字符上限），需要时用 memory_search / memory_get 读取。\n";
        String coreText = core.toString().strip() + "\n" + pointer;
        // 仍超限则硬截断到上限内并保留指针（指针在尾部，不截掉）
        if (coreText.length() > limit) {
            int keep = Math.max(0, limit - pointer.length() - 1);
            coreText = coreText.substring(0, keep).strip() + "\n" + pointer;
        }
        return new SinkResult(coreText, sunk.toString().strip() + "\n");
    }

    /**
     * forget 文件段清理：删除包含任一关键词的列表条目与段落行，
     * 标题与无关行保留。返回清理后文本；无命中返回原文。
     */
    public static String removeMatchingLines(String content, List<String> terms) {
        if (content == null || terms == null || terms.isEmpty()) {
            return content == null ? "" : content;
        }
        List<String> lowered = terms.stream()
                .filter(t -> t != null && !t.isBlank())
                .map(t -> t.toLowerCase(Locale.ROOT)).toList();
        if (lowered.isEmpty()) {
            return content;
        }
        StringBuilder out = new StringBuilder();
        for (String line : content.replace("\r\n", "\n").split("\n", -1)) {
            String low = line.toLowerCase(Locale.ROOT);
            boolean hit = !HEADING.matcher(line).matches()
                    && lowered.stream().anyMatch(low::contains);
            if (!hit) {
                out.append(line).append('\n');
            }
        }
        return out.toString();
    }
}
