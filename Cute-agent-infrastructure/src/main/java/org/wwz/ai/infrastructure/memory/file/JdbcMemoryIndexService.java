package org.wwz.ai.infrastructure.memory.file;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.memory.file.LedgerSqlValidator;
import org.wwz.ai.domain.agent.memory.file.MemoryIndexPort;
import org.wwz.ai.domain.agent.memory.file.MemoryMarkdown;
import org.wwz.ai.domain.agent.memory.file.MemoryPaths;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * spec 034 第 4 批记忆文件层 + 索引实现。
 * <p>文件层为真相源：MEMORY.md / memory/** 经 HomeFileClient 读写；
 * claims / entries / runtime_search_documents 为可重建投影，
 * content_hash 幂等。写入发 runtime_events + runtime_outbox
 * （projection_kind=memory_file），投影同步执行保证写后即可搜；
 * 手动改文件靠 reconcile 定时对账（内容哈希 diff）重建变化段，
 * 对账不上（解析为空但文件非空）标 pending_review 不删用户内容。</p>
 * <p>搜索走 ngram 全文 MATCH（memory_claims.claim_text /
 * memory_entries.body_text / runtime_search_documents.search_text 均有
 * FULLTEXT ngram 索引，布尔模式多词 OR）；回退口径明确：任一词少于
 * 2 字符（ngram token 下限）或 MATCH 零命中（标点词被分词丢弃）时
 * 回退转义后的 LIKE 子串匹配，通配符 % _ \ 一律转义不作通配。
 * minScore 映射命中词比例。侧聊天（memory/side-chats/** 与 side 会话
 * 原文）与主记忆隔离：search/explain/forget 不跨界。</p>
 */
@Slf4j
@Service
public class JdbcMemoryIndexService implements MemoryIndexPort {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(api[_-]?key|password|secret|token|authorization)([\"'\\s:=]+)([^\\s\"',}]+)");

    private final JdbcTemplate jdbc;
    private final ObjectProvider<HomeFileClient> homeFileClientProvider;

    public JdbcMemoryIndexService(JdbcTemplate jdbc,
                                  ObjectProvider<HomeFileClient> homeFileClientProvider) {
        this.jdbc = jdbc;
        this.homeFileClientProvider = homeFileClientProvider;
    }

    // ------------------------------------------------------------ 文件层

    private HomeFileClient home() {
        return homeFileClientProvider == null ? null : homeFileClientProvider.getIfAvailable();
    }

    private String readFile(String owner, String path) {
        HomeFileClient client = home();
        if (client == null || !client.isAvailable()) {
            return null;
        }
        try {
            HomeFileClient.HomeRead read = client.read(owner, path, "",
                    HomeFileClient.ReadOptions.bytes(0, 4L * 1024 * 1024));
            return read != null && read.exists() ? read.content() : null;
        } catch (RuntimeException e) {
            log.debug("memory read failed owner={} path={}: {}", owner, path, e.toString());
            return null;
        }
    }

    private boolean writeFileRaw(String owner, String path, String content, String sessionId) {
        HomeFileClient client = home();
        if (client == null || !client.isAvailable()) {
            return false;
        }
        try {
            client.write(owner, path, "", new HomeFileClient.WriteOptions(
                    content, null, UUID.randomUUID().toString(), sessionId));
            return true;
        } catch (RuntimeException e) {
            log.warn("memory write failed owner={} path={}: {}", owner, path, e.toString());
            return false;
        }
    }

    @Override
    public String readCore(String ownerUserId) {
        if (ownerUserId == null || ownerUserId.isBlank()) {
            return "";
        }
        try {
            ensureMaterialized(ownerUserId);
            String core = readFile(ownerUserId, MemoryPaths.CORE_PATH);
            if (core == null || core.isBlank()) {
                return "";
            }
            if (core.length() > MemoryPaths.CORE_CHAR_LIMIT) {
                core = sinkCore(ownerUserId, core);
            }
            return core.strip();
        } catch (RuntimeException e) {
            log.warn("memory readCore failed owner={}: {}", ownerUserId, e.toString());
            return "";
        }
    }

    /** 超限下沉：细节写 memory/topics/core-overflow-<date>.md，核心留指针并重新投影。 */
    private String sinkCore(String owner, String core) {
        String sunkPath = MemoryPaths.TOPICS_DIR + "/core-overflow-"
                + LocalDate.now(ZONE) + ".md";
        MemoryMarkdown.SinkResult result = MemoryMarkdown.sinkCore(
                core, MemoryPaths.CORE_CHAR_LIMIT, sunkPath);
        if (!result.sunk().isBlank()) {
            String existing = readFile(owner, sunkPath);
            String merged = (existing == null || existing.isBlank()
                    ? "# 核心层下沉细节\n\n" : existing + "\n") + result.sunk();
            writeFileRaw(owner, sunkPath, merged, null);
            // 投影必须与文件全文一致：投合并后全文而非本次下沉片段，
            // 否则索引缺历史下沉段、行号与文件对不上。
            projectFile(owner, sunkPath, merged, "manual", null);
        }
        writeFileRaw(owner, MemoryPaths.CORE_PATH, result.core(), null);
        projectFile(owner, MemoryPaths.CORE_PATH, result.core(), "manual", null);
        return result.core();
    }

    @Override
    @Transactional
    public Map<String, Object> ensureMaterialized(String ownerUserId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("owner", ownerUserId);
        String markerKey = "materialized:" + ownerUserId;
        List<Map<String, Object>> marker = jdbc.queryForList(
                "SELECT metadata_key FROM memory_metadata WHERE metadata_key = ?", markerKey);
        if (!marker.isEmpty()) {
            result.put("materialized", false);
            result.put("reason", "already");
            return result;
        }
        List<Map<String, Object>> imported = jdbc.queryForList(
                "SELECT claim_id, tier, claim_text, source_path, first_seen_at "
                        + "FROM memory_claims WHERE owner_user_id = ? AND write_origin = 'import' "
                        + "AND status = 'active' ORDER BY first_seen_at, claim_id", ownerUserId);
        if (imported.isEmpty()) {
            result.put("materialized", false);
            result.put("reason", "no-imported-claims");
            return result;
        }
        // 已有 MEMORY.md 时不覆盖用户文件，只记标记避免反复尝试
        String existingCore = readFile(ownerUserId, MemoryPaths.CORE_PATH);
        int coreCount = 0;
        int detailCount = 0;
        if (existingCore == null || existingCore.isBlank()) {
            StringBuilder core = new StringBuilder("# 长期记忆\n\n## 核心\n\n");
            StringBuilder detail = new StringBuilder("# 导入的策展记忆\n\n## 细节\n\n");
            for (Map<String, Object> row : imported) {
                String line = "- " + String.valueOf(row.get("claim_text")).replace("\n", " ") + "\n";
                if ("core".equals(row.get("tier"))) {
                    core.append(line);
                    coreCount++;
                } else {
                    detail.append(line);
                    detailCount++;
                }
            }
            if (coreCount > 0) {
                writeFileRaw(ownerUserId, MemoryPaths.CORE_PATH, core.toString(), null);
                projectFile(ownerUserId, MemoryPaths.CORE_PATH, core.toString(), "import", null);
            }
            if (detailCount > 0) {
                writeFileRaw(ownerUserId, MemoryPaths.IMPORTED_CURATED_PATH, detail.toString(), null);
                projectFile(ownerUserId, MemoryPaths.IMPORTED_CURATED_PATH,
                        detail.toString(), "import", null);
            }
        }
        jdbc.update("INSERT INTO memory_metadata (metadata_key, owner_user_id, metadata_value_json, updated_at) "
                        + "VALUES (?, ?, ?, NOW(3)) ON DUPLICATE KEY UPDATE updated_at = NOW(3)",
                markerKey, ownerUserId,
                JSON.toJSONString(Map.of("core", coreCount, "detail", detailCount,
                        "at", LocalDateTime.now(ZONE).toString())));
        result.put("materialized", true);
        result.put("core_claims", coreCount);
        result.put("detail_claims", detailCount);
        return result;
    }

    // ------------------------------------------------------------ 投影

    @Override
    public void onMemoryFileWritten(String ownerUserId, String path,
                                    String sessionId, String origin) {
        String normalized = MemoryPaths.normalize(path);
        if (ownerUserId == null || normalized == null) {
            return;
        }
        String content = readFile(ownerUserId, normalized);
        if (content == null) {
            return;
        }
        if (MemoryPaths.isCorePath(normalized)
                && content.length() > MemoryPaths.CORE_CHAR_LIMIT) {
            sinkCore(ownerUserId, content);
            return;
        }
        long eventSeq = appendEvent(ownerUserId, "memory", "memory_file_written",
                sessionId, null, null,
                JSON.toJSONString(Map.of("path", normalized,
                        "origin", origin == null ? "inline" : origin,
                        "content_hash", MemoryMarkdown.sha256(content))));
        String outboxId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO runtime_outbox (outbox_id, owner_user_id, event_seq, "
                        + "projection_kind, state, attempt_count, payload, created_at) "
                        + "VALUES (?, ?, ?, 'memory_file', 'pending', 0, CAST(? AS JSON), NOW(3))",
                outboxId, ownerUserId, eventSeq > 0 ? eventSeq : null,
                JSON.toJSONString(Map.of("path", normalized,
                        "sessionId", sessionId == null ? "" : sessionId,
                        "origin", origin == null ? "inline" : origin)));
        try {
            projectFile(ownerUserId, normalized, content,
                    origin == null ? "inline" : origin, sessionId);
        } catch (RuntimeException e) {
            // 投影失败不回滚 outbox：留 pending + 退避，派生重试任务收口/死信。
            log.warn("memory file projection failed, outbox pending owner={} path={}",
                    ownerUserId, normalized, e);
            jdbc.update("UPDATE runtime_outbox SET attempt_count = 1, "
                    + "next_attempt_at = DATE_ADD(NOW(3), INTERVAL 1 MINUTE) "
                    + "WHERE outbox_id = ?", outboxId);
            return;
        }
        jdbc.update("UPDATE runtime_outbox SET state = 'delivered', delivered_at = NOW(3) "
                + "WHERE outbox_id = ?", outboxId);
        if (isPeopleOrGroupsPage(normalized)) {
            regenerateIndex(ownerUserId,
                    normalized.startsWith(MemoryPaths.PEOPLE_DIR + "/")
                            ? MemoryPaths.PEOPLE_DIR : MemoryPaths.GROUPS_DIR);
        }
    }

    private static boolean isPeopleOrGroupsPage(String path) {
        return (path.startsWith(MemoryPaths.PEOPLE_DIR + "/")
                || path.startsWith(MemoryPaths.GROUPS_DIR + "/"))
                && !path.endsWith("/INDEX.md");
    }

    private static boolean isGeneratedIndex(String path) {
        return (MemoryPaths.PEOPLE_DIR + "/INDEX.md").equals(path)
                || (MemoryPaths.GROUPS_DIR + "/INDEX.md").equals(path);
    }

    /**
     * people/groups INDEX.md 生成：目录下每页一行（标题 + 首行摘要），
     * 文件层真相、INDEX 只是目录。INDEX 本身不投影成 claim/entry，
     * 避免目录行污染搜索；旧投影若有则清掉。
     */
    void regenerateIndex(String owner, String dir) {
        HomeFileClient client = home();
        if (client == null || !client.isAvailable()) {
            return;
        }
        List<String> pages = new ArrayList<>();
        try {
            HomeFileClient.HomeGlob glob = client.glob(owner, dir + "/*.md", "", "", 500);
            if (glob != null && glob.filenames() != null) {
                for (String name : glob.filenames()) {
                    String normalized = MemoryPaths.normalize(name);
                    if (normalized != null && normalized.startsWith(dir + "/")
                            && !isGeneratedIndex(normalized)
                            && !pages.contains(normalized)) {
                        pages.add(normalized);
                    }
                }
            }
        } catch (RuntimeException e) {
            log.debug("memory index glob failed owner={} dir={}: {}", owner, dir, e.toString());
            return;
        }
        pages.sort(String::compareTo);
        StringBuilder index = new StringBuilder();
        index.append("# ").append(MemoryPaths.PEOPLE_DIR.equals(dir) ? "人物" : "群组")
                .append("索引\n\n<!-- 由系统按目录页生成，勿手改；改对应页后自动刷新 -->\n\n");
        for (String page : pages) {
            String content = readFile(owner, page);
            String title = page.substring(dir.length() + 1).replace(".md", "");
            String summary = "";
            if (content != null) {
                for (String line : content.replace("\r\n", "\n").split("\n")) {
                    String t = line.trim();
                    if (t.startsWith("# ")) {
                        title = t.substring(2).trim();
                    } else if (!t.isBlank() && !t.startsWith("#") && !t.startsWith("<!--")) {
                        summary = truncate(t.replaceAll("^[-*+]\\s+", ""), 120);
                        break;
                    }
                }
            }
            index.append("- [").append(title).append("](")
                    .append(page.substring(dir.length() + 1)).append(")");
            if (!summary.isBlank()) {
                index.append(" — ").append(summary);
            }
            index.append("\n");
        }
        writeFileRaw(owner, dir + "/INDEX.md", index.toString(), null);
        jdbc.update("DELETE FROM runtime_search_documents WHERE owner_user_id = ? "
                + "AND source_path = ?", owner, dir + "/INDEX.md");
        jdbc.update("DELETE FROM memory_entries WHERE owner_user_id = ? AND source_path = ?",
                owner, dir + "/INDEX.md");
        jdbc.update("UPDATE memory_claims SET status = 'deleted', updated_at = NOW(3) "
                + "WHERE owner_user_id = ? AND source_path = ? AND status = 'active'",
                owner, dir + "/INDEX.md");
    }

    /**
     * 投影单文件：切块 upsert entries/search，claim 抽取 upsert 并处理
     * 纠正取代（同 subject 新条目 supersede 旧 active）与消失退场
     * （文件里没了的 claim 标 deleted，entries/search 物理删）。
     */
    @Transactional
    public void projectFile(String owner, String path, String content,
                            String origin, String sessionId) {
        if (isGeneratedIndex(path)) {
            return;
        }
        MemoryMarkdown.Parsed parsed = MemoryMarkdown.parse(path, content);
        String tier = MemoryPaths.tierOf(path);
        LocalDateTime now = LocalDateTime.now(ZONE);

        if (parsed.chunks().isEmpty() && parsed.claims().isEmpty()
                && content != null && !content.isBlank()) {
            // 格式改坏对账不上：标待复核，不自动删改用户内容
            jdbc.update("UPDATE memory_claims SET status = 'pending_review', updated_at = NOW(3) "
                    + "WHERE owner_user_id = ? AND source_path = ? AND status = 'active'",
                    owner, path);
            return;
        }

        // entries + markdown_chunk search
        List<String> liveChunkIds = new ArrayList<>();
        for (MemoryMarkdown.Chunk chunk : parsed.chunks()) {
            liveChunkIds.add(chunk.chunkId());
            String entryId = deterministicId(owner + "|" + path + "|" + chunk.chunkId());
            String uri = "memory://" + path + "#" + chunk.chunkId();
            jdbc.update("INSERT INTO memory_entries (entry_id, owner_user_id, memory_uri, chunk_id, "
                            + "source_type, source_path, line_start, line_end, title_text, body_text, "
                            + "content_hash, privacy_class, status, updated_at) "
                            + "VALUES (?, ?, ?, ?, 'markdown', ?, ?, ?, ?, ?, ?, 'private', 'active', NOW(3)) "
                            + "ON DUPLICATE KEY UPDATE line_start = VALUES(line_start), "
                            + "line_end = VALUES(line_end), title_text = VALUES(title_text), "
                            + "body_text = VALUES(body_text), content_hash = VALUES(content_hash), "
                            + "status = 'active', updated_at = NOW(3)",
                    entryId, owner, uri, chunk.chunkId(), path, chunk.lineStart(),
                    chunk.lineEnd(), chunk.title(), chunk.body(), chunk.contentHash());
            upsertSearchDoc(owner, "markdown_chunk", entryId, sessionId, null, null,
                    "chunk", null, chunk.title(), chunk.body(), chunk.contentHash(),
                    path, chunk.lineStart(), chunk.lineEnd());
        }
        // 消失的切块：删 entries/attributes/search
        List<Map<String, Object>> staleEntries = jdbc.queryForList(
                "SELECT entry_id, chunk_id FROM memory_entries "
                        + "WHERE owner_user_id = ? AND source_path = ?", owner, path);
        for (Map<String, Object> stale : staleEntries) {
            if (!liveChunkIds.contains(String.valueOf(stale.get("chunk_id")))) {
                String entryId = String.valueOf(stale.get("entry_id"));
                jdbc.update("DELETE FROM memory_entries WHERE entry_id = ?", entryId);
                jdbc.update("DELETE FROM runtime_search_documents "
                        + "WHERE owner_type = 'markdown_chunk' AND owner_key = ?", entryId);
                jdbc.update("DELETE FROM memory_embeddings WHERE owner_user_id = ? AND entry_id = ?",
                        owner, entryId);
            }
        }

        // claims
        List<String> liveHashes = new ArrayList<>();
        for (MemoryMarkdown.Claim claim : parsed.claims()) {
            liveHashes.add(claim.contentHash());
            String claimId = deterministicId(owner + "|" + claim.contentHash());
            // 纠正取代：显式 supersedes: 标记真解析（claim_id / subject_key /
            // 本文件内主题名）优先；无标记时同 subject 旧 active 被取代。
            List<Map<String, Object>> olds = new ArrayList<>();
            if (claim.supersedesRef() != null) {
                String refId = resolveClaimRef(owner, path, claim.supersedesRef());
                if (refId != null && !refId.equals(claimId)) {
                    olds.add(Map.of("claim_id", refId));
                }
            }
            if (olds.isEmpty()) {
                olds = jdbc.queryForList(
                        "SELECT claim_id FROM memory_claims WHERE owner_user_id = ? "
                                + "AND subject_key = ? AND status = 'active' AND content_hash <> ?",
                        owner, claim.subjectKey(), claim.contentHash());
            }
            String supersedes = olds.isEmpty() ? null
                    : String.valueOf(olds.get(0).get("claim_id"));
            for (Map<String, Object> old : olds) {
                String oldId = String.valueOf(old.get("claim_id"));
                jdbc.update("UPDATE memory_claims SET status = 'superseded', updated_at = NOW(3) "
                        + "WHERE claim_id = ? AND owner_user_id = ?", oldId, owner);
                jdbc.update("DELETE FROM runtime_search_documents "
                        + "WHERE owner_type = 'memory_claim' AND owner_key = ?", oldId);
            }
            boolean expired = claim.validUntil() != null
                    && claim.validUntil().isBefore(now);
            jdbc.update("INSERT INTO memory_claims (claim_id, owner_user_id, tier, kind, "
                            + "subject_key, claim_text, quote_text, speaker, status, source_session_id, "
                            + "source_path, source_line, supersedes_claim_id, first_seen_at, "
                            + "last_reinforced_at, valid_until, content_hash, write_origin, "
                            + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                            + "NOW(3), NOW(3), ?, ?, ?, NOW(3), NOW(3)) "
                            + "ON DUPLICATE KEY UPDATE status = VALUES(status), "
                            + "quote_text = VALUES(quote_text), speaker = VALUES(speaker), "
                            + "supersedes_claim_id = COALESCE(VALUES(supersedes_claim_id), supersedes_claim_id), "
                            + "source_line = VALUES(source_line), tier = VALUES(tier), "
                            + "valid_until = VALUES(valid_until), "
                            + "last_reinforced_at = NOW(3), updated_at = NOW(3)",
                    claimId, owner, tier, claim.kind(), claim.subjectKey(), claim.text(),
                    claim.quote(), claim.speaker(),
                    expired ? "expired" : "active", sessionId, path, claim.line(),
                    supersedes,
                    claim.validUntil() == null ? null : Timestamp.valueOf(claim.validUntil()),
                    claim.contentHash(), origin == null ? "inline" : origin);
            if (expired) {
                jdbc.update("DELETE FROM runtime_search_documents "
                        + "WHERE owner_type = 'memory_claim' AND owner_key = ?", claimId);
            } else {
                upsertSearchDoc(owner, "memory_claim", claimId, sessionId, null, claimId,
                        "claim", claim.speaker(), null, claim.text(), claim.contentHash(),
                        path, claim.line(), claim.line());
            }
        }
        // 文件里消失的 claim 退场（导入 claim 物化后由文件投影接管，同样适用）
        List<Map<String, Object>> pathClaims = jdbc.queryForList(
                "SELECT claim_id, content_hash FROM memory_claims "
                        + "WHERE owner_user_id = ? AND source_path = ? AND status = 'active'",
                owner, path);
        for (Map<String, Object> row : pathClaims) {
            if (!liveHashes.contains(String.valueOf(row.get("content_hash")))) {
                String claimId = String.valueOf(row.get("claim_id"));
                jdbc.update("UPDATE memory_claims SET status = 'deleted', updated_at = NOW(3) "
                        + "WHERE claim_id = ?", claimId);
                jdbc.update("DELETE FROM runtime_search_documents "
                        + "WHERE owner_type = 'memory_claim' AND owner_key = ?", claimId);
            }
        }
        jdbc.update("INSERT INTO memory_metadata (metadata_key, owner_user_id, metadata_value_json, updated_at) "
                        + "VALUES (?, ?, ?, NOW(3)) ON DUPLICATE KEY UPDATE "
                        + "metadata_value_json = VALUES(metadata_value_json), updated_at = NOW(3)",
                "file_hash:" + owner + ":" + path, owner,
                JSON.toJSONString(Map.of("hash", MemoryMarkdown.sha256(
                        content == null ? "" : content), "at", now.toString())));
    }

    /** supersedes: 引用解析：claim_id 直查，其次 subject_key 全称/本文件主题名。 */
    private String resolveClaimRef(String owner, String path, String ref) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT claim_id FROM memory_claims WHERE owner_user_id = ? AND "
                        + "(claim_id = ? OR subject_key = ? OR subject_key = ?) "
                        + "ORDER BY status = 'active' DESC, last_reinforced_at DESC LIMIT 1",
                owner, ref, ref, path + "#" + ref);
        return rows.isEmpty() ? null : String.valueOf(rows.get(0).get("claim_id"));
    }

    @Override
    @Transactional
    public Map<String, Object> reconcile(String ownerUserId) {
        Map<String, Object> result = new LinkedHashMap<>();
        HomeFileClient client = home();
        if (client == null || !client.isAvailable()) {
            result.put("ok", false);
            result.put("message", "home file service unavailable");
            return result;
        }
        List<String> paths = new ArrayList<>();
        paths.add(MemoryPaths.CORE_PATH);
        try {
            HomeFileClient.HomeGlob glob = client.glob(ownerUserId,
                    "memory/**/*.md", "", "", 500);
            if (glob != null && glob.filenames() != null) {
                for (String name : glob.filenames()) {
                    String normalized = MemoryPaths.normalize(name);
                    if (normalized != null && !paths.contains(normalized)) {
                        paths.add(normalized);
                    }
                }
            }
        } catch (RuntimeException e) {
            log.debug("memory reconcile glob failed owner={}: {}", ownerUserId, e.toString());
        }
        int changed = 0;
        int vanished = 0;
        for (String path : paths) {
            String content = readFile(ownerUserId, path);
            if (content == null) {
                continue;
            }
            String hash = MemoryMarkdown.sha256(content);
            List<Map<String, Object>> meta = jdbc.queryForList(
                    "SELECT metadata_value_json FROM memory_metadata WHERE metadata_key = ?",
                    "file_hash:" + ownerUserId + ":" + path);
            String known = meta.isEmpty() ? null
                    : String.valueOf(JSON.parseObject(
                            String.valueOf(meta.get(0).get("metadata_value_json"))).get("hash"));
            if (!hash.equals(known)) {
                projectFile(ownerUserId, path, content, "manual", null);
                changed++;
            }
        }
        // 索引里有、文件已消失的路径：claims 退场、entries/search 清除
        List<Map<String, Object>> indexed = jdbc.queryForList(
                "SELECT DISTINCT source_path FROM memory_entries WHERE owner_user_id = ?",
                ownerUserId);
        for (Map<String, Object> row : indexed) {
            String path = String.valueOf(row.get("source_path"));
            if (!paths.contains(path) && readFile(ownerUserId, path) == null) {
                jdbc.update("UPDATE memory_claims SET status = 'deleted', updated_at = NOW(3) "
                        + "WHERE owner_user_id = ? AND source_path = ? AND status = 'active'",
                        ownerUserId, path);
                jdbc.update("DELETE FROM runtime_search_documents WHERE owner_user_id = ? "
                        + "AND source_path = ? AND owner_type IN ('memory_claim', 'markdown_chunk')",
                        ownerUserId, path);
                jdbc.update("DELETE FROM memory_entries WHERE owner_user_id = ? AND source_path = ?",
                        ownerUserId, path);
                vanished++;
            }
        }
        regenerateIndex(ownerUserId, MemoryPaths.PEOPLE_DIR);
        regenerateIndex(ownerUserId, MemoryPaths.GROUPS_DIR);
        result.put("ok", true);
        result.put("scanned", paths.size());
        result.put("changed", changed);
        result.put("vanished", vanished);
        return result;
    }

    // ------------------------------------------------------------ 搜索

    @Override
    public Map<String, Object> search(String ownerUserId, List<String> queries,
                                      int maxResults, double minScore) {
        expireClaims(ownerUserId);
        int limit = Math.max(1, Math.min(maxResults <= 0 ? 8 : maxResults, 50));
        List<Map<String, Object>> refined = new ArrayList<>();
        List<Map<String, Object>> raw = new ArrayList<>();
        for (String query : queries) {
            List<String> terms = terms(query);
            if (terms.isEmpty()) {
                continue;
            }
            refined.addAll(searchClaims(ownerUserId, query, terms, limit, minScore));
            refined.addAll(searchEntries(ownerUserId, query, terms, limit, minScore));
            raw.addAll(searchMessages(ownerUserId, query, terms, limit, minScore));
        }
        refined.sort((a, b) -> Double.compare(score(b), score(a)));
        raw.sort((a, b) -> Double.compare(score(b), score(a)));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("queries", queries);
        result.put("refined", refined.stream().limit(limit).toList());
        result.put("raw", raw.stream().limit(limit).toList());
        return result;
    }

    private void expireClaims(String owner) {
        jdbc.update("UPDATE memory_claims SET status = 'expired', updated_at = NOW(3) "
                + "WHERE owner_user_id = ? AND status = 'active' "
                + "AND valid_until IS NOT NULL AND valid_until < NOW(3)", owner);
        jdbc.update("DELETE d FROM runtime_search_documents d "
                + "JOIN memory_claims c ON c.claim_id = d.claim_id "
                + "WHERE d.owner_user_id = ? AND d.owner_type = 'memory_claim' "
                + "AND c.status <> 'active'", owner);
    }

    /** LIKE 通配符转义：% _ \ 按字面匹配（配合 ESCAPE '\\'）。 */
    static String escapeLike(String term) {
        return term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** ngram 可用条件：每词至少 2 字符（ngram token 下限）。 */
    static boolean ngramEligible(List<String> terms) {
        return !terms.isEmpty() && terms.stream()
                .allMatch(t -> t.codePointCount(0, t.length()) >= 2);
    }

    /** 布尔模式全文查询串：多词 OR，词内引号/反斜杠转义。 */
    static String booleanFulltextQuery(List<String> terms) {
        StringBuilder q = new StringBuilder();
        for (String term : terms) {
            if (q.length() > 0) {
                q.append(' ');
            }
            q.append('"').append(term.replace("\\", "\\\\").replace("\"", "\\\""))
                    .append('"');
        }
        return q.toString();
    }

    /**
     * 文本匹配条件：ngramEligible 时 MATCH AGAINST 布尔模式；
     * 否则转义 LIKE。MATCH 零命中回退由调用方以 likeOnly=true 重查。
     */
    private static String textMatch(String column, List<String> terms,
                                    boolean likeOnly, List<Object> params) {
        if (!likeOnly && ngramEligible(terms)) {
            params.add(booleanFulltextQuery(terms));
            return "MATCH(" + column + ") AGAINST (? IN BOOLEAN MODE)";
        }
        StringBuilder where = new StringBuilder("(");
        for (int i = 0; i < terms.size(); i++) {
            if (i > 0) {
                where.append(" OR ");
            }
            where.append(column).append(" LIKE ? ESCAPE ?");
            params.add("%" + escapeLike(terms.get(i)) + "%");
            params.add("\\");
        }
        return where.append(")").toString();
    }

    private List<Map<String, Object>> searchClaims(String owner, String query,
                                                   List<String> terms, int limit,
                                                   double minScore) {
        String base = "owner_user_id = ? AND status = 'active' "
                + "AND (valid_until IS NULL OR valid_until >= NOW(3)) "
                + "AND (source_path IS NULL OR source_path NOT LIKE 'memory/side-chats/%') AND ";
        List<Object> params = new ArrayList<>(List.of(owner));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT claim_id, tier, kind, subject_key, claim_text, status, source_path, "
                        + "source_line, first_seen_at, last_reinforced_at FROM memory_claims WHERE "
                        + base + textMatch("claim_text", terms, false, params)
                        + " ORDER BY last_reinforced_at DESC LIMIT " + (limit * 3),
                params.toArray());
        if (rows.isEmpty() && ngramEligible(terms)) {
            params = new ArrayList<>(List.of(owner));
            rows = jdbc.queryForList(
                    "SELECT claim_id, tier, kind, subject_key, claim_text, status, source_path, "
                            + "source_line, first_seen_at, last_reinforced_at FROM memory_claims WHERE "
                            + base + textMatch("claim_text", terms, true, params)
                            + " ORDER BY last_reinforced_at DESC LIMIT " + (limit * 3),
                    params.toArray());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            double score = matchScore(String.valueOf(row.get("claim_text")), terms);
            if (score < minScore) {
                continue;
            }
            Map<String, Object> hit = new LinkedHashMap<>();
            hit.put("layer", "refined");
            hit.put("type", "claim");
            hit.put("query", query);
            hit.put("claim_id", row.get("claim_id"));
            hit.put("tier", row.get("tier"));
            hit.put("kind", row.get("kind"));
            hit.put("subject_key", row.get("subject_key"));
            hit.put("text", row.get("claim_text"));
            hit.put("status", row.get("status"));
            hit.put("path", row.get("source_path"));
            hit.put("line", row.get("source_line"));
            hit.put("first_seen_at", stringify(row.get("first_seen_at")));
            hit.put("score", score);
            out.add(hit);
        }
        return out;
    }

    private List<Map<String, Object>> searchEntries(String owner, String query,
                                                    List<String> terms, int limit,
                                                    double minScore) {
        String base = "owner_user_id = ? AND status = 'active' "
                + "AND source_path NOT LIKE 'memory/side-chats/%' AND ";
        List<Object> params = new ArrayList<>(List.of(owner));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT entry_id, memory_uri, source_path, line_start, line_end, title_text, "
                        + "body_text FROM memory_entries WHERE "
                        + base + textMatch("body_text", terms, false, params)
                        + " ORDER BY updated_at DESC LIMIT " + (limit * 3),
                params.toArray());
        if (rows.isEmpty() && ngramEligible(terms)) {
            params = new ArrayList<>(List.of(owner));
            rows = jdbc.queryForList(
                    "SELECT entry_id, memory_uri, source_path, line_start, line_end, title_text, "
                            + "body_text FROM memory_entries WHERE "
                            + base + textMatch("body_text", terms, true, params)
                            + " ORDER BY updated_at DESC LIMIT " + (limit * 3),
                    params.toArray());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String body = String.valueOf(row.get("body_text"));
            double score = matchScore(body, terms);
            if (score < minScore) {
                continue;
            }
            Map<String, Object> hit = new LinkedHashMap<>();
            hit.put("layer", "refined");
            hit.put("type", "entry");
            hit.put("query", query);
            hit.put("entry_id", row.get("entry_id"));
            hit.put("memory_uri", row.get("memory_uri"));
            hit.put("path", row.get("source_path"));
            hit.put("line_start", row.get("line_start"));
            hit.put("line_end", row.get("line_end"));
            hit.put("title", row.get("title_text"));
            hit.put("snippet", snippet(body, terms));
            hit.put("score", score);
            out.add(hit);
        }
        return out;
    }

    private List<Map<String, Object>> searchMessages(String owner, String query,
                                                     List<String> terms, int limit,
                                                     double minScore) {
        // 原文层只查瘦索引；侧聊天会话原文隔离，不进主记忆搜索。
        String base = "owner_user_id = ? AND owner_type = 'message' "
                + "AND NOT EXISTS (SELECT 1 FROM sessions s "
                + "WHERE s.session_id = runtime_search_documents.session_id "
                + "AND s.session_kind LIKE 'side%') AND ";
        List<Object> params = new ArrayList<>(List.of(owner));
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT owner_key, session_id, message_id, kind, role, search_text, updated_at "
                        + "FROM runtime_search_documents WHERE "
                        + base + textMatch("search_text", terms, false, params)
                        + " ORDER BY updated_at DESC LIMIT " + (limit * 3),
                params.toArray());
        if (rows.isEmpty() && ngramEligible(terms)) {
            params = new ArrayList<>(List.of(owner));
            rows = jdbc.queryForList(
                    "SELECT owner_key, session_id, message_id, kind, role, search_text, updated_at "
                            + "FROM runtime_search_documents WHERE "
                            + base + textMatch("search_text", terms, true, params)
                            + " ORDER BY updated_at DESC LIMIT " + (limit * 3),
                    params.toArray());
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            String text = String.valueOf(row.get("search_text"));
            double score = matchScore(text, terms);
            if (score < minScore) {
                continue;
            }
            Map<String, Object> hit = new LinkedHashMap<>();
            hit.put("layer", "raw");
            hit.put("type", "message");
            hit.put("query", query);
            hit.put("session_id", row.get("session_id"));
            hit.put("message_id", row.get("message_id"));
            hit.put("kind", row.get("kind"));
            hit.put("role", row.get("role"));
            hit.put("date", stringify(row.get("updated_at")));
            hit.put("snippet", snippet(text, terms));
            hit.put("score", score);
            out.add(hit);
        }
        return out;
    }

    // ------------------------------------------------------------ get/explain/chat

    @Override
    public Map<String, Object> get(String ownerUserId, String path, int from, int lines) {
        String normalized = MemoryPaths.normalize(path);
        if (normalized == null) {
            throw new IllegalArgumentException(
                    "path not allowed: only MEMORY.md and memory/**/*.md");
        }
        String content = readFile(ownerUserId, normalized);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", normalized);
        if (content == null) {
            result.put("exists", false);
            result.put("content", "");
            return result;
        }
        String[] all = content.replace("\r\n", "\n").split("\n", -1);
        int start = Math.max(1, from);
        int count = Math.max(1, Math.min(lines <= 0 ? 200 : lines, 2000));
        int end = Math.min(all.length, start + count - 1);
        StringBuilder segment = new StringBuilder();
        for (int i = start; i <= end; i++) {
            segment.append(all[i - 1]).append('\n');
        }
        result.put("exists", true);
        result.put("from", start);
        result.put("to", end);
        result.put("total_lines", all.length);
        result.put("truncated", end < all.length);
        result.put("content", segment.toString());
        return result;
    }

    @Override
    public Map<String, Object> getFull(String ownerUserId, String path) {
        String normalized = MemoryPaths.normalize(path);
        if (normalized == null) {
            throw new IllegalArgumentException(
                    "path not allowed: only MEMORY.md and memory/**/*.md");
        }
        String content = readFile(ownerUserId, normalized);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", normalized);
        if (content == null) {
            result.put("exists", false);
            result.put("content", "");
            result.put("total_lines", 0);
            result.put("truncated", false);
            return result;
        }
        // 编辑面全量：原文精确返回，不做行段截断，保存回写不丢尾。
        result.put("exists", true);
        result.put("from", 1);
        int totalLines = content.replace("\r\n", "\n").split("\n", -1).length;
        result.put("to", totalLines);
        result.put("total_lines", totalLines);
        result.put("truncated", false);
        result.put("content", content);
        return result;
    }
    @Override
    public Map<String, Object> explain(String ownerUserId, String target) {
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("target required");
        }
        String trimmed = target.trim();
        Map<String, Object> claim = null;
        if (trimmed.startsWith("memory://")) {
            String rest = trimmed.substring("memory://".length());
            String path = MemoryPaths.normalize(rest.split("#", 2)[0]);
            if (path != null) {
                claim = firstClaim("owner_user_id = ? AND source_path = ? "
                        + "ORDER BY status = 'active' DESC, last_reinforced_at DESC",
                        ownerUserId, path);
            }
        } else if (trimmed.contains("#L")) {
            String[] parts = trimmed.split("#L", 2);
            String path = MemoryPaths.normalize(parts[0]);
            int line = parseInt(parts[1], -1);
            if (path != null && line > 0) {
                claim = firstClaim("owner_user_id = ? AND source_path = ? AND source_line <= ? "
                        + "ORDER BY source_line DESC LIMIT 1", ownerUserId, path, line);
            }
        } else {
            claim = firstClaim("owner_user_id = ? AND claim_id = ?", ownerUserId, trimmed);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("target", trimmed);
        if (claim == null) {
            result.put("found", false);
            return result;
        }
        Object claimPath = claim.get("source_path");
        if (claimPath != null
                && String.valueOf(claimPath).startsWith(MemoryPaths.SIDE_CHATS_DIR + "/")) {
            result.put("found", false);
            return result;
        }
        result.put("found", true);
        result.put("claim_id", claim.get("claim_id"));
        result.put("text", claim.get("claim_text"));
        result.put("quote", claim.get("quote_text"));
        result.put("speaker", claim.get("speaker"));
        result.put("tier", claim.get("tier"));
        result.put("kind", claim.get("kind"));
        result.put("subject_key", claim.get("subject_key"));
        result.put("status", claim.get("status"));
        result.put("confidence", claim.get("confidence"));
        result.put("salience", claim.get("salience"));
        result.put("first_seen_at", stringify(claim.get("first_seen_at")));
        result.put("last_reinforced_at", stringify(claim.get("last_reinforced_at")));
        result.put("valid_until", stringify(claim.get("valid_until")));
        result.put("path", claim.get("source_path"));
        result.put("line", claim.get("source_line"));
        result.put("source_session_id", claim.get("source_session_id"));
        result.put("source_message_id", claim.get("source_message_id"));
        result.put("write_origin", claim.get("write_origin"));
        // 来源是否仍成立：文件段仍含结论 / 来源消息仍存在
        boolean sourceHolds = false;
        String path = claim.get("source_path") == null ? null
                : String.valueOf(claim.get("source_path"));
        if (path != null) {
            String content = readFile(ownerUserId, path);
            String normalizedClaim = String.valueOf(claim.get("claim_text"))
                    .replaceAll("\\s+", " ").trim();
            String probe = normalizedClaim.substring(
                    0, Math.min(30, normalizedClaim.length()));
            sourceHolds = content != null && !probe.isBlank()
                    && content.replaceAll("\\s+", " ").contains(probe);
        }
        result.put("source_still_holds", sourceHolds);
        // 取代链：向前 supersedes、向后被谁取代
        List<Map<String, Object>> chain = new ArrayList<>();
        String cursor = claim.get("supersedes_claim_id") == null ? null
                : String.valueOf(claim.get("supersedes_claim_id"));
        int guard = 0;
        while (cursor != null && guard++ < 20) {
            Map<String, Object> prev = firstClaim(
                    "owner_user_id = ? AND claim_id = ?", ownerUserId, cursor);
            if (prev == null) {
                break;
            }
            chain.add(Map.of("claim_id", prev.get("claim_id"),
                    "text", prev.get("claim_text"), "status", prev.get("status"),
                    "relation", "superseded_by_this"));
            cursor = prev.get("supersedes_claim_id") == null ? null
                    : String.valueOf(prev.get("supersedes_claim_id"));
        }
        List<Map<String, Object>> successors = jdbc.queryForList(
                "SELECT claim_id, claim_text, status FROM memory_claims "
                        + "WHERE owner_user_id = ? AND supersedes_claim_id = ?",
                ownerUserId, claim.get("claim_id"));
        for (Map<String, Object> s : successors) {
            chain.add(Map.of("claim_id", s.get("claim_id"), "text", s.get("claim_text"),
                    "status", s.get("status"), "relation", "supersedes_this"));
        }
        result.put("supersede_chain", chain);
        return result;
    }

    private Map<String, Object> firstClaim(String where, Object... params) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM memory_claims WHERE " + where
                        + (where.contains("LIMIT") ? "" : " LIMIT 1"), params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public Map<String, Object> chatReadMessages(String ownerUserId, String messageId,
                                                String chatId, int before, int after) {
        Map<String, Object> result = new LinkedHashMap<>();
        int beforeN = Math.max(0, Math.min(before, 50));
        int afterN = Math.max(0, Math.min(after, 50));
        String visible = "owner_user_id = ? AND visibility = 'visible' "
                + "AND ((role = 'user' AND message_kind = 'input') "
                + "OR (role = 'assistant' AND is_final = 1))";
        List<Map<String, Object>> rows;
        if (messageId != null && !messageId.isBlank()) {
            List<Map<String, Object>> anchor = jdbc.queryForList(
                    "SELECT session_id, created_at FROM runtime_messages "
                            + "WHERE owner_user_id = ? AND message_id = ?",
                    ownerUserId, messageId);
            if (anchor.isEmpty()) {
                result.put("messages", List.of());
                return result;
            }
            String sessionId = String.valueOf(anchor.get(0).get("session_id"));
            Object createdAt = anchor.get(0).get("created_at");
            List<Map<String, Object>> beforeRows = jdbc.queryForList(
                    "SELECT message_id, session_id, role, message_kind, body_text, created_at "
                            + "FROM runtime_messages WHERE " + visible
                            + " AND session_id = ? AND created_at < ? "
                            + "ORDER BY created_at DESC LIMIT " + beforeN,
                    ownerUserId, sessionId, createdAt);
            List<Map<String, Object>> anchorAndAfter = jdbc.queryForList(
                    "SELECT message_id, session_id, role, message_kind, body_text, created_at "
                            + "FROM runtime_messages WHERE " + visible
                            + " AND session_id = ? AND created_at >= ? "
                            + "ORDER BY created_at ASC LIMIT " + (afterN + 1),
                    ownerUserId, sessionId, createdAt);
            rows = new ArrayList<>();
            for (int i = beforeRows.size() - 1; i >= 0; i--) {
                rows.add(beforeRows.get(i));
            }
            rows.addAll(anchorAndAfter);
            result.put("chat_id", sessionId);
        } else if (chatId != null && !chatId.isBlank()) {
            rows = jdbc.queryForList(
                    "SELECT message_id, session_id, role, message_kind, body_text, created_at "
                            + "FROM runtime_messages WHERE " + visible
                            + " AND session_id = ? ORDER BY created_at ASC LIMIT "
                            + (beforeN + afterN + 1),
                    ownerUserId, chatId);
            result.put("chat_id", chatId);
        } else {
            throw new IllegalArgumentException("message_id or chat_id required");
        }
        List<Map<String, Object>> messages = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("message_id", row.get("message_id"));
            m.put("session_id", row.get("session_id"));
            m.put("role", row.get("role"));
            m.put("kind", row.get("message_kind"));
            m.put("body", truncate(String.valueOf(row.get("body_text")), 4000));
            m.put("created_at", stringify(row.get("created_at")));
            messages.add(m);
        }
        result.put("messages", messages);
        return result;
    }

    // ------------------------------------------------------------ forget

    @Override
    @Transactional
    public Map<String, Object> forgetPlan(String ownerUserId, String query) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query required");
        }
        List<String> terms = terms(query);
        Map<String, Object> plan = collectForgetTargets(ownerUserId, terms);
        String planId = UUID.randomUUID().toString();
        Map<String, Object> stored = new LinkedHashMap<>(plan);
        stored.put("query", query);
        stored.put("terms", terms);
        stored.put("expires_at", LocalDateTime.now(ZONE).plusMinutes(30).toString());
        jdbc.update("INSERT INTO memory_metadata (metadata_key, owner_user_id, metadata_value_json, updated_at) "
                        + "VALUES (?, ?, ?, NOW(3))",
                "forget_plan:" + planId, ownerUserId, JSON.toJSONString(stored));
        Map<String, Object> result = new LinkedHashMap<>(plan);
        result.put("plan_id", planId);
        result.put("query", query);
        result.put("expires_in_minutes", 30);
        result.put("note", "未确认不执行；forget_confirm(plan_id) 后全链路清理");
        return result;
    }

    private Map<String, Object> collectForgetTargets(String owner, List<String> terms) {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("scope", "main-memory-only; side-chats excluded");
        plan.put("claims", likeIds("SELECT claim_id AS id FROM memory_claims "
                + "WHERE owner_user_id = ? AND (source_path IS NULL "
                + "OR source_path NOT LIKE 'memory/side-chats/%') AND (",
                "claim_text", terms, owner));
        plan.put("entries", likeIds("SELECT entry_id AS id FROM memory_entries "
                + "WHERE owner_user_id = ? AND source_path NOT LIKE 'memory/side-chats/%' AND (",
                "body_text", terms, owner));
        plan.put("search_documents", likeIds(
                "SELECT search_document_id AS id FROM runtime_search_documents "
                        + "WHERE owner_user_id = ? AND (source_path IS NULL "
                        + "OR source_path NOT LIKE 'memory/side-chats/%') AND (",
                "search_text", terms, owner));
        List<String> messageIds = likeIds("SELECT message_id AS id FROM runtime_messages "
                + "WHERE owner_user_id = ? AND NOT EXISTS (SELECT 1 FROM sessions s "
                + "WHERE s.session_id = runtime_messages.session_id "
                + "AND s.session_kind LIKE 'side%') AND (", "body_text", terms, owner);
        plan.put("messages", messageIds);
        plan.put("context_items", idsByMessageIds(
                "SELECT context_item_id AS id FROM agent_context_items "
                        + "WHERE owner_user_id = ? AND message_id IN (", owner, messageIds));
        // 副本层：事件 payload / 工具输出（含 typed payload 与错误列）/
        // LLM 请求·响应 JSON、响应正文与错误列同样含被遗忘内容，确认时
        // 脱敏（保留账本骨架
        // 与计数，不留正文）。runtime_llm_reasoning 推理原文为隔离表，
        // 本批后置未纳入 forget（复审明示，见 spec 修订记录）。
        plan.put("event_payloads", likeIds(
                "SELECT event_id AS id FROM runtime_events "
                        + "WHERE owner_user_id = ? AND (",
                "CAST(payload_json AS CHAR(65535))", terms, owner));
        plan.put("tool_outputs", likeIdsAny(
                "SELECT tool_output_id AS id FROM runtime_tool_outputs "
                        + "WHERE owner_user_id = ? AND (",
                terms, owner, "output_text", "model_content_json", "error_text"));
        plan.put("tool_output_payloads", likeIdsAny(
                "SELECT payload_id AS id FROM runtime_tool_output_payloads "
                        + "WHERE owner_user_id = ? AND (",
                terms, owner, "CAST(payload_json AS CHAR(65535))", "error_msg"));
        plan.put("llm_responses", likeIdsAny(
                "SELECT llm_call_uuid AS id FROM runtime_llm_calls "
                        + "WHERE owner_user_id = ? AND (",
                terms, owner, "response_text",
                "CAST(`request` AS CHAR(65535))",
                "CAST(`response` AS CHAR(65535))",
                "error_text", "`error`"));
        plan.put("outbox", likeIds(
                "SELECT outbox_id AS id FROM runtime_outbox "
                        + "WHERE owner_user_id = ? AND state = 'pending' AND (",
                "CAST(payload AS CHAR)", terms, owner));
        List<Map<String, Object>> paths = jdbc.queryForList(
                "SELECT DISTINCT source_path FROM memory_claims "
                        + "WHERE owner_user_id = ? AND source_path IS NOT NULL", owner);
        List<String> filePaths = new ArrayList<>();
        for (Map<String, Object> row : paths) {
            String path = String.valueOf(row.get("source_path"));
            String content = readFile(owner, path);
            if (content != null && terms.stream().anyMatch(t ->
                    content.toLowerCase(Locale.ROOT).contains(t.toLowerCase(Locale.ROOT)))) {
                filePaths.add(path);
            }
        }
        plan.put("files", filePaths);
        return plan;
    }

    private List<String> likeIds(String prefix, String column,
                                 List<String> terms, String owner) {
        StringBuilder sql = new StringBuilder(prefix);
        List<Object> params = new ArrayList<>(List.of(owner));
        for (int i = 0; i < terms.size(); i++) {
            if (i > 0) {
                sql.append(" OR ");
            }
            sql.append(column).append(" LIKE ? ESCAPE ?");
            params.add("%" + escapeLike(terms.get(i)) + "%");
            params.add("\\");
        }
        sql.append(") LIMIT 500");
        return jdbc.queryForList(sql.toString(), params.toArray()).stream()
                .map(r -> String.valueOf(r.get("id"))).toList();
    }

    /** 多列任一命中：每词对每列 OR 展开，参数顺序与生成顺序一致。 */
    private List<String> likeIdsAny(String prefix, List<String> terms,
                                    String owner, String... columns) {
        StringBuilder sql = new StringBuilder(prefix);
        List<Object> params = new ArrayList<>(List.of(owner));
        boolean first = true;
        for (String term : terms) {
            for (String column : columns) {
                if (!first) {
                    sql.append(" OR ");
                }
                first = false;
                sql.append(column).append(" LIKE ? ESCAPE ?");
                params.add("%" + escapeLike(term) + "%");
                params.add("\\");
            }
        }
        sql.append(") LIMIT 500");
        return jdbc.queryForList(sql.toString(), params.toArray()).stream()
                .map(r -> String.valueOf(r.get("id"))).toList();
    }

    private List<String> idsByMessageIds(String prefix, String owner, List<String> messageIds) {
        if (messageIds.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(", ", messageIds.stream().map(id -> "?").toList());
        List<Object> params = new ArrayList<>();
        params.add(owner);
        params.addAll(messageIds);
        return jdbc.queryForList(prefix + placeholders + ") LIMIT 500", params.toArray())
                .stream().map(r -> String.valueOf(r.get("id"))).toList();
    }

    @Override
    @Transactional
    public Map<String, Object> forgetConfirm(String ownerUserId, String planId) {
        return forgetConfirm(ownerUserId, planId, null);
    }

    @Override
    @Transactional
    public Map<String, Object> forgetConfirm(String ownerUserId, String planId,
                                             String sessionId) {
        if (planId == null || planId.isBlank()) {
            throw new IllegalArgumentException("plan_id required");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT metadata_value_json FROM memory_metadata "
                        + "WHERE metadata_key = ? AND owner_user_id = ?",
                "forget_plan:" + planId, ownerUserId);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("forget plan not found or expired");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> plan = JSON.parseObject(
                String.valueOf(rows.get(0).get("metadata_value_json")), Map.class);
        LocalDateTime expires = LocalDateTime.parse(String.valueOf(plan.get("expires_at")));
        jdbc.update("DELETE FROM memory_metadata WHERE metadata_key = ?",
                "forget_plan:" + planId);
        if (expires.isBefore(LocalDateTime.now(ZONE))) {
            throw new IllegalArgumentException("forget plan expired");
        }
        @SuppressWarnings("unchecked")
        List<String> terms = (List<String>) plan.getOrDefault("terms", List.of());
        // 确认时按词重新收集，避免计划后新写入漏清
        Map<String, Object> targets = collectForgetTargets(ownerUserId, terms);
        Map<String, Object> report = new LinkedHashMap<>();
        int filesCleaned = 0;
        for (String path : stringList(targets.get("files"))) {
            String content = readFile(ownerUserId, path);
            if (content == null) {
                continue;
            }
            String cleaned = MemoryMarkdown.removeMatchingLines(content, terms);
            if (!cleaned.equals(content)) {
                writeFileRaw(ownerUserId, path, cleaned, null);
                projectFile(ownerUserId, path, cleaned, "manual", null);
                filesCleaned++;
            }
        }
        report.put("files_cleaned", filesCleaned);
        report.put("context_items_deleted", deleteByIds(
                "DELETE FROM agent_context_items WHERE owner_user_id = ? AND context_item_id IN (",
                ownerUserId, stringList(targets.get("context_items"))));
        report.put("outbox_deleted", deleteByIds(
                "DELETE FROM runtime_outbox WHERE owner_user_id = ? AND outbox_id IN (",
                ownerUserId, stringList(targets.get("outbox"))));
        report.put("claims_deleted", deleteByIds(
                "DELETE FROM memory_claims WHERE owner_user_id = ? AND claim_id IN (",
                ownerUserId, stringList(targets.get("claims"))));
        report.put("entries_deleted", deleteByIds(
                "DELETE FROM memory_entries WHERE owner_user_id = ? AND entry_id IN (",
                ownerUserId, stringList(targets.get("entries"))));
        report.put("search_documents_deleted", deleteByIds(
                "DELETE FROM runtime_search_documents WHERE owner_user_id = ? "
                        + "AND search_document_id IN (",
                ownerUserId, stringList(targets.get("search_documents"))));
        int linkedSearch = 0;
        for (String claimId : stringList(targets.get("claims"))) {
            linkedSearch += jdbc.update("DELETE FROM runtime_search_documents "
                    + "WHERE owner_user_id = ? AND (claim_id = ? OR owner_key = ?)",
                    ownerUserId, claimId, claimId);
        }
        for (String messageId : stringList(targets.get("messages"))) {
            linkedSearch += jdbc.update("DELETE FROM runtime_search_documents "
                    + "WHERE owner_user_id = ? AND message_id = ?", ownerUserId, messageId);
            jdbc.update("DELETE FROM memory_claims WHERE owner_user_id = ? "
                    + "AND source_message_id = ?", ownerUserId, messageId);
        }
        report.put("linked_search_documents_deleted", linkedSearch);
        // embeddings / summaries / 原文消息与派生副本
        int embeddings = 0;
        for (String claimId : stringList(targets.get("claims"))) {
            embeddings += jdbc.update("DELETE FROM memory_embeddings "
                    + "WHERE owner_user_id = ? AND claim_id = ?", ownerUserId, claimId);
        }
        for (String entryId : stringList(targets.get("entries"))) {
            embeddings += jdbc.update("DELETE FROM memory_embeddings "
                    + "WHERE owner_user_id = ? AND entry_id = ?", ownerUserId, entryId);
        }
        report.put("embeddings_deleted", embeddings);
        report.put("messages_deleted", deleteByIds(
                "DELETE FROM runtime_messages WHERE owner_user_id = ? AND message_id IN (",
                ownerUserId, stringList(targets.get("messages"))));
        StringBuilder summaryWhere = new StringBuilder(
                "DELETE FROM runtime_summaries WHERE owner_user_id = ? AND (");
        List<Object> summaryParams = new ArrayList<>(List.of(ownerUserId));
        for (int i = 0; i < terms.size(); i++) {
            if (i > 0) {
                summaryWhere.append(" OR ");
            }
            summaryWhere.append("summary_text LIKE ? ESCAPE ?");
            summaryParams.add("%" + escapeLike(terms.get(i)) + "%");
            summaryParams.add("\\");
        }
        summaryWhere.append(")");
        report.put("summaries_deleted",
                jdbc.update(summaryWhere.toString(), summaryParams.toArray()));
        // 副本脱敏：事件 payload 置 forgotten 标记、工具输出/typed payload
        // 与 LLM 请求·响应 JSON 及正文清零（同行错误文本一并清），账本行与
        // 计数保留供审计，不再留被遗忘正文副本。reasoning 后置未纳入。
        report.put("event_payloads_redacted", redactByIds(
                "UPDATE runtime_events SET payload_json = CAST('{\"forgotten\":true}' AS JSON) "
                        + "WHERE owner_user_id = ? AND event_id IN (",
                ownerUserId, stringList(targets.get("event_payloads"))));
        report.put("tool_outputs_redacted", redactByIds(
                "UPDATE runtime_tool_outputs SET output_text = NULL, "
                        + "model_content_json = NULL, error_text = NULL "
                        + "WHERE owner_user_id = ? AND tool_output_id IN (",
                ownerUserId, stringList(targets.get("tool_outputs"))));
        report.put("tool_output_payloads_redacted", redactByIds(
                "UPDATE runtime_tool_output_payloads SET payload_json = NULL, "
                        + "error_msg = NULL "
                        + "WHERE owner_user_id = ? AND payload_id IN (",
                ownerUserId, stringList(targets.get("tool_output_payloads"))));
        report.put("llm_responses_redacted", redactByIds(
                "UPDATE runtime_llm_calls SET response_text = NULL, "
                        + "`request` = NULL, `response` = NULL, "
                        + "error_text = NULL, `error` = NULL "
                        + "WHERE owner_user_id = ? AND llm_call_uuid IN (",
                ownerUserId, stringList(targets.get("llm_responses"))));
        report.put("retained", "审计 event 只记计数与查询哈希，不保留被遗忘正文");
        appendEvent(ownerUserId, "audit", "memory_forget", null, null, null,
                JSON.toJSONString(Map.of(
                        "query_hash", MemoryMarkdown.sha256(String.join(" ", terms)),
                        "report", report)));
        if (sessionId != null && !sessionId.isBlank()) {
            // 抑制本轮 run 结算时的原文瘦索引与蒸馏捕获：当轮输入与
            // 最终回复都含被遗忘内容，照常索引会把刚删掉的写回来。
            // 标记只存过期时间与查询哈希，不保留被遗忘正文。
            jdbc.update("INSERT INTO memory_metadata "
                            + "(metadata_key, owner_user_id, metadata_value_json, updated_at) "
                            + "VALUES (?, ?, ?, NOW(3)) "
                            + "ON DUPLICATE KEY UPDATE metadata_value_json = VALUES(metadata_value_json), "
                            + "updated_at = NOW(3)",
                    forgetSuppressKey(ownerUserId, sessionId), ownerUserId,
                    JSON.toJSONString(Map.of(
                            "expires_at", LocalDateTime.now(ZONE).plusMinutes(30).toString(),
                            "query_hash", MemoryMarkdown.sha256(String.join(" ", terms)))));
            jdbc.update("DELETE FROM agent_session_memory_capture_deadlines "
                    + "WHERE owner_user_id = ? AND session_id = ? AND state = 'pending'",
                    ownerUserId, sessionId);
            report.put("run_index_suppressed", true);
        }
        report.put("plan_id", planId);
        return report;
    }

    private static String forgetSuppressKey(String owner, String sessionId) {
        return "forget_suppress_index:" + owner + ":" + sessionId;
    }

    /** 消费遗忘抑制标记：存在且未过期返回 true（标记随即删除，只抑制一轮）。 */
    private boolean consumeForgetSuppress(String owner, String sessionId) {
        String key = forgetSuppressKey(owner, sessionId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT metadata_value_json FROM memory_metadata "
                        + "WHERE metadata_key = ? AND owner_user_id = ?",
                key, owner);
        if (rows.isEmpty()) {
            return false;
        }
        jdbc.update("DELETE FROM memory_metadata WHERE metadata_key = ?", key);
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> marker = JSON.parseObject(
                    String.valueOf(rows.get(0).get("metadata_value_json")), Map.class);
            return LocalDateTime.parse(String.valueOf(marker.get("expires_at")))
                    .isAfter(LocalDateTime.now(ZONE));
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 与 deleteByIds 同形：prefix 以 IN ( 结尾，这里补占位与右括号执行脱敏更新。 */
    private int redactByIds(String prefix, String owner, List<String> ids) {
        return deleteByIds(prefix, owner, ids);
    }

    private int deleteByIds(String prefix, String owner, List<String> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        String placeholders = String.join(", ", ids.stream().map(id -> "?").toList());
        List<Object> params = new ArrayList<>();
        params.add(owner);
        params.addAll(ids);
        return jdbc.update(prefix + placeholders + ")", params.toArray());
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    // ------------------------------------------------------------ ledger_sql

    @Override
    public Map<String, Object> ledgerSql(String ownerUserId, String sessionId,
                                         boolean subAgent, String sql, int maxRows) {
        String agentId = null;
        if (subAgent) {
            List<Map<String, Object>> agents = jdbc.queryForList(
                    "SELECT agent_id FROM agent_agents WHERE session_id = ? "
                            + "AND owner_user_id = ?", sessionId, ownerUserId);
            agentId = agents.isEmpty() ? null : String.valueOf(agents.get(0).get("agent_id"));
        }
        LedgerSqlValidator.Rewritten rewritten;
        try {
            rewritten = LedgerSqlValidator.rewrite(
                    sql, ownerUserId, subAgent, agentId, maxRows);
        } catch (IllegalArgumentException e) {
            appendEvent(ownerUserId, "audit", "ledger_sql_rejected", sessionId, agentId, null,
                    JSON.toJSONString(Map.of("sub_agent", subAgent,
                            "reason", truncate(String.valueOf(e.getMessage()), 200),
                            "sql_hash", MemoryMarkdown.sha256(sql == null ? "" : sql))));
            throw e;
        }
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.execute((java.sql.Connection connection) -> {
                // 代码层只读：会话级只读事务 + 连接只读标记，finally 复原
                // 免得污染连接池后续写。生产另建议配只读账号（见
                // docs/architecture/memory-system.md ledger_sql 一节）。
                connection.setReadOnly(true);
                try {
                    try (java.sql.Statement st = connection.createStatement()) {
                        st.execute("SET SESSION TRANSACTION READ ONLY");
                    }
                    try (PreparedStatement ps = connection.prepareStatement(rewritten.sql())) {
                        ps.setQueryTimeout(5);
                        ps.setMaxRows(rewritten.limit() + 1);
                        for (int i = 0; i < rewritten.params().size(); i++) {
                            ps.setObject(i + 1, rewritten.params().get(i));
                        }
                        try (ResultSet rs = ps.executeQuery()) {
                            List<Map<String, Object>> out = new ArrayList<>();
                            ResultSetMetaData meta = rs.getMetaData();
                            while (rs.next()) {
                                Map<String, Object> row = new LinkedHashMap<>();
                                for (int i = 1; i <= meta.getColumnCount(); i++) {
                                    Object value = rs.getObject(i);
                                    if (value instanceof String str) {
                                        value = redact(truncate(str, 500));
                                    } else if (value instanceof Timestamp ts) {
                                        value = ts.toLocalDateTime().toString();
                                    }
                                    row.put(meta.getColumnLabel(i), value);
                                }
                                out.add(row);
                            }
                            return out;
                        }
                    }
                } finally {
                    try (java.sql.Statement st = connection.createStatement()) {
                        st.execute("SET SESSION TRANSACTION READ WRITE");
                    } catch (java.sql.SQLException ignored) {
                    }
                    connection.setReadOnly(false);
                }
            });
        } catch (DataAccessException e) {
            appendEvent(ownerUserId, "audit", "ledger_sql_failed", sessionId, agentId, null,
                    JSON.toJSONString(Map.of("sub_agent", subAgent,
                            "sql_hash", MemoryMarkdown.sha256(sql == null ? "" : sql))));
            log.warn("ledger_sql query failed owner={} sql_hash={}",
                    ownerUserId, MemoryMarkdown.sha256(sql == null ? "" : sql));
            throw new IllegalStateException("ledger_sql 查询失败（内部错误已记录审计）");
        }
        boolean truncated = rows.size() > rewritten.limit();
        if (truncated) {
            rows = rows.subList(0, rewritten.limit());
        }
        appendEvent(ownerUserId, "audit", "ledger_sql", sessionId, agentId, null,
                JSON.toJSONString(Map.of("rows", rows.size(), "truncated", truncated,
                        "sub_agent", subAgent,
                        "sql_hash", MemoryMarkdown.sha256(sql == null ? "" : sql))));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("row_count", rows.size());
        result.put("truncated", truncated);
        return result;
    }

    // ------------------------------------------------------------ run 瘦索引 / fork

    @Override
    @Transactional
    public void indexRunMessages(String ownerUserId, String sessionId, String requestId,
                                 String userText, String finalText) {
        if (ownerUserId == null || ownerUserId.isBlank() || sessionId == null) {
            return;
        }
        if (consumeForgetSuppress(ownerUserId, sessionId)) {
            // 本轮执行过 forget_confirm：输入与最终回复含被遗忘内容，
            // 不进瘦索引、不排蒸馏捕获，否则刚删掉的会被写回来。
            return;
        }
        String baseKey = requestId == null || requestId.isBlank()
                ? sessionId + ":" + System.currentTimeMillis() : requestId;
        if (userText != null && !userText.isBlank()) {
            upsertSearchDoc(ownerUserId, "message", baseKey + ":user", sessionId,
                    baseKey + ":user", null, "user_input", "user", null,
                    userText, MemoryMarkdown.sha256(userText), null, null, null);
        }
        if (finalText != null && !finalText.isBlank()) {
            upsertSearchDoc(ownerUserId, "message", baseKey + ":final", sessionId,
                    baseKey + ":final", null, "final_reply", "assistant", null,
                    finalText, MemoryMarkdown.sha256(finalText), null, null, null);
            // 与 final_reply 同口径置位原文行，蒸馏查 is_final=1 取结论。
            // 正文精确匹配优先，无匹配回退本 request 最后一条可见 assistant。
            List<String> finalIds = jdbc.queryForList(
                    "SELECT message_id FROM runtime_messages "
                            + "WHERE owner_user_id = ? AND session_id = ? "
                            + "AND role = 'assistant' AND visibility = 'visible' "
                            + "AND (? IS NULL OR request_id = ?) "
                            + "ORDER BY CASE WHEN body_text = ? THEN 0 ELSE 1 END, "
                            + "created_at DESC, message_id DESC LIMIT 1",
                    String.class, ownerUserId, sessionId, requestId, requestId, finalText);
            if (!finalIds.isEmpty()) {
                jdbc.update("UPDATE runtime_messages SET is_final = 1, message_kind = 'final' "
                                + "WHERE owner_user_id = ? AND message_id = ?",
                        ownerUserId, finalIds.get(0));
            }
        }
        // 捕获截止水位：蒸馏防漏防重（空闲 30 分钟后到期，每日凌晨兜底）
        String agentId = agentIdOf(sessionId, ownerUserId);
        java.sql.Timestamp deadlineAt = java.sql.Timestamp.valueOf(
                LocalDateTime.now(ZONE).plusMinutes(30));
        jdbc.update("INSERT INTO agent_session_memory_capture_deadlines "
                        + "(deadline_id, owner_user_id, session_id, agent_id, capture_kind, "
                        + "watermark_event_seq, deadline_at, state, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'distill', 0, ?, "
                        + "'pending', NOW(3)) ON DUPLICATE KEY UPDATE "
                        + "deadline_at = VALUES(deadline_at), "
                        + "state = 'pending', updated_at = NOW(3)",
                UUID.randomUUID().toString(), ownerUserId, sessionId,
                agentId == null ? sessionId : agentId, deadlineAt);
    }

    @Override
    public void enqueueRunIndexRetry(String ownerUserId, String sessionId, String requestId,
                                     String userText, String finalText) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sessionId", sessionId);
        payload.put("requestId", requestId);
        payload.put("userText", userText);
        payload.put("finalText", finalText);
        jdbc.update("INSERT INTO runtime_outbox (outbox_id, owner_user_id, projection_kind, "
                        + "state, attempt_count, next_attempt_at, payload, created_at) "
                        + "VALUES (?, ?, 'run_index', 'pending', 1, "
                        + "DATE_ADD(NOW(3), INTERVAL 1 MINUTE), CAST(? AS JSON), NOW(3))",
                UUID.randomUUID().toString(), ownerUserId, JSON.toJSONString(payload));
    }

    /** 派生重试任务回调：按 kind 重放投影，失败抛异常由任务退避/死信。 */
    public void retryDerived(String projectionKind, String ownerUserId,
                             Map<String, Object> payload) {
        if ("memory_file".equals(projectionKind)) {
            String path = String.valueOf(payload.get("path"));
            String content = readFile(ownerUserId, path);
            if (content == null) {
                throw new IllegalStateException("memory file unreadable: " + path);
            }
            projectFile(ownerUserId, path, content,
                    String.valueOf(payload.getOrDefault("origin", "retry")),
                    emptyToNull(payload.get("sessionId")));
        } else if ("run_index".equals(projectionKind)) {
            indexRunMessages(ownerUserId, emptyToNull(payload.get("sessionId")),
                    emptyToNull(payload.get("requestId")),
                    emptyToNull(payload.get("userText")),
                    emptyToNull(payload.get("finalText")));
        } else {
            throw new IllegalArgumentException("unknown projection kind " + projectionKind);
        }
    }

    private static String emptyToNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return text.isBlank() ? null : text;
    }

    @Override
    @Transactional
    public void recordForkWork(String ownerUserId, String sessionId, String requestId,
                               String forkKind, String state, String detailJson,
                               Long durationMs) {
        String workId = "memory-capture-" + UUID.randomUUID();
        jdbc.update("INSERT INTO runtime_work_items (work_id, owner_user_id, session_id, "
                        + "agent_id, request_id, source, work_class, state, phase, priority, "
                        + "preemptibility, heartbeat_at, attempt_count, diagnostic_json, "
                        + "created_at, updated_at, terminalized_at, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, 'background', 'memory_capture', ?, ?, 0, 'none', "
                        + "NOW(3), 1, ?, NOW(3), NOW(3), NOW(3), 0)",
                workId, ownerUserId, sessionId,
                sessionId == null ? null : agentIdOf(sessionId, ownerUserId),
                requestId, state == null ? "completed" : state, forkKind,
                detailJson == null ? "{}" : detailJson);
    }

    private String agentIdOf(String sessionId, String owner) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT agent_id FROM agent_agents WHERE session_id = ? "
                        + "AND owner_user_id = ? LIMIT 1",
                sessionId, owner);
        return rows.isEmpty() ? null : String.valueOf(rows.get(0).get("agent_id"));
    }

    // ------------------------------------------------------------ HTTP 面

    @Override
    public Map<String, Object> listFiles(String ownerUserId) {
        ensureMaterialized(ownerUserId);
        List<Map<String, Object>> files = new ArrayList<>();
        List<String> paths = new ArrayList<>(List.of(MemoryPaths.CORE_PATH));
        HomeFileClient client = home();
        if (client != null && client.isAvailable()) {
            try {
                HomeFileClient.HomeGlob glob = client.glob(ownerUserId,
                        "memory/**/*.md", "", "", 500);
                if (glob != null && glob.filenames() != null) {
                    for (String name : glob.filenames()) {
                        String normalized = MemoryPaths.normalize(name);
                        if (normalized != null && !paths.contains(normalized)) {
                            paths.add(normalized);
                        }
                    }
                }
            } catch (RuntimeException ignored) {
                // 目录不存在时只回核心文件
            }
        }
        for (String path : paths) {
            String content = readFile(ownerUserId, path);
            Map<String, Object> file = new LinkedHashMap<>();
            file.put("path", path);
            file.put("exists", content != null);
            file.put("chars", content == null ? 0 : content.length());
            file.put("tier", MemoryPaths.tierOf(path));
            files.add(file);
        }
        return Map.of("files", files, "core_char_limit", MemoryPaths.CORE_CHAR_LIMIT);
    }

    @Override
    @Transactional
    public Map<String, Object> writeFile(String ownerUserId, String path, String content) {
        String normalized = MemoryPaths.normalize(path);
        if (normalized == null) {
            throw new IllegalArgumentException(
                    "path not allowed: only MEMORY.md and memory/**/*.md");
        }
        if (!writeFileRaw(ownerUserId, normalized, content == null ? "" : content, null)) {
            throw new IllegalArgumentException("home file service unavailable");
        }
        onMemoryFileWritten(ownerUserId, normalized, null, "manual");
        return Map.of("path", normalized, "chars",
                content == null ? 0 : content.length(), "projected", true);
    }

    // ------------------------------------------------------------ 内部工具

    private void upsertSearchDoc(String owner, String ownerType, String ownerKey,
                                 String sessionId, String messageId, String claimId,
                                 String kind, String role, String title, String text,
                                 String contentHash, String sourcePath,
                                 Integer lineStart, Integer lineEnd) {
        jdbc.update("INSERT INTO runtime_search_documents (search_document_id, owner_user_id, "
                        + "owner_type, owner_key, session_id, message_id, claim_id, kind, role, "
                        + "title_text, search_text, content_hash, source_path, line_start, "
                        + "line_end, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(3)) "
                        + "ON DUPLICATE KEY UPDATE owner_user_id = VALUES(owner_user_id), "
                        + "session_id = VALUES(session_id), search_text = VALUES(search_text), "
                        + "content_hash = VALUES(content_hash), source_path = VALUES(source_path), "
                        + "line_start = VALUES(line_start), line_end = VALUES(line_end), "
                        + "updated_at = NOW(3)",
                deterministicId(ownerType + "|" + ownerKey), owner, ownerType, ownerKey,
                sessionId, messageId, claimId, kind, role, title, text, contentHash,
                sourcePath, lineStart, lineEnd);
    }

    private long appendEvent(String owner, String kind, String name, String sessionId,
                             String agentId, String requestId, String payloadJson) {
        try {
            jdbc.update("INSERT INTO runtime_events (event_id, owner_user_id, event_kind, "
                            + "event_name, visibility, session_id, agent_id, request_id, source, "
                            + "payload_json, created_at) VALUES (?, ?, ?, ?, 'internal', ?, ?, ?, "
                            + "'system', ?, NOW(3))",
                    UUID.randomUUID().toString(), owner, kind, name, sessionId, agentId,
                    requestId, payloadJson);
            Long seq = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            return seq == null ? -1 : seq;
        } catch (RuntimeException e) {
            log.debug("memory appendEvent failed: {}", e.toString());
            return -1;
        }
    }

    static String deterministicId(String seed) {
        return UUID.nameUUIDFromBytes(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString();
    }

    static List<String> terms(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        List<String> terms = new ArrayList<>();
        for (String part : query.trim().split("\\s+")) {
            if (!part.isBlank() && !terms.contains(part)) {
                terms.add(part);
            }
        }
        return terms.isEmpty() ? List.of(query.trim()) : terms;
    }

    static double matchScore(String text, List<String> terms) {
        if (text == null || terms.isEmpty()) {
            return 0;
        }
        String low = text.toLowerCase(Locale.ROOT);
        long hit = terms.stream()
                .filter(t -> low.contains(t.toLowerCase(Locale.ROOT))).count();
        return (double) hit / terms.size();
    }

    private static double score(Map<String, Object> hit) {
        Object s = hit.get("score");
        return s instanceof Number n ? n.doubleValue() : 0;
    }

    static String snippet(String text, List<String> terms) {
        if (text == null) {
            return "";
        }
        String low = text.toLowerCase(Locale.ROOT);
        int idx = -1;
        for (String term : terms) {
            idx = low.indexOf(term.toLowerCase(Locale.ROOT));
            if (idx >= 0) {
                break;
            }
        }
        if (idx < 0) {
            return truncate(text, 300);
        }
        int start = Math.max(0, idx - 80);
        int end = Math.min(text.length(), idx + 220);
        return (start > 0 ? "…" : "") + text.substring(start, end)
                + (end < text.length() ? "…" : "");
    }

    static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    static String redact(String text) {
        return text == null ? "" : SECRET.matcher(text).replaceAll("$1$2***");
    }

    private static String stringify(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp ts) {
            return ts.toLocalDateTime().toString();
        }
        return String.valueOf(value);
    }

    private static int parseInt(String text, int fallback) {
        try {
            return Integer.parseInt(text.trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
