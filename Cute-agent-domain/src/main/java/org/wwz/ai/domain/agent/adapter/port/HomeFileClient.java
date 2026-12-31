package org.wwz.ai.domain.agent.adapter.port;

import java.util.List;
import java.util.Map;

/**
 * Home 文件服务端口：Java 侧文件访问收敛到此接口，实现走 Python
 * cute-tool {@code POST /v1/home/{stat,list,tree,read,write,edit,glob,grep,mkdir,archive}}。
 * <p>
 * 协议面是 owner + Home 相对逻辑路径：{@code path} 相对 {@code cwd}
 * （cwd 本身相对 Home，默认 {@code workspace}）解析，
 * {@code skills/<name>/...} 为虚拟路径。宿主机绝对路径永不出现在协议里。
 * owner 必须是 {@code [A-Za-z0-9_-]+}，不合规直接报错、不降级乱拼。
 * <p>
 * 并发语义（阶段2）：write/edit 带 {@code ifMatch} 文件 version 做 CAS。
 * write 冲突回 {@code HOME_VERSION_CONFLICT}（409）不盲重试，调用方报错
 * 让 Agent 重读；edit 冲突由 Python 侧重读最新内容重新应用（最多 3 次），
 * 结果 {@code casRetried} 标明发生过重应用，仍冲突时冲突副本路径在
 * 异常 details 的 {@code conflictPath}。{@code idempotencyKey} 防网络
 * 重试重复落盘；{@code sessionId} 只作变更日志来源记账。
 */
public interface HomeFileClient {

    /**
     * Home read 协议单次 limitBytes 上限（16MiB），与 Python
     * {@code cute_tool/home/service.py} 的 {@code MAX_LIMIT_BYTES} 镜像一致。
     * 调用方需要读更多字节时必须按此上限分片（offset 推进），
     * 不得把更大的 limitBytes 直接发给 Python（会被 413 拒绝）。
     */
    long MAX_READ_LIMIT_BYTES = 16L * 1024 * 1024;

    /**
     * 流式 artifact 登记单文件上限（300MiB，CodeMode 单文件上限），与 Python
     * {@code cute_tool/home/transfer.py} 的 {@code MAX_ARTIFACT_BYTES} 镜像一致。
     * 只作用于内部 artifact 登记；用户上传票上限（500MiB）不受影响。
     */
    long MAX_ARTIFACT_BYTES = 300L * 1024 * 1024;

    /** 客户端是否可用（基地址已配置）；不可用时工具层走旧本地路径（过渡期）。 */
    default boolean isAvailable() {
        return true;
    }

    HomeStat stat(String ownerId, String path, String cwd);

    HomeList list(String ownerId, String path, String cwd, String cursor, int limit);

    /** knownVersion 与当前一致时返回 {@code null}（对应 HTTP 304）。 */
    HomeTree tree(String ownerId, String path, String cwd,
                  Integer maxDepth, int maxEntries, Long knownVersion);

    HomeRead read(String ownerId, String path, String cwd, ReadOptions options);

    /**
     * 真批量读（CodeMode readMany）：一次调用读多文件，逐项回
     * {@link HomeRead}（不存在项 {@code exists=false}，不整批失败）。
     * 生产实现走 Python {@code POST /v1/home/read-batch} 一次 HTTP；
     * 默认逐个 read 只作测试替身/旧实现兜底。
     */
    default java.util.List<HomeRead> readBatch(String ownerId, java.util.List<String> paths,
                                              String cwd, long limitBytes) {
        java.util.List<HomeRead> result = new java.util.ArrayList<>();
        for (String path : paths) {
            try {
                result.add(read(ownerId, path, cwd, ReadOptions.bytes(0, limitBytes)));
            } catch (RuntimeException e) {
                result.add(new HomeRead(ownerId, path, false, false, 0L, null, null,
                        null, null, null, null, null, 0L, 0L, false, null, null, null,
                        null, null));
            }
        }
        return result;
    }

    HomeWrite write(String ownerId, String path, String cwd, WriteOptions options);

    HomeEdit edit(String ownerId, String path, String cwd, EditOptions options);

    HomeGlob glob(String ownerId, String pattern, String path, String cwd, int maxResults);

    HomeGrep grep(String ownerId, String pattern, String path, String cwd, GrepOptions options);

    /**
     * 幂等建目录（含父级）：已存在目录不报错（{@code created=false}），
     * 已存在文件报错。Java 直读 Home 迁移第一批起，建
     * Home/workspace/cwd 目录只走此接口，Java 不再本地
     * {@code createDirectories} 用户 Home。
     */
    default HomeMkdir mkdir(String ownerId, String path, String cwd) {
        throw new UnsupportedOperationException("mkdir not implemented");
    }

    /**
     * 整包下载流式 zip：Python 按 owner + Home 相对路径 walk 打包
     * （黑名单与文件面板同口径），Java 只转发流到浏览器，
     * 不本地 walk/copy、不整包进内存。根不存在时 Python 回空 zip。
     */
    default void archive(String ownerId, String path, String cwd,
                         java.io.OutputStream outputStream) throws java.io.IOException {
        throw new UnsupportedOperationException("archive not implemented");
    }

    record HomeMkdir(String ownerId, String path, boolean created,
                     long homeVersion) {
    }

    record Entry(String name, String path, String type, boolean isDir,
                 Long size, Long mtimeMs, Long mtimeNs, String hash,
                 Long version, boolean readonly, Integer depth,
                 Boolean hasChildren, Integer childCount) {

        /** 无子项计数的旧构造（tree/stat 等不带 childCount 的来源）。 */
        public Entry(String name, String path, String type, boolean isDir,
                     Long size, Long mtimeMs, Long mtimeNs, String hash,
                     Long version, boolean readonly, Integer depth) {
            this(name, path, type, isDir, size, mtimeMs, mtimeNs, hash,
                    version, readonly, depth, null, null);
        }
    }

    record HomeStat(String ownerId, String path, boolean exists, String type,
                    boolean isDir, Long size, Long mtimeMs, String hash,
                    Long version, boolean readonly, long homeVersion) {
    }

    record HomeList(String ownerId, String path, boolean readonly,
                    List<Entry> entries, String nextCursor, long homeVersion) {
    }

    record HomeTree(String ownerId, String path, boolean readonly,
                    List<Entry> entries, boolean truncated, long homeVersion) {
    }

    record HomeRead(String ownerId, String path, boolean exists, boolean readonly,
                    long homeVersion, Long size, Long mtimeMs, String hash, Long version,
                    String content, String contentBase64, String encoding,
                    Long offset, Long bytesRead, boolean truncated, Long nextOffset,
                    Integer offsetLine, Integer endLine, Integer totalLines,
                    Integer nextOffsetLine) {
    }

    /** read 参数：字节模式（offset/limitBytes）与行模式（offsetLine/limitLines）二选一。 */
    record ReadOptions(Long offset, Long limitBytes, Integer offsetLine, Integer limitLines) {

        public static ReadOptions bytes(long offset, long limitBytes) {
            return new ReadOptions(offset, limitBytes, null, null);
        }

        public static ReadOptions lines(int offsetLine, int limitLines, long limitBytes) {
            return new ReadOptions(null, limitBytes, offsetLine, limitLines);
        }
    }

    /**
     * write 参数：{@code ifMatch} 为读到的文件 version（0 表示期望不存在，
     * null 表示不校验版本、只靠 Python 写前快照复核竞态）。
     */
    record WriteOptions(String content, Long ifMatch, String idempotencyKey, String sessionId) {
    }

    record HomeWrite(String type, String path, String content, String originalFile,
                     List<Map<String, Object>> structuredPatch, boolean userModified,
                     Long version, String hash, long homeVersion, Long size, Long mtimeMs,
                     String encoding, String lineEndings, boolean hasBom,
                     boolean idempotentReplay) {
    }

    record EditOptions(String oldString, String newString, boolean replaceAll,
                       Long ifMatch, String idempotencyKey, String sessionId) {
    }

    record HomeEdit(String path, String oldString, String newString, String originalFile,
                    List<Map<String, Object>> structuredPatch, boolean userModified,
                    boolean replaceAll, String matchStrategy, Integer matchCandidateCount,
                    Long version, String hash, long homeVersion, Long size, Long mtimeMs,
                    String encoding, String lineEndings, boolean hasBom,
                    int attempts, boolean casRetried, boolean idempotentReplay) {
    }

    /** filenames 为 Home 逻辑路径，调用方换算为 Agent 可见路径。 */
    record HomeGlob(long durationMs, int numFiles, List<String> filenames,
                    boolean truncated, String pattern, String path, long homeVersion) {
    }


    // ---- 阶段3：写路径记账与直连传输（5.7/5.8） --------------------

    /** 服务端生成物上传登记（CLI/生图/Canvas/文档）：落位即记账，幂等键 captureId+hash。 */
    default HomeArtifact registerArtifact(String ownerId, String homePath, byte[] content,
                                          String captureId, String sessionId, String hash) {
        throw new UnsupportedOperationException("registerArtifact not implemented");
    }

    /**
     * 流式 artifact 登记（CodeMode 大文件）：内容在本地 spool 文件里，
     * 实现必须逐块发送、不得整文件读进内存；{@code maxBytes} 为本次
     * 登记的字节上限（不超过 {@link #MAX_ARTIFACT_BYTES}），Python 侧
     * 超限 413 并删残片。默认实现只作测试替身兜底（整读转调
     * {@link #registerArtifact}），生产实现必须覆盖为真流式。
     */
    default HomeArtifact registerArtifactStream(String ownerId, String homePath,
                                                java.nio.file.Path file, long size,
                                                String captureId, String sessionId,
                                                String hash, long maxBytes) {
        try {
            return registerArtifact(ownerId, homePath,
                    java.nio.file.Files.readAllBytes(file), captureId, sessionId, hash);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("read spool file failed: " + file, e);
        }
    }

    /**
     * 流式 artifact 登记（owner + Home 相对路径，Java 直读 Home 迁移第二批）：
     * 内容以 {@link java.io.InputStream} 逐块直传 Python，Java 不写临时文件、
     * 不整包进内存；Python 边收边落 staging、算哈希、原子落位并记账
     * {@code home_file}/{@code home_change}，返回 homePath/size/hash。
     * {@code maxBytes} 为本次上限（不超过 {@link #MAX_ARTIFACT_BYTES}），
     * 超限显式 413（{@code HOME_UPLOAD_TOO_LARGE}）且不留半成品文件。
     * {@code ifAbsent=true} 时目标已存在且内容不同回 409
     * （{@code HOME_ARTIFACT_EXISTS}）不静默覆盖，同哈希重放仍成功。
     * 调用方负责关闭 {@code content}。默认实现只作测试替身兜底
     * （限长整读转调 {@link #registerArtifact}），生产实现必须覆盖为真流式。
     */
    default HomeArtifact registerArtifactStream(String ownerId, String homePath,
                                                java.io.InputStream content,
                                                String captureId, String sessionId,
                                                long maxBytes, boolean ifAbsent) {
        if (maxBytes <= 0 || maxBytes > MAX_ARTIFACT_BYTES) {
            throw new HomeClientException(413, "HOME_UPLOAD_TOO_LARGE",
                    "maxBytes " + maxBytes + " exceeds max " + MAX_ARTIFACT_BYTES);
        }
        if (ifAbsent) {
            HomeStat existing = stat(ownerId, homePath, "");
            if (existing != null && existing.exists()) {
                throw new HomeClientException(409, "HOME_ARTIFACT_EXISTS",
                        "artifact already exists: " + homePath);
            }
        }
        try {
            byte[] bytes = content.readNBytes((int) Math.min(maxBytes + 1, Integer.MAX_VALUE));
            if (bytes.length > maxBytes) {
                throw new HomeClientException(413, "HOME_UPLOAD_TOO_LARGE",
                        "artifact exceeds " + maxBytes + " bytes limit: " + homePath);
            }
            String hash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            return registerArtifact(ownerId, homePath, bytes, captureId, sessionId, hash);
        } catch (java.io.IOException | java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("read artifact stream failed: " + homePath, e);
        }
    }

    /** Java 确认核实：查 Python 索引与磁盘哈希，不信前端。 */
    default HomeVerify verify(String ownerId, String homePath, String hash) {
        throw new UnsupportedOperationException("verify not implemented");
    }

    /** 删除进回收站并记 delete 日志。 */
    default Map<String, Object> delete(String ownerId, String homePath, String sessionId) {
        throw new UnsupportedOperationException("delete not implemented");
    }

    /** 重命名：旧路径 delete + 新路径 upsert 两条日志。 */
    default Map<String, Object> move(String ownerId, String homePath, String destPath,
                                     String sessionId) {
        throw new UnsupportedOperationException("move not implemented");
    }

    /** 外部写对账：磁盘 vs 索引 diff 记账（新增/修改/删除）。 */
    default Map<String, Object> reconcile(String ownerId, String sessionId) {
        throw new UnsupportedOperationException("reconcile not implemented");
    }

    /** 用户技能元数据（Home skills 优先、系统技能回退）。 */
    default List<Map<String, Object>> listSkills(String ownerId) {
        throw new UnsupportedOperationException("listSkills not implemented");
    }

    /** 读 SKILL.md 全文（提示词拼装）。 */
    default Map<String, Object> readSkill(String ownerId, String name) {
        throw new UnsupportedOperationException("readSkill not implemented");
    }

    /** staging 孤儿清理（pending 对账配套）。 */
    default Map<String, Object> cleanupStaging(String ownerId) {
        throw new UnsupportedOperationException("cleanupStaging not implemented");
    }

    /** CSV 解析在 Python，只回 rows（CodeMode 5.10）。 */
    default Map<String, Object> parseCsv(String ownerId, String homePath, String cwd,
                                         String delimiter, int maxRows, int maxColumns) {
        throw new UnsupportedOperationException("parseCsv not implemented");
    }

    /** Skill 包解析预览（直传 Python 解析，不落 Home）。 */
    default Map<String, Object> parseSkillPackage(String ownerId, byte[] content) {
        throw new UnsupportedOperationException("parseSkillPackage not implemented");
    }

    record HomeArtifact(String homePath, String name, Long size, String hash,
                        Long version, long homeVersion, String mimeType,
                        boolean idempotentReplay) {
    }

    record HomeVerify(boolean exists, boolean verified, String homePath, Long size,
                      String hash, Long version, long homeVersion,
                      Map<String, Object> meta) {
    }

    /** grep 参数与 workspace_grep 工具参数同名同义；pattern 不 trim、原样传。 */
    record GrepOptions(String glob, String outputMode, Integer beforeContext,
                       Integer afterContext, Integer context, boolean showLineNumbers,
                       boolean onlyMatching, boolean ignoreCase, String type,
                       Integer headLimit, Integer offset, boolean multiline, int timeoutMs) {
    }

    record GrepEntry(String path, Integer lineNumber, String text, String matched, Integer count) {
    }

    /**
     * grep 结果：content/count 模式的 {@code content} 里路径是 Home 逻辑
     * 路径，调用方须按 entries 重组为 Agent 可见路径，不能原样透传。
     */
    record HomeGrep(String mode, long durationMs, int numFiles, List<String> filenames,
                    List<GrepEntry> entries, String content, Integer numLines,
                    Integer numMatches, boolean truncated, Integer appliedLimit,
                    Integer appliedOffset, String engine, long homeVersion) {
    }
}
