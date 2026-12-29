package org.wwz.ai.infrastructure.codemode;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeErrorCode;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileRegistration;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;
import org.wwz.ai.types.agent.config.CodeModeProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Code Mode 的 {@code workspace} capability：会话 workspace 内的文件读写与 CSV 处理。
 * <p>
 * 路径安全：只走 {@link WorkspaceService} 解析，解析后<b>再对 realPath 做一次根包含检查</b>
 * （防符号链接逃逸）；对 JS 只回传 Agent 可见的相对路径，不暴露宿主绝对路径。
 * 写入走「临时文件 → 原子替换 → 登记 artifact」，失败时保留旧文件。
 * </p>
 */
public final class WorkspaceCodeCapability {

    private final AgentContext agentContext;
    private final CodeModeExecutionBudget budget;
    private final WorkspaceService workspaceService;
    private final CodeModeProperties.Workspace limits;
    // 阶段3 overlay：单次执行读缓存 + 写缓冲，结束批量刷写登记（5.10）。
    private final java.util.Map<String, byte[]> readCache = new LinkedHashMap<>();
    private final java.util.Map<String, byte[]> writeOverlay = new LinkedHashMap<>();
    // flush if-match 基线：首次读/写时观测到的文件 version（0=当时不存在）。
    // flush 逐项与当前 stat 比对，执行期间外部改动只冲突该项、不静默覆盖。
    private final java.util.Map<String, Long> baseVersions = new LinkedHashMap<>();

    /** flush 逐项结果：written 成功落盘，conflicts 因外部改动跳过（未覆盖）。 */
    public record FlushConflict(String path, Long baseVersion, Long currentVersion) {
    }

    public record FlushReport(List<String> written, List<FlushConflict> conflicts) {
        public boolean hasConflicts() {
            return conflicts != null && !conflicts.isEmpty();
        }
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
    private byte[] homeRead(String raw, long maxBytes) {
        String hp = homePath(raw);
        byte[] cached = writeOverlay.getOrDefault(hp, readCache.get(hp));
        if (cached != null) return cached;
        // CodeMode 上限（默认 32MiB）大于 Home 协议单次上限（16MiB）：
        // 按协议上限分片推进 offset 读满 maxBytes，Python 侧单次响应
        // 内存保持有界，不抬高 MAX_LIMIT_BYTES。
        long limit = maxBytes > 0 ? maxBytes : limits.getMaxReadBytes();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        long offset = 0L;
        Long version = null;
        while (offset < limit) {
            long chunk = Math.min(
                    org.wwz.ai.domain.agent.adapter.port.HomeFileClient.MAX_READ_LIMIT_BYTES,
                    limit - offset);
            var read = home().read(agentContext.getUserId(), raw, cwd(),
                    org.wwz.ai.domain.agent.adapter.port.HomeFileClient.ReadOptions
                            .bytes(offset, chunk));
            if (!read.exists()) throw new CodeModeExecutionException(
                    CodeModeErrorCode.CODE_MODE_WORKSPACE_FILE_NOT_FOUND, "文件不存在");
            if (version == null) {
                version = read.version();
            }
            byte[] part = read.contentBase64() != null
                    ? Base64.getDecoder().decode(read.contentBase64())
                    : StringUtils.defaultString(read.content())
                            .getBytes(StandardCharsets.UTF_8);
            out.write(part, 0, part.length);
            offset += part.length;
            if (part.length == 0 || !read.truncated()) {
                break;
            }
        }
        byte[] bytes = out.toByteArray();
        readCache.put(hp, bytes);
        baseVersions.putIfAbsent(hp, version == null ? 0L : version);
        return bytes;
    }
    /**
     * 结束批量刷写：逐项 if-match（基线 version vs 当前 stat version）。
     * 执行期间被外部改动/新建的项记冲突并跳过（不静默覆盖），其余项
     * 照常落盘登记；冲突由执行器回传模型重读后重试。
     */
    public FlushReport flush() {
        var home = home();
        List<String> written = new ArrayList<>();
        List<FlushConflict> conflicts = new ArrayList<>();
        if (home == null || writeOverlay.isEmpty()) {
            return new FlushReport(written, conflicts);
        }
        for (var e : new ArrayList<>(writeOverlay.entrySet())) {
            Long base = baseVersions.get(e.getKey());
            if (base != null) {
                var stat = home.stat(agentContext.getUserId(), e.getKey(), null);
                long current = !stat.exists() ? 0L
                        : (stat.version() == null ? -1L : stat.version());
                if (current != base) {
                    conflicts.add(new FlushConflict(e.getKey(), base, current));
                    continue;
                }
            }
            String hash = version(e.getValue()).substring("sha256:".length());
            home.registerArtifact(agentContext.getUserId(), e.getKey(), e.getValue(),
                    "codemode:" + agentContext.getSessionId() + ":" + e.getKey() + ":" + hash,
                    agentContext.getSessionId(), hash);
            // file_record 确定性 id 幂等重放不重复插入；失败抛错不静默。
            var port = agentContext.getRuntimeDependencies().getOptionalFileRecordPort();
            if (port == null) {
                throw new IllegalStateException("file_record port unavailable: " + e.getKey());
            }
            String captureKey = "codemode:" + agentContext.getSessionId()
                    + ":" + e.getKey() + ":" + hash;
            String recordId = org.wwz.ai.domain.agent.adapter.port.FileRecordPort
                    .deterministicId(agentContext.getUserId() + "|" + captureKey);
            boolean inserted = port.insert(
                org.wwz.ai.domain.agent.adapter.port.FileRecordPort.FileRecord.builder()
                    .id(recordId)
                    .ownerId(agentContext.getUserId()).purpose("artifact")
                    .sessionId(agentContext.getSessionId())
                    .name(Path.of(e.getKey()).getFileName().toString())
                    .homePath(e.getKey()).size((long) e.getValue().length)
                    .hash(hash).status("ready").build());
            if (!inserted) {
                var existing = port.findById(recordId);
                if (existing == null
                        || !agentContext.getUserId().equals(existing.getOwnerId())
                        || !e.getKey().equals(existing.getHomePath())
                        || !hash.equals(existing.getHash())
                        || !"ready".equals(existing.getStatus())) {
                    throw new IllegalStateException(
                            "file_record replay mismatch: " + e.getKey());
                }
            }
            readCache.put(e.getKey(), e.getValue());
            written.add(e.getKey());
        }
        writeOverlay.clear();
        return new FlushReport(written, conflicts);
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
        if (home() == null) {
            for (String path : paths) {
                files.add(readText(Map.of("path", path)));
            }
        } else {
            // 真批量：overlay/缓存命中本地取，未命中一次 readBatch HTTP。
            Map<String, byte[]> fetched = new LinkedHashMap<>();
            List<String> missPaths = new ArrayList<>();
            List<String> missHomePaths = new ArrayList<>();
            for (String path : paths) {
                String hp = homePath(path);
                byte[] cached = writeOverlay.getOrDefault(hp, readCache.get(hp));
                if (cached != null) {
                    fetched.put(hp, cached);
                } else if (!missHomePaths.contains(hp)) {
                    missPaths.add(path);
                    missHomePaths.add(hp);
                }
            }
            if (!missHomePaths.isEmpty()) {
                var batch = home().readBatch(agentContext.getUserId(), missHomePaths,
                        null, Math.min(limits.getMaxReadBytes(),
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
                    byte[] bytes;
                    if (read.truncated()
                            && limits.getMaxReadBytes()
                                    > org.wwz.ai.domain.agent.adapter.port.HomeFileClient
                                            .MAX_READ_LIMIT_BYTES) {
                        // 批量单次只拿到协议上限内首片，超限文件分片读满
                        bytes = homeRead(hp, limits.getMaxReadBytes());
                    } else {
                        bytes = read.contentBase64() != null
                                ? Base64.getDecoder().decode(read.contentBase64())
                                : StringUtils.defaultString(read.content())
                                        .getBytes(StandardCharsets.UTF_8);
                        readCache.put(hp, bytes);
                        baseVersions.putIfAbsent(hp,
                                read.version() == null ? 0L : read.version());
                    }
                    fetched.put(hp, bytes);
                }
            }
            for (String path : paths) {
                String hp = homePath(path);
                byte[] bytes = fetched.get(hp);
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

    public WorkspaceCodeCapability(AgentContext agentContext,
                                   CodeModeExecutionBudget budget,
                                   WorkspaceService workspaceService,
                                   CodeModeProperties.Workspace limits) {
        this.agentContext = agentContext;
        this.budget = budget;
        this.workspaceService = workspaceService;
        this.limits = limits == null ? new CodeModeProperties.Workspace() : limits;
    }

    /** 读文本。 */
    public Map<String, Object> readText(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        long maxBytes = longParam(params, "maxBytes", limits.getMaxReadBytes());
        Path file = null;
        byte[] bytes;
        if (home() != null) {
            bytes = homeRead(requirePath(params), maxBytes);
        } else {
            file = resolvePath(requirePath(params), false);
            bytes = readAllBytes(file, maxBytes);
        }
        int maxChars = intParam(params, "maxChars", 0);
        String content = new String(bytes, StandardCharsets.UTF_8);
        boolean truncated = false;
        if (maxChars > 0 && content.length() > maxChars) {
            content = content.substring(0, maxChars);
            truncated = true;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", file == null ? homePath(requirePath(params)) : agentPath(file));
        result.put("content", content);
        result.put("chars", content.length());
        result.put("truncated", truncated);
        result.put("version", version(bytes));
        result.put("encoding", "UTF-8");
        return result;
    }

    /** 读二进制（JS 侧以 Base64 表示）。 */
    public Map<String, Object> readBytes(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        long maxBytes = longParam(params, "maxBytes", limits.getMaxReadBytes());
        Path file = null;
        byte[] bytes;
        if (home() != null) {
            bytes = homeRead(requirePath(params), maxBytes);
        } else {
            file = resolvePath(requirePath(params), false);
            bytes = readAllBytes(file, maxBytes);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", file == null ? homePath(requirePath(params)) : agentPath(file));
        result.put("base64", Base64.getEncoder().encodeToString(bytes));
        result.put("bytes", bytes.length);
        result.put("version", version(bytes));
        return result;
    }

    /** 读 CSV → 结构化 rows（解析在 Java 侧完成）。 */
    public Map<String, Object> readCsv(Map<String, Object> args) {
        Map<String, Object> params = beginCall(args);
        if (home() != null) {
            String hp = homePath(requirePath(params));
            if (writeOverlay.containsKey(hp)) {
                var report = flush();
                if (report.conflicts().stream().anyMatch(c -> c.path().equals(hp))) {
                    throw new CodeModeExecutionException(
                            CodeModeErrorCode.CODE_MODE_FILE_CONFLICT,
                            "文件在执行期间被外部修改，未覆盖: " + hp);
                }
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
        byte[] bytes = readAllBytes(file, limits.getMaxReadBytes());
        String delimiterRaw = params.get("delimiter") == null ? null : String.valueOf(params.get("delimiter"));
        char delimiter = StringUtils.isBlank(delimiterRaw) ? ',' : delimiterRaw.charAt(0);
        int maxRows = intParam(params, "maxRows", limits.getMaxCsvRows());
        CsvCodec.Table table = CsvCodec.parse(
                CsvCodec.stripBom(new String(bytes, StandardCharsets.UTF_8)),
                delimiter,
                maxRows > 0 ? maxRows : 100_000,
                limits.getMaxCsvColumns());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", agentPath(file));
        result.put("columns", table.columns());
        result.put("rows", table.rows());
        result.put("rowCount", table.rows().size());
        result.put("version", version(bytes));
        result.put("encoding", "UTF-8");
        result.put("delimiter", String.valueOf(delimiter));
        return result;
    }

    /** 写文本（原子替换 + artifact 登记）。 */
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

    /** 写二进制（Base64 入参）。 */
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

    /** 写 CSV（序列化在 Java 侧完成）。 */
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
        if (home() != null) {
            if (bytes.length > limits.getMaxWriteBytes()) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_TOO_LARGE,
                        "写入字节数超过单文件上限 " + limits.getMaxWriteBytes());
            }
            budget.accountWrite(bytes.length);
            String hp = homePath(requirePath(params));
            Object expected = params.get("expectedVersion");
            if (expected != null && StringUtils.isNotBlank(String.valueOf(expected))) {
                byte[] current = writeOverlay.getOrDefault(hp, readCache.get(hp));
                if (current == null) {
                    // 未读先写带 expectedVersion：先取当前内容核对并建基线，
                    // 不能拿写时现状当基线把外部改动误判为未改。
                    try {
                        current = homeRead(requirePath(params), limits.getMaxReadBytes());
                    } catch (CodeModeExecutionException notFound) {
                        current = null;
                    }
                }
                if (current != null && !String.valueOf(expected).equals(version(current))) {
                    throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_CONFLICT,
                            "文件已被修改");
                }
            }
            if (!baseVersions.containsKey(hp) && !writeOverlay.containsKey(hp)) {
                var stat = home().stat(agentContext.getUserId(), hp, null);
                baseVersions.put(hp, !stat.exists() ? 0L
                        : (stat.version() == null ? -1L : stat.version()));
            }
            writeOverlay.put(hp, bytes);
            budget.produced(hp);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("path", hp); r.put("bytes", bytes.length);
            r.put("version", version(bytes)); r.put("ok", true);
            return r;
        }
        if (bytes.length > limits.getMaxWriteBytes()) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_TOO_LARGE,
                    "写入字节数超过单文件上限 " + limits.getMaxWriteBytes());
        }
        budget.accountWrite(bytes.length);
        checkVersion(file, params.get("expectedVersion"));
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
        if (StringUtils.isBlank(expected) || !Files.isRegularFile(file)) {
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

    private byte[] readAllBytes(Path file, long maxBytes) {
        long limit = maxBytes > 0 ? maxBytes : limits.getMaxReadBytes();
        try {
            long size = Files.size(file);
            if (size > limit) {
                throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_FILE_TOO_LARGE,
                        "文件超过读取上限 " + limit + " 字节");
            }
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new CodeModeExecutionException(CodeModeErrorCode.CODE_MODE_RUNTIME_ERROR,
                    "读取文件失败：" + e.getMessage(), e);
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
        if (!write && !Files.isRegularFile(candidate)) {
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
                byte[] buffer = new byte[8192];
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
