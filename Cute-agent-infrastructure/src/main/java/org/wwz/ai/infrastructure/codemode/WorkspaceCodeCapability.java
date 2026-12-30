package org.wwz.ai.infrastructure.codemode;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeErrorCode;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileRegistration;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.types.agent.config.CodeModeProperties;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Code Mode 的 {@code workspace} capability：会话 workspace 内的文件读写与 CSV 处理。
 * <p>
 * 路径安全：只走 {@link WorkspaceService} 解析，解析后<b>再对 realPath 做一次根包含检查</b>
 * （防符号链接逃逸）；对 JS 只回传 Agent 可见的相对路径，不暴露宿主绝对路径。
 * </p>
 * <p>
 * 大文件（单文件上限默认 300MiB）：JS API 必须传 string，整串读写
 * （readText/readBytes/readMany/writeText/writeBytes/writeMany/writeCsv）
 * 上限 {@link #MAX_WHOLE_BYTES}，超限显式报错并指路分片 API，绝不静默截断；
 * 分片 {@code readChunk/writeChunk} 单片上限 {@link #MAX_CHUNK_BYTES}，
 * 写分片逐片落 spool 临时文件、增量算哈希，提交时流式登记，
 * Java/Python/JS 均不整串驻留。Home 读协议单次 16MiB 上限不变，
 * 分片读一次协议调用一片。
 * </p>
 */
public final class WorkspaceCodeCapability {

    /** 分片读写单片上限：8MiB（文本约 8.4M 字符、Base64 约 11M 字符，远低于 JS 字符串转换上限）。 */
    public static final long MAX_CHUNK_BYTES = 8L * 1024 * 1024;
    /** 整串 API 上限：32MiB（与历史默认单文件上限一致，内存画像不变）。 */
    public static final long MAX_WHOLE_BYTES = 32L * 1024 * 1024;
    /** 读缓存总上限：频繁整读不同文件时逐出最旧项，不无界驻留。 */
    static final long MAX_READ_CACHE_BYTES = 64L * 1024 * 1024;
    /** readMany 一次返回总字节上限：批量整串驻留的护栏，大文件逐个 readChunk。 */
    static final long MAX_READ_MANY_TOTAL_BYTES = 128L * 1024 * 1024;

    private final AgentContext agentContext;
    private final CodeModeExecutionBudget budget;
    private final WorkspaceService workspaceService;
    private final CodeModeProperties.Workspace limits;
    // 单次执行读缓存（有界）+ 待提交写 spool（落盘，不驻留内存）。
    private final Map<String, byte[]> readCache = new LinkedHashMap<>();
    private long readCacheBytes;
    private final Map<String, Spool> pendingWrites = new LinkedHashMap<>();
    // flush if-match 基线：首次读/写时观测到的文件 version（0=当时不存在）。
    // flush 逐项与当前 stat 比对，执行期间外部改动只冲突该项、不静默覆盖。
    private final Map<String, Long> baseVersions = new LinkedHashMap<>();

    /** flush 逐项结果：written 成功落盘，conflicts 因外部改动跳过（未覆盖）。 */
    public record FlushConflict(String path, Long baseVersion, Long currentVersion) {
    }

    public record FlushReport(List<String> written, List<FlushConflict> conflicts) {
        public boolean hasConflicts() {
            return conflicts != null && !conflicts.isEmpty();
        }
    }

    private record WholeRead(byte[] bytes, boolean truncated) {
    }

    /**
     * 待提交写 spool：内容逐片落临时文件，增量 SHA-256，内存只留元数据。
     * Home 模式 spool 在 Java 临时目录，提交时流式传 Python 登记；
     * 本地模式 spool 在目标同目录，提交时原子移动。
     */
    private static final class Spool {
        final String key;
        final String homePath;
        final Path localTarget;
        final Path file;
        private OutputStream out;
        private final MessageDigest digest;
        long size;

        Spool(String key, String homePath, Path localTarget, Path file) throws IOException {
            this.key = key;
            this.homePath = homePath;
            this.localTarget = localTarget;
            this.file = file;
            this.out = new BufferedOutputStream(
                    Files.newOutputStream(file, StandardOpenOption.WRITE), 64 * 1024);
            try {
                this.digest = MessageDigest.getInstance("SHA-256");
            } catch (NoSuchAlgorithmException e) {
                throw new IOException("SHA-256 不可用", e);
            }
        }

        void append(byte[] bytes) throws IOException {
            out.write(bytes);
            digest.update(bytes);
            size += bytes.length;
        }

        void flushStream() throws IOException {
            if (out != null) {
                out.flush();
            }
        }

        void closeStream() throws IOException {
            if (out != null) {
                out.close();
                out = null;
            }
        }

        String hashHex() {
            try {
                MessageDigest clone = (MessageDigest) digest.clone();
                return HexFormat.of().formatHex(clone.digest());
            } catch (CloneNotSupportedException e) {
                throw new IllegalStateException("SHA-256 digest 不可克隆", e);
            }
        }

        byte[] readSlice(long offset, int length) throws IOException {
            flushStream();
            byte[] part = new byte[length];
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                raf.seek(offset);
                raf.readFully(part);
            }
            return part;
        }

        byte[] readAll() throws IOException {
            flushStream();
            return Files.readAllBytes(file);
        }

        void discard() {
            try {
                closeStream();
            } catch (IOException ignore) {
                // 清理失败不掩盖主流程结果，临时文件由 OS 回收
            }
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignore) {
                // 同上
            }
        }
    }

    public WorkspaceCodeCapability(AgentContext agentContext,
                                   CodeModeExecutionBudget budget,
                                   WorkspaceService workspaceService,
                                   CodeModeProperties.Workspace limits) {
        this.agentContext = agentContext;
        this.budget = budget;
        this.workspaceService = workspaceService;
        this.limits = limits == null ? new CodeModeProperties.Workspace() : limits;
    }

    private org.wwz.ai.domain.agent.adapter.port.HomeFileClient home() {
        if (agentContext == null || agentContext.getRuntimeDependencies() == null) return null;
        var c = agentContext.getRuntimeDependencies().getOptionalHomeFileClient();
        return c != null && c.isAvailable()
                && StringUtils.isNotBlank(agentContext.getUserId()) ? c : null;
    }

    private String cwd() {
        return StringUtils.defaultIfBlank(agentContext.getCwd(), "workspace");
    }

    private String homePath(String raw) {
        String p = raw.replace('\\', '/').trim();
        while (p.startsWith("./")) p = p.substring(2);
        if (p.startsWith("workspace/") || p.startsWith("skills/")
                || p.startsWith("memory/") || p.startsWith(".cute/")) return p;
        return cwd() + "/" + p;
    }

    private long wholeReadLimit(Map<String, Object> params) {
        long requested = longParam(params, "maxBytes", limits.getMaxReadBytes());
        return Math.min(Math.min(requested, limits.getMaxReadBytes()), MAX_WHOLE_BYTES);
    }

    private long wholeWriteLimit() {
        return Math.min(limits.getMaxWriteBytes(), MAX_WHOLE_BYTES);
    }

    private static CodeModeExecutionException tooLarge(String message) {
        return new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_TOO_LARGE, message);
    }

    private void cachePut(String hp, byte[] bytes) {
        byte[] old = readCache.put(hp, bytes);
        readCacheBytes += bytes.length - (old == null ? 0 : old.length);
        Iterator<Map.Entry<String, byte[]>> it = readCache.entrySet().iterator();
        while (readCacheBytes > MAX_READ_CACHE_BYTES && it.hasNext()) {
            Map.Entry<String, byte[]> eldest = it.next();
            if (eldest.getKey().equals(hp)) {
                break;
            }
            readCacheBytes -= eldest.getValue().length;
            it.remove();
        }
    }

    private void cacheRemove(String hp) {
        byte[] old = readCache.remove(hp);
        if (old != null) {
            readCacheBytes -= old.length;
        }
    }

    /**
     * Home 整读：协议 16MiB 分片推进拼满 limit；文件超过单文件上限或
     * （requireFull 时）超过整串 limit 一律显式报错指路 readChunk，
     * 不静默截断。pending spool 优先（read-your-writes）。
     */
    private WholeRead homeReadWhole(String raw, long limit, boolean requireFull) {
        String hp = homePath(raw);
        Spool spool = pendingWrites.get(hp);
        if (spool != null) {
            return spoolWholeRead(spool, limit, requireFull, hp);
        }
        byte[] cached = readCache.get(hp);
        if (cached != null) {
            if (requireFull && cached.length > limit) {
                throw tooLarge("文件 " + cached.length + " 字节超过整串读取上限 " + limit
                        + "，请用 workspace.readChunk 分片读");
            }
            int take = (int) Math.min(cached.length, limit);
            byte[] part = take == cached.length ? cached
                    : java.util.Arrays.copyOf(cached, take);
            return new WholeRead(part, cached.length > limit);
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        long offset = 0L;
        Long version = null;
        boolean truncated = false;
        while (offset < limit) {
            long chunk = Math.min(
                    org.wwz.ai.domain.agent.adapter.port.HomeFileClient.MAX_READ_LIMIT_BYTES,
                    limit - offset);
            var read = home().read(agentContext.getUserId(), raw, cwd(),
                    org.wwz.ai.domain.agent.adapter.port.HomeFileClient.ReadOptions
                            .bytes(offset, chunk));
            if (!read.exists()) throw new CodeModeExecutionException(
                    CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND, "文件不存在");
            if (read.size() != null && read.size() > limits.getMaxReadBytes()) {
                throw tooLarge("文件 " + read.size() + " 字节超过单文件上限 "
                        + limits.getMaxReadBytes());
            }
            if (requireFull && read.size() != null && read.size() > limit) {
                throw tooLarge("文件 " + read.size() + " 字节超过整串读取上限 " + limit
                        + "，请用 workspace.readChunk 分片读");
            }
            if (version == null) {
                version = read.version();
            }
            byte[] part = read.contentBase64() != null
                    ? Base64.getDecoder().decode(read.contentBase64())
                    : StringUtils.defaultString(read.content())
                            .getBytes(StandardCharsets.UTF_8);
            out.write(part, 0, part.length);
            offset += part.length;
            truncated = read.truncated();
            if (part.length == 0 || !read.truncated()) {
                break;
            }
        }
        byte[] bytes = out.toByteArray();
        if (!truncated) {
            cachePut(hp, bytes);
        }
        baseVersions.putIfAbsent(hp, version == null ? 0L : version);
        return new WholeRead(bytes, truncated);
    }

    private WholeRead spoolWholeRead(Spool spool, long limit, boolean requireFull, String label) {
        if (spool.size > limits.getMaxReadBytes()) {
            throw tooLarge("文件 " + spool.size + " 字节超过单文件上限 "
                    + limits.getMaxReadBytes());
        }
        if (requireFull && spool.size > limit) {
            throw tooLarge("文件 " + spool.size + " 字节超过整串读取上限 " + limit
                    + "，请用 workspace.readChunk 分片读: " + label);
        }
        try {
            int take = (int) Math.min(spool.size, limit);
            return new WholeRead(spool.readSlice(0, take), spool.size > limit);
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "读取待提交内容失败：" + e.getMessage(), e);
        }
    }

    private WholeRead localReadWhole(Path file, long limit, boolean requireFull) {
        Spool spool = pendingWrites.get(file.toAbsolutePath().normalize().toString());
        if (spool != null) {
            return spoolWholeRead(spool, limit, requireFull, agentPath(file));
        }
        try {
            long size = Files.size(file);
            if (size > limits.getMaxReadBytes()) {
                throw tooLarge("文件 " + size + " 字节超过单文件上限 "
                        + limits.getMaxReadBytes());
            }
            if (requireFull && size > limit) {
                throw tooLarge("文件 " + size + " 字节超过整串读取上限 " + limit
                        + "，请用 workspace.readChunk 分片读");
            }
            int take = (int) Math.min(size, limit);
            byte[] bytes = new byte[take];
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                raf.readFully(bytes);
            }
            return new WholeRead(bytes, size > limit);
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "读取文件失败：" + e.getMessage(), e);
        }
    }

    /**
     * 结束批量刷写：逐项 if-match（基线 version vs 当前 stat version）。
     * 执行期间被外部改动/新建的项记冲突并跳过（不静默覆盖），其余项
     * 照常流式落盘登记；冲突由执行器回传模型重读后重试。
     */
    public FlushReport flush() {
        List<String> written = new ArrayList<>();
        List<FlushConflict> conflicts = new ArrayList<>();
        for (Spool spool : new ArrayList<>(pendingWrites.values())) {
            if (spool.homePath != null && home() != null) {
                FlushConflict conflict = homeConflict(spool);
                if (conflict != null) {
                    conflicts.add(conflict);
                    dropPending(spool);
                    continue;
                }
            }
            written.add(commitSpool(spool));
        }
        return new FlushReport(written, conflicts);
    }

    /** 执行结束/失败时丢弃全部未提交 spool（删临时文件），不落盘。 */
    public void discardPendingWrites() {
        for (Spool spool : new ArrayList<>(pendingWrites.values())) {
            spool.discard();
        }
        pendingWrites.clear();
    }

    private void dropPending(Spool spool) {
        pendingWrites.remove(spool.key);
        if (spool.homePath != null) {
            baseVersions.remove(spool.homePath);
            cacheRemove(spool.homePath);
        }
        spool.discard();
    }

    private FlushConflict homeConflict(Spool spool) {
        Long base = baseVersions.get(spool.homePath);
        if (base == null) {
            return null;
        }
        var stat = home().stat(agentContext.getUserId(), spool.homePath, null);
        long current = !stat.exists() ? 0L
                : (stat.version() == null ? -1L : stat.version());
        return current != base
                ? new FlushConflict(spool.homePath, base, current) : null;
    }

    /** 提交单个 spool 并从 pending 移除，返回 Agent 可见路径。调用方先做冲突检查。 */
    private String commitSpool(Spool spool) {
        try {
            spool.closeStream();
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "关闭待提交文件失败：" + e.getMessage(), e);
        }
        String visible;
        if (spool.homePath != null && home() != null) {
            visible = commitHomeSpool(spool);
        } else {
            visible = commitLocalSpool(spool);
        }
        pendingWrites.remove(spool.key);
        return visible;
    }

    private String commitHomeSpool(Spool spool) {
        String hp = spool.homePath;
        String hash = spool.hashHex();
        long maxBytes = Math.min(limits.getMaxWriteBytes(),
                org.wwz.ai.domain.agent.adapter.port.HomeFileClient.MAX_ARTIFACT_BYTES);
        var artifact = home().registerArtifactStream(agentContext.getUserId(), hp,
                spool.file, spool.size,
                "codemode:" + agentContext.getSessionId() + ":" + hp + ":" + hash,
                agentContext.getSessionId(), hash, maxBytes);
        // file_record 确定性 id 幂等重放不重复插入；失败抛错不静默。
        var port = agentContext.getRuntimeDependencies().getOptionalFileRecordPort();
        if (port == null) {
            throw new IllegalStateException("file_record port unavailable: " + hp);
        }
        String captureKey = "codemode:" + agentContext.getSessionId()
                + ":" + hp + ":" + hash;
        String recordId = org.wwz.ai.domain.agent.adapter.port.FileRecordPort
                .deterministicId(agentContext.getUserId() + "|" + captureKey);
        boolean inserted = port.insert(
            org.wwz.ai.domain.agent.adapter.port.FileRecordPort.FileRecord.builder()
                .id(recordId)
                .ownerId(agentContext.getUserId()).purpose("artifact")
                .sessionId(agentContext.getSessionId())
                .name(Path.of(hp).getFileName().toString())
                .homePath(hp).size(spool.size)
                .hash(hash).status("ready").build());
        if (!inserted) {
            var existing = port.findById(recordId);
            if (existing == null
                    || !agentContext.getUserId().equals(existing.getOwnerId())
                    || !hp.equals(existing.getHomePath())
                    || !hash.equals(existing.getHash())
                    || !"ready".equals(existing.getStatus())) {
                throw new IllegalStateException(
                        "file_record replay mismatch: " + hp);
            }
        }
        cacheRemove(hp);
        if (artifact != null && artifact.version() != null) {
            baseVersions.put(hp, artifact.version());
        } else {
            baseVersions.remove(hp);
        }
        spool.discard();
        return hp;
    }

    private String commitLocalSpool(Spool spool) {
        Path target = spool.localTarget;
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try {
                Files.move(spool.file, target,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFailed) {
                Files.move(spool.file, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "提交文件失败：" + e.getMessage(), e);
        }
        String agentPath = agentPath(target);
        WorkspaceFileRegistration.registerLocalFile(agentContext, agentPath, target,
                "Code Mode 生成文件");
        return agentPath;
    }

    public Map<String, Object> readMany(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        List<Object> files = new ArrayList<>();
        Object raw = params.get("paths");
        List<String> paths = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                paths.add(String.valueOf(item));
            }
        }
        long wholeLimit = Math.min(limits.getMaxReadBytes(), MAX_WHOLE_BYTES);
        long totalBytes = 0L;
        if (home() == null) {
            for (String path : paths) {
                Map<String, Object> one = readText(Map.of("path", path));
                totalBytes += String.valueOf(one.get("content"))
                        .getBytes(StandardCharsets.UTF_8).length;
                if (totalBytes > MAX_READ_MANY_TOTAL_BYTES) {
                    throw tooLarge("readMany 总字节超过上限 " + MAX_READ_MANY_TOTAL_BYTES
                            + "，请逐个用 workspace.readChunk 分片读");
                }
                files.add(one);
            }
        } else {
            // 真批量：pending/缓存命中本地取，未命中一次 readBatch HTTP。
            Map<String, byte[]> fetched = new LinkedHashMap<>();
            List<String> missPaths = new ArrayList<>();
            List<String> missHomePaths = new ArrayList<>();
            for (String path : paths) {
                String hp = homePath(path);
                Spool spool = pendingWrites.get(hp);
                if (spool != null) {
                    fetched.put(hp, spoolWholeRead(spool, wholeLimit, true, hp).bytes());
                } else if (readCache.containsKey(hp)) {
                    fetched.put(hp, readCache.get(hp));
                } else if (!missHomePaths.contains(hp)) {
                    missPaths.add(path);
                    missHomePaths.add(hp);
                }
            }
            if (!missHomePaths.isEmpty()) {
                var batch = home().readBatch(agentContext.getUserId(), missHomePaths,
                        null, Math.min(wholeLimit,
                                org.wwz.ai.domain.agent.adapter.port.HomeFileClient
                                        .MAX_READ_LIMIT_BYTES));
                for (int i = 0; i < missHomePaths.size() && i < batch.size(); i++) {
                    var read = batch.get(i);
                    String hp = missHomePaths.get(i);
                    if (!read.exists()) {
                        throw new CodeModeExecutionException(
                                CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND,
                                "文件不存在: " + missPaths.get(i));
                    }
                    if (read.size() != null && read.size() > wholeLimit) {
                        throw tooLarge("文件 " + read.size() + " 字节超过整串读取上限 "
                                + wholeLimit + "，请用 workspace.readChunk 分片读: "
                                + missPaths.get(i));
                    }
                    byte[] bytes;
                    if (read.truncated()) {
                        // 批量单次只拿到协议上限内首片，整串上限内分片读满
                        bytes = homeReadWhole(hp, wholeLimit, true).bytes();
                    } else {
                        bytes = read.contentBase64() != null
                                ? Base64.getDecoder().decode(read.contentBase64())
                                : StringUtils.defaultString(read.content())
                                        .getBytes(StandardCharsets.UTF_8);
                        cachePut(hp, bytes);
                        baseVersions.putIfAbsent(hp,
                                read.version() == null ? 0L : read.version());
                    }
                    fetched.put(hp, bytes);
                }
            }
            for (String path : paths) {
                String hp = homePath(path);
                byte[] bytes = fetched.get(hp);
                totalBytes += bytes.length;
                if (totalBytes > MAX_READ_MANY_TOTAL_BYTES) {
                    throw tooLarge("readMany 总字节超过上限 " + MAX_READ_MANY_TOTAL_BYTES
                            + "，请逐个用 workspace.readChunk 分片读");
                }
                String content = new String(bytes, StandardCharsets.UTF_8);
                Map<String, Object> one = new LinkedHashMap<>();
                one.put("path", hp);
                one.put("content", content);
                one.put("chars", content.length());
                one.put("truncated", false);
                one.put("version", version(bytes));
                one.put("encoding", "UTF-8");
                files.add(one);
            }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("files", files); r.put("count", files.size());
        return r;
    }

    public Map<String, Object> writeMany(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        List<Object> files = new ArrayList<>();
        Object raw = params.get("files");
        if (raw instanceof List<?> list) for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                Map<String, Object> one = new LinkedHashMap<>();
                m.forEach((k, v) -> one.put(String.valueOf(k), v));
                files.add(one.containsKey("base64") ? writeBytes(one) : writeText(one));
            }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("files", files); r.put("count", files.size()); r.put("ok", true);
        return r;
    }

    /** 读文本（整串，上限 {@link #MAX_WHOLE_BYTES}；大文件用 readChunk）。 */
    public Map<String, Object> readText(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        long limit = wholeReadLimit(params);
        int maxChars = intParam(params, "maxChars", 0);
        Path file = null;
        WholeRead read;
        if (home() != null) {
            read = homeReadWhole(requirePath(params), limit, maxChars <= 0);
        } else {
            file = resolvePath(requirePath(params), false);
            read = localReadWhole(file, limit, maxChars <= 0);
        }
        String content = new String(read.bytes(), StandardCharsets.UTF_8);
        boolean truncated = read.truncated();
        if (maxChars > 0 && content.length() > maxChars) {
            content = content.substring(0, maxChars);
            truncated = true;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", file == null ? homePath(requirePath(params)) : agentPath(file));
        result.put("content", content);
        result.put("chars", content.length());
        result.put("truncated", truncated);
        result.put("version", version(read.bytes()));
        result.put("encoding", "UTF-8");
        return result;
    }

    /** 读二进制（整串 Base64，上限 {@link #MAX_WHOLE_BYTES}；大文件用 readChunk）。 */
    public Map<String, Object> readBytes(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        long limit = wholeReadLimit(params);
        Path file = null;
        WholeRead read;
        if (home() != null) {
            read = homeReadWhole(requirePath(params), limit, true);
        } else {
            file = resolvePath(requirePath(params), false);
            read = localReadWhole(file, limit, true);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", file == null ? homePath(requirePath(params)) : agentPath(file));
        result.put("base64", Base64.getEncoder().encodeToString(read.bytes()));
        result.put("bytes", read.bytes().length);
        result.put("version", version(read.bytes()));
        return result;
    }

    /**
     * 分片读：{@code readChunk({path, offset, maxBytes, encoding})}，
     * 单片上限 {@link #MAX_CHUNK_BYTES}，文件上限 maxReadBytes（默认 300MiB）。
     * 返回 {@code {path, offset, bytes, nextOffset, eof, size, encoding, content|base64}}，
     * 循环 offset=nextOffset 直到 eof。文本片边界可能切在多字节字符中间，
     * 二进制/精确字节请用 encoding:"base64"。
     */
    public Map<String, Object> readChunk(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        String rawPath = requirePath(params);
        long offset = longParamAllowZero(params, "offset", 0L);
        if (offset < 0) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "readChunk offset 不能为负: " + offset);
        }
        long maxBytes = longParam(params, "maxBytes", MAX_CHUNK_BYTES);
        if (maxBytes > MAX_CHUNK_BYTES) {
            throw tooLarge("readChunk 单片上限 " + MAX_CHUNK_BYTES + " 字节，请求 "
                    + maxBytes + "；请循环分片读");
        }
        String encoding = params.get("encoding") == null ? "text"
                : String.valueOf(params.get("encoding")).trim().toLowerCase(java.util.Locale.ROOT);
        if (!encoding.equals("text") && !encoding.equals("base64")) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "readChunk encoding 只支持 text/base64: " + encoding);
        }
        if (home() != null) {
            return homeReadChunk(rawPath, offset, maxBytes, encoding);
        }
        return localReadChunk(rawPath, offset, maxBytes, encoding);
    }

    private Map<String, Object> homeReadChunk(String rawPath, long offset,
                                              long maxBytes, String encoding) {
        String hp = homePath(rawPath);
        Spool spool = pendingWrites.get(hp);
        if (spool != null) {
            return spoolReadChunk(spool, hp, offset, maxBytes, encoding);
        }
        var read = home().read(agentContext.getUserId(), rawPath, cwd(),
                org.wwz.ai.domain.agent.adapter.port.HomeFileClient.ReadOptions
                        .bytes(offset, maxBytes));
        if (!read.exists()) {
            throw new CodeModeExecutionException(
                    CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND,
                    "文件不存在: " + rawPath);
        }
        long size = read.size() == null ? -1L : read.size();
        if (size > limits.getMaxReadBytes()) {
            throw tooLarge("文件 " + size + " 字节超过单文件上限 "
                    + limits.getMaxReadBytes() + ": " + rawPath);
        }
        baseVersions.putIfAbsent(hp, read.version() == null ? 0L : read.version());
        long bytesRead = read.bytesRead() != null ? read.bytesRead()
                : (read.contentBase64() != null
                        ? Base64.getDecoder().decode(read.contentBase64()).length
                        : StringUtils.defaultString(read.content())
                                .getBytes(StandardCharsets.UTF_8).length);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", hp);
        result.put("offset", offset);
        result.put("bytes", bytesRead);
        result.put("nextOffset", offset + bytesRead);
        result.put("eof", !read.truncated());
        result.put("size", size);
        if (encoding.equals("base64")) {
            String base64 = read.contentBase64() != null ? read.contentBase64()
                    : Base64.getEncoder().encodeToString(
                            StringUtils.defaultString(read.content())
                                    .getBytes(StandardCharsets.UTF_8));
            result.put("base64", base64);
            result.put("encoding", "base64");
        } else if (read.content() != null) {
            result.put("content", read.content());
            result.put("encoding", StringUtils.defaultIfBlank(read.encoding(), "UTF-8"));
        } else {
            // 非文本文件：不伪装成文本，原样回 Base64 并标明
            result.put("base64", read.contentBase64());
            result.put("encoding", "base64");
        }
        return result;
    }

    private Map<String, Object> localReadChunk(String rawPath, long offset,
                                               long maxBytes, String encoding) {
        Path file = resolvePath(rawPath, false);
        Spool spool = pendingWrites.get(file.toAbsolutePath().normalize().toString());
        if (spool != null) {
            return spoolReadChunk(spool, agentPath(file), offset, maxBytes, encoding);
        }
        long size;
        try {
            size = Files.size(file);
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "读取文件失败：" + e.getMessage(), e);
        }
        if (size > limits.getMaxReadBytes()) {
            throw tooLarge("文件 " + size + " 字节超过单文件上限 "
                    + limits.getMaxReadBytes() + ": " + rawPath);
        }
        int take = (int) Math.max(0L, Math.min(maxBytes, size - offset));
        byte[] part = new byte[take];
        if (take > 0) {
            try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
                raf.seek(offset);
                raf.readFully(part);
            } catch (IOException e) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                        "读取文件失败：" + e.getMessage(), e);
            }
        }
        return chunkResult(agentPath(file), offset, part, size, encoding);
    }

    private Map<String, Object> spoolReadChunk(Spool spool, String visiblePath,
                                               long offset, long maxBytes, String encoding) {
        if (spool.size > limits.getMaxReadBytes()) {
            throw tooLarge("文件 " + spool.size + " 字节超过单文件上限 "
                    + limits.getMaxReadBytes() + ": " + visiblePath);
        }
        int take = (int) Math.max(0L, Math.min(maxBytes, spool.size - offset));
        byte[] part;
        try {
            part = take == 0 ? new byte[0] : spool.readSlice(offset, take);
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "读取待提交内容失败：" + e.getMessage(), e);
        }
        return chunkResult(visiblePath, offset, part, spool.size, encoding);
    }

    private Map<String, Object> chunkResult(String visiblePath, long offset, byte[] part,
                                            long size, String encoding) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", visiblePath);
        result.put("offset", offset);
        result.put("bytes", (long) part.length);
        result.put("nextOffset", offset + part.length);
        result.put("eof", offset + part.length >= size);
        result.put("size", size);
        if (encoding.equals("base64")) {
            result.put("base64", Base64.getEncoder().encodeToString(part));
            result.put("encoding", "base64");
        } else {
            result.put("content", new String(part, StandardCharsets.UTF_8));
            result.put("encoding", "UTF-8");
        }
        return result;
    }

    /** 读 CSV → 结构化 rows（解析在 Java/Python 侧完成；文件上限整串上限）。 */
    public Map<String, Object> readCsv(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        long csvLimit = Math.min(limits.getMaxReadBytes(), MAX_WHOLE_BYTES);
        if (home() != null) {
            String hp = homePath(requirePath(params));
            Spool spool = pendingWrites.get(hp);
            if (spool != null) {
                var report = flush();
                if (report.conflicts().stream().anyMatch(c -> c.path().equals(hp))) {
                    throw new CodeModeExecutionException(
                            CodeModeErrorCode.CODE_MODE_FILE_CONFLICT,
                            "文件在执行期间被外部修改，未覆盖: " + hp);
                }
            }
            var stat = home().stat(agentContext.getUserId(), hp, null);
            if (stat.exists() && stat.size() != null && stat.size() > csvLimit) {
                throw tooLarge("CSV 文件 " + stat.size() + " 字节超过上限 " + csvLimit
                        + "，请用 workspace.readChunk 分片读后自行解析");
            }
            String d = params.get("delimiter") == null ? ","
                    : String.valueOf(params.get("delimiter"));
            int mr = intParam(params, "maxRows", limits.getMaxCsvRows());
            Map<String, Object> parsed = home().parseCsv(agentContext.getUserId(),
                    hp, cwd(), d, mr > 0 ? mr : 100_000, limits.getMaxCsvColumns());
            Map<String, Object> r = new LinkedHashMap<>(parsed);
            r.put("encoding", "UTF-8");
            r.put("delimiter", d);
            return r;
        }
        Path file = resolvePath(requirePath(params), false);
        WholeRead read = localReadWhole(file, csvLimit, true);
        String delimiterRaw = params.get("delimiter") == null ? null : String.valueOf(params.get("delimiter"));
        char delimiter = StringUtils.isBlank(delimiterRaw) ? ',' : delimiterRaw.charAt(0);
        int maxRows = intParam(params, "maxRows", limits.getMaxCsvRows());
        CsvCodec.Table table = CsvCodec.parse(
                CsvCodec.stripBom(new String(read.bytes(), StandardCharsets.UTF_8)),
                delimiter,
                maxRows > 0 ? maxRows : 100_000,
                limits.getMaxCsvColumns());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", agentPath(file));
        result.put("columns", table.columns());
        result.put("rows", table.rows());
        result.put("rowCount", table.rows().size());
        result.put("version", version(read.bytes()));
        result.put("encoding", "UTF-8");
        result.put("delimiter", String.valueOf(delimiter));
        return result;
    }

    /** 写文本（整串，上限 {@link #MAX_WHOLE_BYTES}；大文件用 writeChunk）。 */
    public Map<String, Object> writeText(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        Path file = home() != null ? null : resolvePath(requirePath(params), true);
        Object content = params.get("content");
        if (content == null) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "writeText 需要 content");
        }
        byte[] bytes = String.valueOf(content).getBytes(StandardCharsets.UTF_8);
        return write(params, file, bytes, "writeText");
    }

    /** 写二进制（整串 Base64，上限 {@link #MAX_WHOLE_BYTES}；大文件用 writeChunk）。 */
    public Map<String, Object> writeBytes(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        Path file = home() != null ? null : resolvePath(requirePath(params), true);
        Object base64 = params.get("base64");
        if (base64 == null) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "writeBytes 需要 base64");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(String.valueOf(base64).trim());
        } catch (IllegalArgumentException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "writeBytes 的 base64 非法");
        }
        return write(params, file, bytes, "writeBytes");
    }

    /**
     * 分片写：{@code writeChunk({path, content|base64, offset})} 顺序追加，
     * 单片上限 {@link #MAX_CHUNK_BYTES}，文件上限 maxWriteBytes（默认 300MiB）。
     * offset 必须等于已写字节数（省略=追加）；逐片落 spool 不驻留内存，
     * {@code commitWrite({path})} 或执行结束 flush 时流式落盘登记。
     * 超限显式报错且已写部分不变。
     */
    public Map<String, Object> writeChunk(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        String rawPath = requirePath(params);
        byte[] chunk = chunkBytes(params);
        if (chunk.length > MAX_CHUNK_BYTES) {
            throw tooLarge("writeChunk 单片上限 " + MAX_CHUNK_BYTES + " 字节，本片 "
                    + chunk.length + "；请拆小后分片写");
        }
        boolean homeMode = home() != null;
        String hp = homeMode ? homePath(rawPath) : null;
        Path file = homeMode ? null : resolvePath(rawPath, true);
        String key = homeMode ? hp : file.toAbsolutePath().normalize().toString();
        Spool spool = pendingWrites.get(key);
        long currentSize = spool == null ? 0L : spool.size;
        long offset = params.containsKey("offset")
                ? longParamAllowZero(params, "offset", currentSize) : currentSize;
        if (offset != currentSize) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "writeChunk offset 必须等于已写字节数 " + currentSize
                            + "（顺序追加），收到 " + offset);
        }
        if (currentSize + chunk.length > limits.getMaxWriteBytes()) {
            throw tooLarge("写入后文件将达 " + (currentSize + chunk.length)
                    + " 字节，超过单文件上限 " + limits.getMaxWriteBytes()
                    + "；已写 " + currentSize + " 字节不变");
        }
        if (spool == null) {
            checkExpectedVersion(params, hp, file, null);
            spool = newSpool(key, hp, file);
            pendingWrites.put(key, spool);
            if (homeMode) {
                ensureBaseVersion(hp);
                cacheRemove(hp);
            }
        } else if (params.get("expectedVersion") != null) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "expectedVersion 只在 writeChunk 首片传");
        }
        budget.accountWrite(chunk.length);
        try {
            spool.append(chunk);
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "writeChunk 落盘失败：" + e.getMessage(), e);
        }
        String visible = homeMode ? hp : agentPath(file);
        budget.produced(visible);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", visible);
        result.put("bytes", (long) chunk.length);
        result.put("size", spool.size);
        result.put("ok", true);
        return result;
    }

    /** 提交分片/整写待提交内容：if-match 冲突显式报错且不覆盖外部改动。 */
    public Map<String, Object> commitWrite(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        String rawPath = requirePath(params);
        boolean homeMode = home() != null;
        String hp = homeMode ? homePath(rawPath) : null;
        Path file = homeMode ? null : resolvePath(rawPath, true);
        String key = homeMode ? hp : file.toAbsolutePath().normalize().toString();
        Spool spool = pendingWrites.get(key);
        if (spool == null) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "没有待提交的写入: " + rawPath + "（先 writeChunk/writeText）");
        }
        if (homeMode) {
            FlushConflict conflict = homeConflict(spool);
            if (conflict != null) {
                dropPending(spool);
                throw new CodeModeExecutionException(
                        CodeModeErrorCode.CODE_MODE_FILE_CONFLICT,
                        "文件在执行期间被外部修改，未覆盖: " + hp
                                + "（baseVersion=" + conflict.baseVersion()
                                + ", currentVersion=" + conflict.currentVersion()
                                + "），请重读后重试");
            }
        }
        long size = spool.size;
        String version = "sha256:" + spool.hashHex();
        String visible = commitSpool(spool);
        budget.produced(visible);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", visible);
        result.put("bytes", size);
        result.put("version", version);
        result.put("ok", true);
        return result;
    }

    private byte[] chunkBytes(Map<String, Object> params) {
        boolean hasContent = params.get("content") != null;
        boolean hasBase64 = params.get("base64") != null;
        if (hasContent == hasBase64) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "writeChunk 需要 content 或 base64 二选一");
        }
        if (hasContent) {
            return String.valueOf(params.get("content")).getBytes(StandardCharsets.UTF_8);
        }
        try {
            return Base64.getDecoder().decode(String.valueOf(params.get("base64")).trim());
        } catch (IllegalArgumentException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "writeChunk 的 base64 非法");
        }
    }

    private Spool newSpool(String key, String hp, Path file) {
        try {
            Path spoolFile;
            if (hp != null) {
                spoolFile = Files.createTempFile("codemode-spool-", ".tmp");
            } else {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                spoolFile = Files.createTempFile(
                        parent == null ? Path.of(".") : parent, ".codemode-spool-", ".tmp");
            }
            return new Spool(key, hp, file, spoolFile);
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "创建待提交临时文件失败：" + e.getMessage(), e);
        }
    }

    private void ensureBaseVersion(String hp) {
        if (!baseVersions.containsKey(hp)) {
            var stat = home().stat(agentContext.getUserId(), hp, null);
            baseVersions.put(hp, !stat.exists() ? 0L
                    : (stat.version() == null ? -1L : stat.version()));
        }
    }

    /** 写 CSV（序列化在 Java 侧完成；整串上限同 writeText）。 */
    public Map<String, Object> writeCsv(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        Path file = home() != null ? null : resolvePath(requirePath(params), true);
        List<String> columns = stringList(params.get("columns"));
        List<Map<String, Object>> rows = rowList(params.get("rows"));
        if (columns.isEmpty()) {
            if (rows.isEmpty()) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                        "writeCsv 需要 columns 或非空 rows");
            }
            columns = new ArrayList<>(rows.get(0).keySet());
        }
        if (columns.size() > limits.getMaxCsvColumns()) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_TOO_LARGE,
                    "CSV 列数超过上限 " + limits.getMaxCsvColumns());
        }
        if (rows.size() > limits.getMaxCsvRows()) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_TOO_LARGE,
                    "CSV 行数超过上限 " + limits.getMaxCsvRows());
        }
        String delimiterRaw = params.get("delimiter") == null ? null : String.valueOf(params.get("delimiter"));
        char delimiter = StringUtils.isBlank(delimiterRaw) ? ',' : delimiterRaw.charAt(0);
        byte[] bytes = CsvCodec.serialize(columns, rows, delimiter).getBytes(StandardCharsets.UTF_8);
        return write(params, file, bytes, "writeCsv");
    }

    // ---------- 内部实现 ----------

    private Map<String, Object> beginCall(Map<String, Object> args) {
        budget.beginCall(agentContext);
        return args == null ? new LinkedHashMap<>() : new LinkedHashMap<>(args);
    }

    private Map<String, Object> write(Map<String, Object> params, Path file, byte[] bytes, String method) {
        if (bytes.length > wholeWriteLimit()) {
            throw tooLarge(method + " 整串写入 " + bytes.length + " 字节超过上限 "
                    + wholeWriteLimit() + "，请用 workspace.writeChunk 分片写"
                    + "（单文件上限 " + limits.getMaxWriteBytes() + "）");
        }
        if (home() != null) {
            String hp = homePath(requirePath(params));
            checkExpectedVersion(params, hp, null, pendingWrites.get(hp));
            budget.accountWrite(bytes.length);
            Spool old = pendingWrites.remove(hp);
            if (old != null) {
                old.discard();
            }
            Spool spool = newSpool(hp, hp, null);
            try {
                spool.append(bytes);
            } catch (IOException e) {
                spool.discard();
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                        method + " 落盘失败：" + e.getMessage(), e);
            }
            pendingWrites.put(hp, spool);
            ensureBaseVersion(hp);
            cacheRemove(hp);
            budget.produced(hp);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("path", hp); r.put("bytes", bytes.length);
            r.put("version", version(bytes)); r.put("ok", true);
            return r;
        }
        budget.accountWrite(bytes.length);
        checkVersion(file, params.get("expectedVersion"));
        Spool old = pendingWrites.remove(file.toAbsolutePath().normalize().toString());
        if (old != null) {
            old.discard();
        }
        try {
            atomicWrite(file, bytes);
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    method + " 写入失败：" + e.getMessage(), e);
        }
        String agentPath = agentPath(file);
        budget.produced(agentPath);
        WorkspaceFileRegistration.registerLocalFile(agentContext, agentPath, file, "Code Mode 生成文件");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", agentPath);
        result.put("bytes", bytes.length);
        result.put("version", version(bytes));
        result.put("ok", true);
        return result;
    }

    /**
     * expectedVersion 核对：pending spool 哈希优先；Home 用 stat 索引哈希
     * （不整读大文件），索引无哈希且文件在整串上限内才整读核对，
     * 超限显式报错而不是整读大文件。文件不存在时跳过（与历史语义一致），
     * 外部新建由 flush if-match 兜底。
     */
    private void checkExpectedVersion(Map<String, Object> params, String hp,
                                      Path file, Spool pending) {
        Object expected = params.get("expectedVersion");
        if (expected == null || StringUtils.isBlank(String.valueOf(expected))) {
            return;
        }
        String expectedText = String.valueOf(expected);
        String actual;
        if (pending != null) {
            actual = "sha256:" + pending.hashHex();
        } else if (hp != null) {
            var stat = home().stat(agentContext.getUserId(), hp, null);
            if (!stat.exists()) {
                return;
            }
            if (stat.hash() != null) {
                actual = "sha256:" + stat.hash();
            } else if (stat.size() != null && stat.size() <= MAX_WHOLE_BYTES) {
                actual = version(homeReadWhole(hp, MAX_WHOLE_BYTES, true).bytes());
            } else {
                throw tooLarge("文件过大且无索引哈希，无法核对 expectedVersion；"
                        + "请去掉 expectedVersion，提交时 if-match 仍防外部改动: " + hp);
            }
        } else {
            if (!Files.isRegularFile(file)) {
                return;
            }
            try {
                actual = version(file);
            } catch (IOException e) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                        "读取现有文件失败：" + e.getMessage(), e);
            }
        }
        if (!expectedText.equals(actual)) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_CONFLICT,
                    "文件已被修改：expectedVersion=" + expectedText + "，实际=" + actual);
        }
    }

    /** 临时文件 + 原子替换；失败保留旧文件。 */
    private void atomicWrite(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent == null ? Path.of(".") : parent, ".codemode-", ".tmp");
        try {
            Files.write(temp, bytes);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException atomicFailed) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            if (Files.exists(temp)) {
                try {
                    Files.delete(temp);
                } catch (IOException ignore) {
                    // 忽略清理失败，旧文件仍然完整
                }
            }
        }
    }

    private void checkVersion(Path file, Object expectedVersion) {
        String expected = expectedVersion == null ? null : String.valueOf(expectedVersion).trim();
        if (StringUtils.isBlank(expected)) {
            return;
        }
        Spool pending = pendingWrites.get(file.toAbsolutePath().normalize().toString());
        if (pending != null) {
            String actual = "sha256:" + pending.hashHex();
            if (!expected.equals(actual)) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_CONFLICT,
                        "文件已被修改：expectedVersion=" + expected + "，实际=" + actual);
            }
            return;
        }
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            String actual = version(file);
            if (!expected.equals(actual)) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_CONFLICT,
                        "文件已被修改：expectedVersion=" + expected + "，实际=" + actual);
            }
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "读取现有文件失败：" + e.getMessage(), e);
        }
    }

    /**
     * 解析并校验路径：会话 workspace 内、拒绝宿主绝对路径、拒绝符号链接逃逸。
     */
    private Path resolvePath(String rawPath, boolean write) {
        Path root = workspaceRoot();
        Path candidate;
        try {
            candidate = write
                    ? workspaceService.resolveWritablePath(root, rawPath)
                    : workspaceService.resolveAllowedPath(root, rawPath);
        } catch (WorkspaceAccessException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_CAPABILITY_DENIED, e.getMessage(), e);
        }
        Path normalizedRoot = normalize(root);
        if (!normalize(candidate).startsWith(normalizedRoot)) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_CAPABILITY_DENIED,
                    "路径不在当前会话 workspace 内");
        }
        // 符号链接逃逸：对已存在的部分做 realPath 复查
        Path existing = Files.exists(candidate) ? candidate : candidate.getParent();
        if (existing != null && Files.exists(existing)) {
            try {
                if (!existing.toRealPath().startsWith(normalizedRoot.toRealPath())) {
                    throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_CAPABILITY_DENIED,
                            "路径解析后越出会话 workspace（符号链接）");
                }
            } catch (IOException e) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_CAPABILITY_DENIED,
                        "路径解析失败：" + e.getMessage(), e);
            }
        }
        if (write && Files.isDirectory(candidate)) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                    "写入目标不能是目录");
        }
        if (!write && !Files.isRegularFile(candidate)
                && !pendingWrites.containsKey(candidate.toAbsolutePath().normalize().toString())) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND,
                    "文件不存在");
        }
        return candidate;
    }

    private Path workspaceRoot() {
        if (agentContext != null && agentContext.homePhysicalRoot() != null) {
            return agentContext.homePhysicalRoot();
        }
        String sessionId = agentContext == null ? null : agentContext.getSessionId();
        if (workspaceService == null) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_CAPABILITY_UNAVAILABLE,
                    "workspace 未装配");
        }
        return workspaceService.resolveSessionHomeRoot(sessionId,
                agentContext == null ? null : agentContext.getUserId());
    }

    private static Path normalize(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private String agentPath(Path absolute) {
        if (workspaceService == null) {
            return absolute.getFileName() == null ? "file" : absolute.getFileName().toString();
        }
        try {
            String visible = workspaceService.toAgentVisiblePath(workspaceRoot(), absolute);
            return StringUtils.isBlank(visible) ? absolute.getFileName().toString() : visible;
        } catch (RuntimeException e) {
            return absolute.getFileName() == null ? "file" : absolute.getFileName().toString();
        }
    }

    private static String version(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return formatVersion(digest.digest(bytes == null ? new byte[0] : bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "SHA-256 不可用：" + e.getMessage(), e);
        }
    }

    private static String version(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (java.io.InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return formatVersion(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "SHA-256 不可用：" + e.getMessage(), e);
        }
    }

    private static String formatVersion(byte[] hash) {
        return "sha256:" + HexFormat.of().formatHex(hash);
    }

    private static String requirePath(Map<String, Object> params) {
        Object raw = params.get("path");
        if (raw == null || String.valueOf(raw).isBlank()) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT, "path 不能为空");
        }
        return String.valueOf(raw).trim();
    }

    private static long longParam(Map<String, Object> params, String key, long fallback) {
        Object raw = params.get(key);
        if (raw instanceof Number number && number.longValue() > 0) {
            return number.longValue();
        }
        return fallback;
    }

    private static long longParamAllowZero(Map<String, Object> params, String key, long fallback) {
        Object raw = params.get(key);
        if (raw instanceof Number number) {
            return number.longValue();
        }
        return fallback;
    }

    private static int intParam(Map<String, Object> params, String key, int fallback) {
        Object raw = params.get(key);
        if (raw instanceof Number number && number.intValue() > 0) {
            return number.intValue();
        }
        return fallback;
    }

    @SuppressWarnings("unchecked")
    private static List<String> stringList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> values = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item != null) {
                values.add(String.valueOf(item));
            }
        }
        return values;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rowList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                Map<String, Object> row = new LinkedHashMap<>();
                ((Map<String, Object>) map).forEach((key, value) -> row.put(String.valueOf(key), value));
                rows.add(row);
            } else {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_INVALID_ARGUMENT,
                        "writeCsv 的 rows 必须是对象数组");
            }
        }
        return rows;
    }
}
