package org.wwz.ai.test.support;

import org.wwz.ai.domain.agent.adapter.port.HomeClientException;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 测试用 Home 文件服务替身：homeData/<owner>/home + cwd 相对解析，
 * 语义对齐 Python Home API 的工具面（stat/tree/read/write/edit/glob/grep）。
 * 阶段6本地工具链删除后，工具测试统一走此替身，不再直读会话工作区。
 */
public final class FsHomeClient implements HomeFileClient {

    private final Path homeData;
    private final Path skillsDir;
    private final Map<String, Long> versions = new ConcurrentHashMap<>();
    private final AtomicLong homeVersion = new AtomicLong(1);

    public FsHomeClient(Path homeData) {
        this(homeData, null);
    }

    /** skillsDir 为系统技能库根（skills/<name>/... 虚拟路径映射到其下）。 */
    public FsHomeClient(Path homeData, Path skillsDir) {
        this.homeData = homeData;
        this.skillsDir = skillsDir;
    }

    private Path home(String ownerId) {
        return homeData.resolve(ownerId).resolve("home");
    }

    private Path resolve(String ownerId, String path, String cwd) {
        if (path != null && (path.startsWith("skills/") || "skills".equals(path))) {
            if (skillsDir == null) {
                throw new HomeClientException(404, "HOME_NOT_FOUND", "skill not found: " + path);
            }
            return skillsDir.resolve(path.substring("skills".length()).replaceFirst("^/", ""))
                    .normalize();
        }
        Path home = home(ownerId);
        Path base = cwd == null || cwd.isBlank() ? home : home.resolve(cwd);
        Path target = path == null || path.isBlank() || ".".equals(path)
                ? base : base.resolve(path);
        target = target.normalize();
        if (!target.startsWith(home)) {
            throw new HomeClientException(400, "HOME_PATH_INVALID",
                    "path escapes Home root: " + path);
        }
        Path cursor = home;
        for (Path part : home.relativize(target)) {
            cursor = cursor.resolve(part);
            if (Files.isSymbolicLink(cursor)) {
                throw new HomeClientException(400, "HOME_PATH_INVALID",
                        "symlink refused: " + path);
            }
        }
        return target;
    }

    private String logical(String ownerId, Path target) {
        if (skillsDir != null && target.startsWith(skillsDir)) {
            return "skills/" + skillsDir.relativize(target).toString().replace('\\', '/');
        }
        Path rel = home(ownerId).relativize(target);
        return rel.toString().replace('\\', '/');
    }

    private Long versionOf(String logical, Path target) {
        Long v = versions.get(logical);
        if (v != null) {
            return v;
        }
        try {
            if (!Files.isRegularFile(target)) {
                return null;
            }
            byte[] bytes = Files.readAllBytes(target);
            return (long) java.util.Arrays.hashCode(bytes) * 31L + bytes.length;
        } catch (Exception e) {
            return null;
        }
    }

    private static List<Map<String, Object>> patch(String original, String updated) {
        if (original == null || original.isEmpty()) {
            return List.of();
        }
        return org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceStructuredPatch
                .create(original, updated == null ? "" : updated);
    }

    private static String globRegex(String glob) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                    out.append(".*");
                    i++;
                    if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') {
                        i++;
                    }
                } else {
                    out.append("[^/]*");
                }
            } else if (c == '?') {
                out.append("[^/]");
            } else {
                out.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return out.toString();
    }

    private long bump(String logical) {
        long version = homeVersion.incrementAndGet();
        versions.put(logical, version);
        return version;
    }

    private void checkIfMatch(String logical, Long ifMatch, boolean exists, Path target) {
        if (ifMatch == null) {
            return;
        }
        Long current = versionOf(logical, target);
        boolean conflict = ifMatch == 0 ? exists : !exists || !ifMatch.equals(current);
        if (conflict) {
            throw new HomeClientException(409, "HOME_VERSION_CONFLICT",
                    "File version conflict: " + logical,
                    Map.of("path", logical, "currentVersion", current == null ? -1 : current));
        }
    }

    private static boolean isVcsPath(Path rel) {
        for (Path part : rel) {
            String name = part.toString();
            if (name.equals(".git") || name.equals(".svn") || name.equals(".hg")
                    || name.equals(".bzr") || name.equals(".jj") || name.equals(".sl")) {
                return true;
            }
        }
        return false;
    }

    @Override
    public HomeStat stat(String ownerId, String path, String cwd) {
        Path target = resolve(ownerId, path, cwd);
        boolean exists = Files.exists(target);
        try {
            String logical = logical(ownerId, target);
            return new HomeStat(ownerId, logical, exists,
                    Files.isDirectory(target) ? "dir" : "file",
                    Files.isDirectory(target),
                    exists && !Files.isDirectory(target) ? Files.size(target) : null,
                    exists ? Files.getLastModifiedTime(target).toMillis() : null,
                    exists && !Files.isDirectory(target) ? sha256Hex(target) : null,
                    versionOf(logical, target), false, homeVersion.get());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public HomeList list(String ownerId, String path, String cwd, String cursor, int limit) {
        HomeTree tree = tree(ownerId, path, cwd, 1, limit, null);
        return new HomeList(ownerId, tree.path(), false, tree.entries(), null, tree.homeVersion());
    }

    @Override
    public HomeTree tree(String ownerId, String path, String cwd,
                         Integer maxDepth, int maxEntries, Long knownVersion) {
        Path dir = resolve(ownerId, path, cwd);
        if (!Files.exists(dir)) {
            throw new HomeClientException(404, "HOME_NOT_FOUND", "path not found");
        }
        if (!Files.isDirectory(dir)) {
            throw new HomeClientException(400, "HOME_NOT_DIR", "path is not a directory");
        }
        List<Entry> entries = new ArrayList<>();
        try (var walk = Files.walk(dir, maxDepth == null ? 2 : maxDepth)) {
            walk.filter(p -> !p.equals(dir)).sorted().forEach(p -> {
                try {
                    entries.add(new Entry(p.getFileName().toString(), logical(ownerId, p),
                            Files.isDirectory(p) ? "dir" : "file", Files.isDirectory(p),
                            Files.isDirectory(p) ? null : Files.size(p),
                            Files.getLastModifiedTime(p).toMillis(), null, null, null,
                            false, dir.relativize(p).getNameCount()));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        boolean truncated = entries.size() > maxEntries;
        return new HomeTree(ownerId, logical(ownerId, dir), false,
                truncated ? entries.subList(0, maxEntries) : entries, truncated,
                homeVersion.get());
    }

    @Override
    public HomeRead read(String ownerId, String path, String cwd, ReadOptions options) {
        Path target = resolve(ownerId, path, cwd);
        String logical = logical(ownerId, target);
        if (!Files.isRegularFile(target)) {
            return new HomeRead(ownerId, logical, false, false, 0L, null, null, null,
                    null, null, null, null, null, null, false, null, null, null, null, null);
        }
        try {
            byte[] all = Files.readAllBytes(target);
            long mtime = Files.getLastModifiedTime(target).toMillis();
            if (options.offsetLine() != null) {
                String text = new String(all, StandardCharsets.UTF_8);
                List<String> lines = text.lines().toList();
                int from = Math.max(1, options.offsetLine());
                int limit = options.limitLines() == null ? lines.size() : options.limitLines();
                int to = Math.min(lines.size(), from + limit - 1);
                String content = from > lines.size() ? ""
                        : String.join("\n", lines.subList(from - 1, to))
                        + (to < lines.size() || text.endsWith("\n") ? "\n" : "");
                boolean truncated = to < lines.size();
                return new HomeRead(ownerId, logical, true, false, homeVersion.get(),
                        (long) all.length, mtime, null, versionOf(logical, target),
                        content, null, "utf-8",
                        null, (long) content.getBytes(StandardCharsets.UTF_8).length,
                        truncated, null, from, Math.max(from, to), lines.size(),
                        truncated ? to + 1 : null);
            }
            long offset = options.offset() == null ? 0 : options.offset();
            long limit = options.limitBytes() == null ? all.length : options.limitBytes();
            int from = (int) Math.min(offset, all.length);
            int to = (int) Math.min(all.length, from + limit);
            byte[] slice = java.util.Arrays.copyOfRange(all, from, to);
            String content;
            String base64 = null;
            try {
                content = new String(slice, StandardCharsets.UTF_8);
                if (!java.util.Arrays.equals(content.getBytes(StandardCharsets.UTF_8), slice)) {
                    throw new IllegalArgumentException("not utf8");
                }
            } catch (RuntimeException e) {
                content = null;
                base64 = Base64.getEncoder().encodeToString(slice);
            }
            return new HomeRead(ownerId, logical, true, false, homeVersion.get(),
                    (long) all.length, mtime, null, versionOf(logical, target),
                    content, base64, base64 == null ? "utf-8" : "base64",
                    offset, (long) slice.length, to < all.length,
                    to < all.length ? (long) to : null, null, null, null, null);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public HomeWrite write(String ownerId, String path, String cwd, WriteOptions options) {
        Path target = resolve(ownerId, path, cwd);
        String logical = logical(ownerId, target);
        boolean exists = Files.exists(target);
        checkIfMatch(logical, options.ifMatch(), exists, target);
        try {
            String original = exists ? Files.readString(target, StandardCharsets.UTF_8) : null;
            String content = options.content();
            if (original != null && original.contains("\r\n")
                    && !content.contains("\r\n")) {
                content = content.replace("\n", "\r\n");
            }
            Files.createDirectories(target.getParent());
            Files.writeString(target, content, StandardCharsets.UTF_8);
            List<Map<String, Object>> patch = patch(original, options.content());
            long version = bump(logical);
            return new HomeWrite(original == null || original.isEmpty() ? "create" : "update",
                    logical, options.content(), original, patch, false,
                    version, null, homeVersion.get(),
                    (long) options.content().getBytes(StandardCharsets.UTF_8).length,
                    Files.getLastModifiedTime(target).toMillis(),
                    "utf-8", "lf", false, false);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public HomeEdit edit(String ownerId, String path, String cwd, EditOptions options) {
        Path target = resolve(ownerId, path, cwd);
        String logical = logical(ownerId, target);
        boolean exists = Files.exists(target);
        checkIfMatch(logical, options.ifMatch(), exists, target);
        if (!exists && !options.oldString().isEmpty()) {
            throw new HomeClientException(400, "FILE_NOT_EXIST",
                    "File does not exist: " + logical);
        }
        try {
            byte[] rawBytes = exists ? Files.readAllBytes(target) : new byte[0];
            boolean hasBom = rawBytes.length >= 3
                    && (rawBytes[0] & 0xFF) == 0xEF && (rawBytes[1] & 0xFF) == 0xBB
                    && (rawBytes[2] & 0xFF) == 0xBF;
            String original = new String(rawBytes, StandardCharsets.UTF_8)
                    .replace("\uFEFF", "");
            boolean crlf = original.contains("\r\n");
            String normalized = original.replace("\r\n", "\n");
            if (!options.oldString().isEmpty() && !normalized.contains(
                    options.oldString().replace("\r\n", "\n"))) {
                throw new HomeClientException(400, "OLD_STRING_NOT_FOUND",
                        "String to replace not found in file.\nString: " + options.oldString());
            }
            String oldNorm = options.oldString().replace("\r\n", "\n");
            if (!oldNorm.isEmpty() && !options.replaceAll()) {
                int first = normalized.indexOf(oldNorm);
                if (first >= 0 && normalized.indexOf(oldNorm, first + 1) >= 0) {
                    throw new HomeClientException(400, "OLD_STRING_NOT_UNIQUE",
                            "String to replace matches multiple locations; use replace_all to replace every match.");
                }
            }
            String newNorm = options.newString().replace("\r\n", "\n");
            String updated = oldNorm.isEmpty() ? newNorm
                    : options.replaceAll()
                    ? normalized.replace(oldNorm, newNorm)
                    : normalized.replaceFirst(Pattern.quote(oldNorm),
                            java.util.regex.Matcher.quoteReplacement(newNorm));
            String onDisk = crlf ? updated.replace("\n", "\r\n") : updated;
            Files.createDirectories(target.getParent());
            byte[] out = onDisk.getBytes(StandardCharsets.UTF_8);
            if (hasBom) {
                byte[] withBom = new byte[out.length + 3];
                withBom[0] = (byte) 0xEF;
                withBom[1] = (byte) 0xBB;
                withBom[2] = (byte) 0xBF;
                System.arraycopy(out, 0, withBom, 3, out.length);
                out = withBom;
            }
            Files.write(target, out);
            long version = bump(logical);
            return new HomeEdit(logical, options.oldString(), options.newString(), normalized,
                    patch(normalized, updated), false, options.replaceAll(), "exact", 1,
                    version, null, homeVersion.get(),
                    (long) updated.getBytes(StandardCharsets.UTF_8).length,
                    Files.getLastModifiedTime(target).toMillis(),
                    "utf-8", crlf ? "crlf" : "lf", hasBom, 1, false, false);
        } catch (HomeClientException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public HomeGlob glob(String ownerId, String pattern, String path, String cwd,
                         int maxResults) {
        Path dir = resolve(ownerId, path, cwd);
        if (!Files.isDirectory(dir)) {
            throw new HomeClientException(400, "HOME_PATH_INVALID",
                    "Glob search path must be a directory: " + logical(ownerId, dir));
        }
        Pattern matcher = Pattern.compile(globRegex(pattern));
        List<String> filenames = new ArrayList<>();
        try (var walk = Files.walk(dir)) {
            walk.filter(Files::isRegularFile)
                    .filter(file -> !isVcsPath(dir.relativize(file)))
                    .sorted().forEach(file -> {
                Path rel = dir.relativize(file);
                String relPosix = rel.toString().replace('\\', '/');
                if (matcher.matcher(relPosix).matches()
                        || matcher.matcher(file.getFileName().toString()).matches()) {
                    filenames.add(logical(ownerId, file));
                }
            });
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        boolean truncated = filenames.size() > maxResults;
        return new HomeGlob(1, filenames.size(),
                truncated ? filenames.subList(0, maxResults) : filenames, truncated,
                pattern, logical(ownerId, dir), homeVersion.get());
    }

    @Override
    public HomeArtifact registerArtifact(String ownerId, String homePath, byte[] content,
                                         String captureId, String sessionId, String hash) {
        Path target = resolve(ownerId, homePath, null);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content);
            long version = bump(logical(ownerId, target));
            // Python 落位前算哈希并回传；替身同口径，hash 参数为空时自算。
            String effectiveHash = hash != null ? hash : java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(content));
            return new HomeArtifact(logical(ownerId, target),
                    target.getFileName().toString(), (long) content.length, effectiveHash,
                    version, homeVersion.get(), null, false);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public Map<String, Object> delete(String ownerId, String homePath, String sessionId) {
        Path target = resolve(ownerId, homePath, null);
        if (!Files.exists(target)) {
            throw new HomeClientException(404, "HOME_NOT_FOUND",
                    "file not found: " + homePath);
        }
        try {
            // Python 删除进 .cute/trash 并记 delete 日志；替身只删文件本体。
            Files.delete(target);
            bump(logical(ownerId, target));
            return Map.of("homePath", logical(ownerId, target),
                    "homeVersion", homeVersion.get());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    public HomeGrep grep(String ownerId, String pattern, String path, String cwd,
                         GrepOptions options) {
        Path dir = resolve(ownerId, path, cwd);
        Pattern regex = Pattern.compile(pattern,
                options.ignoreCase() ? Pattern.CASE_INSENSITIVE : 0);
        List<GrepEntry> entries = new ArrayList<>();
        List<String> filenames = new ArrayList<>();
        List<Path> files = new ArrayList<>();
        try {
            if (Files.isDirectory(dir)) {
                try (var walk = Files.walk(dir)) {
                    walk.filter(Files::isRegularFile).filter(file -> !isVcsPath(dir.relativize(file))).sorted().forEach(files::add);
                }
            } else if (Files.isRegularFile(dir)) {
                files.add(dir);
            }
            for (Path file : files) {
                if (options.glob() != null && !options.glob().isBlank()) {
                    PathMatcher m = FileSystems.getDefault()
                            .getPathMatcher("glob:" + options.glob());
                    if (!m.matches(file.getFileName())
                            && !m.matches(home(ownerId).relativize(file))) {
                        continue;
                    }
                }
                List<String> lines;
                try {
                    lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    continue;
                }
                boolean matchedFile = false;
                for (int i = 0; i < lines.size(); i++) {
                    if (regex.matcher(lines.get(i)).find()) {
                        entries.add(new GrepEntry(logical(ownerId, file), i + 1,
                                lines.get(i), null, null));
                        matchedFile = true;
                    }
                }
                if (matchedFile) {
                    filenames.add(logical(ownerId, file));
                }
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        boolean content = "content".equals(options.outputMode());
        return new HomeGrep(options.outputMode(), 1, filenames.size(),
                content ? List.of() : filenames, entries, null,
                content ? entries.size() : null, entries.size(), false,
                null, null, "fallback", homeVersion.get());
    }

    @Override
    public HomeMkdir mkdir(String ownerId, String path, String cwd) {
        Path target = resolve(ownerId, path, cwd);
        boolean created = !Files.exists(target);
        if (!created && !Files.isDirectory(target)) {
            throw new HomeClientException(400, "HOME_PATH_INVALID",
                    "path exists and is not a directory: " + path);
        }
        try {
            Files.createDirectories(target);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return new HomeMkdir(ownerId, logical(ownerId, target), created,
                homeVersion.get());
    }

    @Override
    public void archive(String ownerId, String path, String cwd,
                        java.io.OutputStream outputStream) throws java.io.IOException {
        Path root = resolve(ownerId, path, cwd);
        try (java.util.zip.ZipOutputStream zip =
                     new java.util.zip.ZipOutputStream(outputStream)) {
            if (!Files.isDirectory(root)) {
                return;
            }
            try (var walk = Files.walk(root)) {
                for (Path file : walk.filter(Files::isRegularFile)
                        .filter(p -> !Files.isSymbolicLink(p)).sorted().toList()) {
                    String entryName = root.relativize(file).toString()
                            .replace('\\', '/');
                    String homePath = logical(ownerId, file);
                    if (!org.wwz.ai.domain.agent.runtime.tool.workspace
                            .WorkspacePanelVisibility.isVisible(homePath, "")) {
                        continue;
                    }
                    zip.putNextEntry(new java.util.zip.ZipEntry(entryName));
                    Files.copy(file, zip);
                    zip.closeEntry();
                }
            }
        }
    }

    @Override
    public Map<String, Object> parseCsv(String ownerId, String homePath, String cwd,
                                        String delimiter, int maxRows, int maxColumns) {
        // homePath 已是 Home 相对逻辑路径，不再叠 cwd（与 Python
        // Home 根相对头解析一致）。
        Path target = resolve(ownerId, homePath, null);
        try {
            String text = Files.readString(target, StandardCharsets.UTF_8)
                    .replace("\uFEFF", "");
            List<String> lines = text.lines().filter(l -> !l.isEmpty()).toList();
            String delim = delimiter == null || delimiter.isEmpty() ? "," : delimiter;
            List<String> columns = lines.isEmpty() ? List.of()
                    : List.of(lines.get(0).split(Pattern.quote(delim), -1));
            List<Map<String, Object>> rows = new ArrayList<>();
            for (int i = 1; i < lines.size() && rows.size() < maxRows; i++) {
                String[] cells = lines.get(i).split(Pattern.quote(delim), -1);
                Map<String, Object> row = new java.util.LinkedHashMap<>();
                for (int c = 0; c < columns.size() && c < maxColumns; c++) {
                    row.put(columns.get(c), c < cells.length ? cells[c] : "");
                }
                rows.add(row);
            }
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            result.put("path", logical(ownerId, target));
            result.put("columns", columns);
            result.put("rows", rows);
            result.put("rowCount", rows.size());
            result.put("version", "sha256:" + sha256Hex(target));
            return result;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static String sha256Hex(Path file) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256")
                            .digest(Files.readAllBytes(file)));
        } catch (Exception e) {
            return null;
        }
    }
}
