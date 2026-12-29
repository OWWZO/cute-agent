package org.wwz.ai.domain.agent.adapter.port;

import java.util.List;

/**
 * Home 文件服务端口（阶段1只读骨架）：Java 侧文件访问收敛到此接口，
 * 实现走 Python cute-tool {@code POST /v1/home/{stat,list,tree,read}}。
 * <p>
 * 协议面是 owner + Home 相对逻辑路径：{@code path} 相对 {@code cwd}
 * （cwd 本身相对 Home，默认 {@code workspace}）解析，
 * {@code skills/<name>/...} 为虚拟路径。宿主机绝对路径永不出现在协议里。
 * owner 必须是 {@code [A-Za-z0-9_-]+}，不合规直接报错、不降级乱拼。
 */
public interface HomeFileClient {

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

    record Entry(String name, String path, String type, boolean isDir,
                 Long size, Long mtimeMs, Long mtimeNs, String hash,
                 Long version, boolean readonly, Integer depth) {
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
}
