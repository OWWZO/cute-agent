package org.wwz.ai.domain.agent.runtime.tool.workspace;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.channels.FileChannel;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Grep 搜索引擎：优先使用随应用打包的原生 ripgrep，不可用时走完整 Java fallback。
 * 两条路径共享过滤、分页和结果模型，对齐 ZCode adapters/fs 的 searchText。
 */
final class WorkspaceTextSearchEngine {

    static final int DEFAULT_GREP_HEAD_LIMIT = 250;
    static final long DEFAULT_GREP_TIMEOUT_MS = 30_000;
    private static final Collator PATH_COLLATOR = Collator.getInstance(Locale.ROOT);

    static final Map<String, List<String>> TYPE_EXTENSION_MAP = Map.ofEntries(
            Map.entry("c", List.of(".c", ".h")),
            Map.entry("cpp", List.of(".cc", ".cpp", ".cxx", ".hpp", ".hh", ".hxx")),
            Map.entry("csharp", List.of(".cs")),
            Map.entry("css", List.of(".css")),
            Map.entry("go", List.of(".go")),
            Map.entry("html", List.of(".html", ".htm")),
            Map.entry("java", List.of(".java")),
            Map.entry("js", List.of(".js", ".jsx", ".mjs", ".cjs")),
            Map.entry("json", List.of(".json", ".jsonc")),
            Map.entry("markdown", List.of(".md", ".markdown")),
            Map.entry("md", List.of(".md", ".markdown")),
            Map.entry("py", List.of(".py")),
            Map.entry("python", List.of(".py")),
            Map.entry("rs", List.of(".rs")),
            Map.entry("rust", List.of(".rs")),
            Map.entry("sh", List.of(".sh", ".bash", ".zsh")),
            Map.entry("ts", List.of(".ts", ".tsx", ".mts", ".cts")),
            Map.entry("tsx", List.of(".tsx")),
            Map.entry("txt", List.of(".txt")),
            Map.entry("yaml", List.of(".yaml", ".yml"))
    );

    private WorkspaceTextSearchEngine() {
    }

    static final class SearchException extends RuntimeException {
        private final String code;

        SearchException(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    static final class SearchControl {
        private final BooleanSupplier cancelled;
        private final long deadlineNanos;

        SearchControl(BooleanSupplier cancelled, long timeoutMs) {
            this.cancelled = cancelled;
            long now = System.nanoTime();
            this.deadlineNanos = now + Math.max(0L, timeoutMs) * 1_000_000L;
        }

        static SearchControl forRun(BooleanSupplier cancelled) {
            return new SearchControl(cancelled,
                    Long.getLong("cute.workspace.grep.timeoutMs", DEFAULT_GREP_TIMEOUT_MS));
        }

        void check() {
            if (cancelled != null && cancelled.getAsBoolean()) {
                throw new SearchException("grep_cancelled", "Grep search was cancelled.");
            }
            if (System.nanoTime() >= deadlineNanos) {
                throw new SearchException("grep_timeout",
                        "Grep search timed out. Narrow the path, pattern, or file filters and retry.");
            }
        }

        long remainingMillis() {
            long remainingNanos = deadlineNanos - System.nanoTime();
            return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
        }
    }

    record Request(Path path,
                   String pattern,
                   String glob,
                   String outputMode,
                   Integer beforeContext,
                   Integer afterContext,
                   Integer context,
                   boolean showLineNumbers,
                   boolean onlyMatching,
                   boolean ignoreCase,
                   String type,
                   Integer headLimit,
                   Integer offset,
                   boolean multiline) {
    }

    record Entry(Path path, Integer lineNumber, String text, boolean matched, Integer count) {
    }

    record Result(Path path,
                  String pattern,
                  String mode,
                  long durationMs,
                  List<Path> files,
                  List<Entry> entries,
                  int numMatches,
                  boolean truncated,
                  Integer appliedLimit,
                  Integer appliedOffset) {
    }

    static Result search(Request request, boolean forceJavaFallback) {
        return search(request, forceJavaFallback, SearchControl.forRun(() -> false));
    }

    static Result search(Request request, boolean forceJavaFallback, SearchControl control) {
        SearchControl effectiveControl = control == null
                ? SearchControl.forRun(() -> false) : control;
        effectiveControl.check();
        String pattern = request.pattern() == null ? "" : request.pattern().trim();
        if (pattern.isEmpty()) {
            throw new SearchException("grep_invalid_pattern", "Grep pattern must not be empty");
        }
        String mode = request.outputMode() == null ? "files_with_matches" : request.outputMode();
        boolean forcedByProperty = "javascript".equalsIgnoreCase(
                System.getProperty("cute.workspace.grep.engine", ""));
        if (!forceJavaFallback && !forcedByProperty) {
            Path ripgrep = BundledRipgrep.locate();
            if (ripgrep != null) {
                try {
                    return searchWithRipgrep(ripgrep, request, mode, effectiveControl);
                } catch (RipgrepRuntimeFailure ignored) {
                    // 打包 rg 运行失败时退回完整 Java fallback。
                }
            }
        }
        return searchWithJava(request, mode, effectiveControl);
    }

    // ------------------------------------------------------------
    // Java fallback：完整移植 ZCode searchTextWithJavaScript
    // ------------------------------------------------------------

    private static Result searchWithJava(Request request, String mode, SearchControl control) {
        control.check();
        long startedAt = System.currentTimeMillis();
        Path path = request.path().toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            throw new SearchException("grep_invalid_path", "Grep search path does not exist: " + path);
        }
        boolean rootIsFile = Files.isRegularFile(path);
        boolean rootIsDirectory = Files.isDirectory(path);
        if (!rootIsFile && !rootIsDirectory) {
            throw new SearchException("grep_invalid_path",
                    "Grep search path must be a file or directory: " + path);
        }
        Pattern regex = compileRegex(request, true);
        List<FileSearchCandidate> candidates = new ArrayList<>();
        Path root = rootIsDirectory ? path : (path.getParent() == null ? path : path.getParent());
        List<GlobFilter> globFilters = compileFallbackGlobFilter(request.glob());
        if (rootIsFile) {
            addCandidate(path, candidates, root, globFilters, request.type());
        } else {
            collectCandidates(path, candidates, globFilters, request.type(), control);
        }
        candidates.sort((left, right) -> comparePaths(left.path, right.path));

        List<Entry> contentEntries = new ArrayList<>();
        List<Entry> countEntries = new ArrayList<>();
        List<FileSearchCandidate> matchingFiles = new ArrayList<>();
        int numMatches = 0;
        Request searchRequest = "content".equals(mode) ? request
                : new Request(request.path(), request.pattern(), request.glob(), request.outputMode(),
                request.beforeContext(), request.afterContext(), request.context(),
                request.showLineNumbers(), false, request.ignoreCase(), request.type(),
                request.headLimit(), request.offset(), request.multiline());

        for (FileSearchCandidate candidate : candidates) {
            control.check();
            String content;
            try {
                content = new String(Files.readAllBytes(candidate.path), StandardCharsets.UTF_8);
            } catch (IOException e) {
                continue;
            }
            control.check();
            if (content.indexOf('\0') >= 0) {
                continue;
            }
            TextSearchResult search = request.multiline()
                    ? searchMultiline(candidate.path, content, regex, searchRequest, control)
                    : searchLines(candidate.path, content, regex, searchRequest, control);
            if (search.matchCount == 0) {
                continue;
            }
            numMatches += search.matchCount;
            matchingFiles.add(candidate);
            if ("content".equals(mode)) {
                contentEntries.addAll(search.entries);
            } else if ("count".equals(mode)) {
                countEntries.add(new Entry(candidate.path, null, null, false, search.matchCount));
            }
        }
        sortByMtime(matchingFiles);
        List<Path> files = matchingFiles.stream().map(candidate -> candidate.path).toList();
        return finishResult(path, pattern(request), mode, startedAt, request, files,
                "content".equals(mode) ? contentEntries : countEntries, numMatches);
    }

    private static String pattern(Request request) {
        return request.pattern() == null ? "" : request.pattern().trim();
    }

    private static void collectCandidates(Path directory, List<FileSearchCandidate> candidates,
                                          List<GlobFilter> globFilters, String type,
                                          SearchControl control) {
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    control.check();
                    if (!dir.equals(directory)
                            && WorkspaceGlobSupport.VCS_DIRECTORIES.contains(dir.getFileName().toString())) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    control.check();
                    if (attrs.isSymbolicLink() || !attrs.isRegularFile()) {
                        return FileVisitResult.CONTINUE;
                    }
                    addCandidate(file, attrs.lastModifiedTime().toMillis(), candidates,
                            directory, globFilters, type);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    control.check();
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (SearchException e) {
            throw e;
        } catch (IOException e) {
            throw new SearchException("grep_io_error", e.getMessage());
        }
    }

    private static void addCandidate(Path file, List<FileSearchCandidate> candidates, Path root,
                                     List<GlobFilter> globFilters, String type) {
        long mtime;
        try {
            mtime = Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            mtime = 0;
        }
        addCandidate(file, mtime, candidates, root, globFilters, type);
    }

    private static void addCandidate(Path file, long mtime, List<FileSearchCandidate> candidates,
                                     Path root, List<GlobFilter> globFilters, String type) {
        String relative = WorkspaceGlobSupport.toPosixRelative(root, file);
        if (!matchesGlobFilters(globFilters, relative, file.getFileName().toString())) {
            return;
        }
        if (type != null && !type.isBlank() && !matchesFileType(file, type)) {
            return;
        }
        candidates.add(new FileSearchCandidate(file, mtime));
    }

    private static List<GlobFilter> compileGlobFilters(String glob) {
        if (glob == null || glob.isBlank()) {
            return List.of();
        }
        List<GlobFilter> filters = new ArrayList<>();
        for (String pattern : splitRipgrepGlobPatterns(glob)) {
            filters.add(new GlobFilter(
                    WorkspaceGlobSupport.compileGlob(pattern),
                    WorkspaceGlobSupport.normalizePattern(pattern)));
        }
        return filters;
    }

    private static List<GlobFilter> compileFallbackGlobFilter(String glob) {
        if (glob == null || glob.isBlank()) {
            return List.of();
        }
        String normalized = WorkspaceGlobSupport.normalizePattern(glob);
        return List.of(new GlobFilter(WorkspaceGlobSupport.compileGlob(glob), normalized));
    }

    private static boolean matchesGlobFilters(List<GlobFilter> filters,
                                              String relativePath, String fileName) {
        if (filters.isEmpty()) {
            return true;
        }
        for (GlobFilter filter : filters) {
            if (WorkspaceGlobSupport.matches(
                    filter.compiled(), filter.normalizedPattern(), relativePath, fileName)) {
                return true;
            }
        }
        return false;
    }

    private static Pattern compileRegex(Request request, boolean javaFallback) {
        int flags = 0;
        if (request.ignoreCase()) {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        }
        if (request.multiline()) {
            flags |= Pattern.DOTALL;
        }
        try {
            return Pattern.compile(pattern(request), flags);
        } catch (Exception e) {
            throw new SearchException("grep_invalid_pattern",
                    "Invalid grep regular expression: " + pattern(request));
        }
    }

    private static TextSearchResult searchLines(Path path, String content, Pattern regex, Request request,
                                                SearchControl control) {
        List<String> lines = splitSearchLines(content);
        if (request.onlyMatching()) {
            return onlyMatchingLines(path, lines, regex, request, control);
        }
        List<Integer> matchingIndexes = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            if ((index & 0xff) == 0) {
                control.check();
            }
            if (regex.matcher(lines.get(index)).find()) {
                matchingIndexes.add(index);
            }
        }
        List<LineRange> ranges = matchingIndexes.stream()
                .map(index -> new LineRange(index, index)).toList();
        Set<Integer> matchedLines = Set.copyOf(matchingIndexes);
        List<Entry> entries = new ArrayList<>();
        for (int lineIndex : contextLineIndexes(lines.size(), ranges, request)) {
            entries.add(new Entry(path, lineIndex + 1, lines.get(lineIndex), matchedLines.contains(lineIndex), null));
        }
        return new TextSearchResult(matchingIndexes.size(), entries);
    }

    private static TextSearchResult searchMultiline(Path path, String content, Pattern regex, Request request,
                                                    SearchControl control) {
        control.check();
        List<String> lines = splitSearchLines(content);
        if (request.onlyMatching()) {
            return onlyMatchingMultiline(path, content, regex, request, lines, control);
        }
        List<Entry> entries = new ArrayList<>();
        int matchCount = 0;
        Matcher matcher = regex.matcher(content);
        int searchFrom = 0;
        while (searchFrom <= content.length() && matcher.find(searchFrom)) {
            control.check();
            int index = matcher.start();
            int lineNumber = lineNumberForIndex(content, index);
            String text = matcher.group();
            int newline = firstLineBreak(text);
            if (newline >= 0) {
                text = text.substring(0, newline);
            }
            entries.add(new Entry(path, lineNumber, text, true, null));
            matchCount++;
            searchFrom = matcher.end() > matcher.start() ? matcher.end() : matcher.start() + 1;
        }
        return new TextSearchResult(matchCount, entries);
    }

    private static TextSearchResult onlyMatchingLines(Path path, List<String> lines, Pattern regex,
                                                       Request request, SearchControl control) {
        Map<Integer, List<Entry>> entriesByLine = new HashMap<>();
        for (int lineIndex = 0; lineIndex < lines.size(); lineIndex++) {
            if ((lineIndex & 0xff) == 0) {
                control.check();
            }
            String line = lines.get(lineIndex);
            Matcher matcher = regex.matcher(line);
            List<Entry> entries = new ArrayList<>();
            int position = 0;
            while (position <= line.length() && matcher.find(position)) {
                control.check();
                entries.addAll(createOnlyMatchingEntries(path, lineIndex + 1, matcher.group()));
                position = matcher.end() > matcher.start() ? matcher.end() : matcher.start() + 1;
            }
            if (!entries.isEmpty()) {
                entriesByLine.put(lineIndex, entries);
            }
        }
        List<LineRange> ranges = entriesByLine.keySet().stream()
                .sorted().map(index -> new LineRange(index, index)).toList();
        Set<Integer> matchedLineIndexes = new LinkedHashSet<>();
        for (LineRange range : ranges) {
            for (int index = range.start; index <= range.end; index++) {
                matchedLineIndexes.add(index);
            }
        }
        List<Entry> entries = new ArrayList<>();
        for (int lineIndex : contextLineIndexes(lines.size(), ranges, request)) {
            List<Entry> matchedEntries = entriesByLine.get(lineIndex);
            if (matchedEntries != null) {
                entries.addAll(matchedEntries);
                continue;
            }
            if (matchedLineIndexes.contains(lineIndex)) {
                continue;
            }
            entries.add(new Entry(path, lineIndex + 1, lines.get(lineIndex), false, null));
        }
        return new TextSearchResult(entriesByLine.size(), entries);
    }

    private static TextSearchResult onlyMatchingMultiline(Path path, String content, Pattern regex,
                                                           Request request, List<String> lines,
                                                           SearchControl control) {
        Map<Integer, List<Entry>> entriesByLine = new HashMap<>();
        List<LineRange> ranges = new ArrayList<>();
        int matchCount = 0;
        Matcher matcher = regex.matcher(content);
        int searchFrom = 0;
        while (searchFrom <= content.length() && matcher.find(searchFrom)) {
            control.check();
            int matchIndex = matcher.start();
            int startLineNumber = lineNumberForIndex(content, matchIndex);
            for (Entry entry : createOnlyMatchingEntries(path, startLineNumber, matcher.group())) {
                int lineIndex = (entry.lineNumber == null ? startLineNumber : entry.lineNumber) - 1;
                entriesByLine.computeIfAbsent(lineIndex, key -> new ArrayList<>()).add(entry);
            }
            int endIndex = Math.max(matchIndex, matcher.end() - 1);
            ranges.add(new LineRange(startLineNumber - 1, lineNumberForIndex(content, endIndex) - 1));
            matchCount++;
            searchFrom = matcher.end() > matcher.start() ? matcher.end() : matcher.start() + 1;
        }
        Set<Integer> matchedLineIndexes = new LinkedHashSet<>();
        for (LineRange range : ranges) {
            for (int index = range.start; index <= range.end; index++) {
                matchedLineIndexes.add(index);
            }
        }
        List<Entry> entries = new ArrayList<>();
        for (int lineIndex : contextLineIndexes(lines.size(), ranges, request)) {
            List<Entry> matchedEntries = entriesByLine.get(lineIndex);
            if (matchedEntries != null) {
                entries.addAll(matchedEntries);
                continue;
            }
            if (matchedLineIndexes.contains(lineIndex)) {
                continue;
            }
            entries.add(new Entry(path, lineIndex + 1, lines.get(lineIndex), false, null));
        }
        return new TextSearchResult(matchCount, entries);
    }

    private static List<Entry> createOnlyMatchingEntries(Path path, Integer lineNumber, String text) {
        if (text == null || text.isEmpty()) {
            List<Entry> entries = new ArrayList<>();
            entries.add(new Entry(path, lineNumber, "", true, null));
            return entries;
        }
        List<Entry> entries = new ArrayList<>();
        String[] parts = text.split("\\r?\\n", -1);
        for (int index = 0; index < parts.length; index++) {
            if (parts[index].isEmpty()) {
                continue;
            }
            Integer entryLine = lineNumber == null ? null : lineNumber + index;
            entries.add(new Entry(path, entryLine, parts[index], true, null));
        }
        return entries;
    }

    private static List<Integer> contextLineIndexes(int lineCount, List<LineRange> ranges, Request request) {
        int context = request.context() == null ? 0 : request.context();
        int before = request.context() != null
                ? context : (request.beforeContext() == null ? 0 : request.beforeContext());
        int after = request.context() != null
                ? context : (request.afterContext() == null ? 0 : request.afterContext());
        TreeSet<Integer> indexes = new TreeSet<>();
        for (LineRange range : ranges) {
            int start = Math.max(0, range.start - before);
            int end = Math.min(lineCount - 1, range.end + after);
            for (int index = start; index <= end; index++) {
                indexes.add(index);
            }
        }
        return new ArrayList<>(indexes);
    }

    private static List<String> splitSearchLines(String content) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        String text = content;
        if (text.endsWith("\r\n")) {
            text = text.substring(0, text.length() - 2);
        } else if (text.endsWith("\n")) {
            text = text.substring(0, text.length() - 1);
        }
        return Arrays.asList(text.split("\\r?\\n", -1));
    }

    private static int firstLineBreak(String text) {
        int newline = text.indexOf('\n');
        if (newline < 0) {
            return -1;
        }
        return newline > 0 && text.charAt(newline - 1) == '\r' ? newline - 1 : newline;
    }

    private static int lineNumberForIndex(String content, int index) {
        int lineNumber = 1;
        for (int cursor = 0; cursor < index && cursor < content.length(); cursor++) {
            if (content.charAt(cursor) == '\n') {
                lineNumber++;
            }
        }
        return lineNumber;
    }

    // ------------------------------------------------------------
    // Ripgrep 主引擎
    // ------------------------------------------------------------

    private static Result searchWithRipgrep(Path ripgrep, Request request, String mode,
                                            SearchControl control) {
        control.check();
        long startedAt = System.currentTimeMillis();
        Path path = request.path().toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            throw new SearchException("grep_invalid_path", "Grep search path does not exist: " + path);
        }
        boolean isDirectory = Files.isDirectory(path);
        if (!isDirectory && !Files.isRegularFile(path)) {
            throw new SearchException("grep_invalid_path",
                    "Grep search path must be a file or directory: " + path);
        }
        Path outputRoot = isDirectory ? path : (path.getParent() == null ? path : path.getParent());
        String target = isDirectory ? "." : path.getFileName().toString();
        List<String> args = new ArrayList<>();
        args.add("--no-config");
        args.add("--hidden");
        args.add("--color");
        args.add("never");
        args.add("--no-heading");
        args.add("--with-filename");
        args.add("--max-columns");
        args.add("500");
        for (String dir : WorkspaceGlobSupport.VCS_DIRECTORIES) {
            args.add("--glob");
            args.add("!" + dir);
            args.add("--glob");
            args.add("!**/" + dir + "/**");
        }
        if (request.multiline()) {
            args.add("-U");
            args.add("--multiline-dotall");
        }
        if (request.ignoreCase()) {
            args.add("-i");
        }
        if ("content".equals(mode)) {
            args.add("--json");
            if (request.onlyMatching()) {
                args.add("--only-matching");
            }
            addContextArgs(args, request);
        } else {
            args.add("-c");
        }
        if (request.glob() != null && !request.glob().isBlank()) {
            for (String pattern : splitRipgrepGlobPatterns(request.glob())) {
                args.add("--glob");
                args.add(pattern);
            }
        }
        if (request.type() != null && !request.type().isBlank()) {
            for (String pattern : fileTypeGlobPatterns(request.type())) {
                args.add("--glob");
                args.add(pattern);
            }
        }
        args.add("-e");
        args.add(pattern(request));
        args.add("--");
        args.add(target);

        ProcessResult processResult = runProcess(ripgrep, args, outputRoot, control);
        if (processResult.code == 2) {
            throw mapRipgrepError(processResult.stderr, path, pattern(request));
        }
        if (processResult.code != 0 && processResult.code != 1) {
            throw new SearchException("grep_io_error",
                    "ripgrep exited with code " + processResult.code + ": "
                            + (processResult.stderr.isBlank() ? "unknown error" : processResult.stderr.trim()));
        }
        List<GlobFilter> globFilters = compileGlobFilters(request.glob());
        ParsedSearch parsed = "content".equals(mode)
                ? parseRipgrepJson(processResult.stdout, outputRoot, request, globFilters)
                : parseRipgrepCount(processResult.stdout, outputRoot, request, globFilters);
        List<FileSearchCandidate> candidates = new ArrayList<>();
        for (Path file : parsed.files) {
            long mtime;
            try {
                mtime = Files.exists(file) ? Files.getLastModifiedTime(file).toMillis() : 0;
            } catch (IOException e) {
                mtime = 0;
            }
            candidates.add(new FileSearchCandidate(file, mtime));
        }
        sortByMtime(candidates);
        List<Path> files = candidates.stream().map(candidate -> candidate.path).toList();
        return finishResult(path, pattern(request), mode, startedAt, request, files,
                "files_with_matches".equals(mode) ? List.of() : parsed.entries, parsed.numMatches);
    }

    private static void addContextArgs(List<String> args, Request request) {
        if (request.context() != null) {
            args.add("-C");
            args.add(String.valueOf(request.context()));
            return;
        }
        if (request.beforeContext() != null) {
            args.add("-B");
            args.add(String.valueOf(request.beforeContext()));
        }
        if (request.afterContext() != null) {
            args.add("-A");
            args.add(String.valueOf(request.afterContext()));
        }
    }

    private static List<String> splitRipgrepGlobPatterns(String glob) {
        List<String> patterns = new ArrayList<>();
        for (String raw : glob.trim().split("\\s+")) {
            if (raw.contains("{") && raw.contains("}")) {
                patterns.add(raw);
                continue;
            }
            for (String part : raw.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    patterns.add(trimmed);
                }
            }
        }
        return patterns;
    }

    private static List<String> fileTypeGlobPatterns(String type) {
        String normalized = normalizeFileType(type);
        if (!normalized.matches("[a-z0-9_+\\-]+")) {
            return List.of();
        }
        List<String> extensions = TYPE_EXTENSION_MAP.getOrDefault(normalized, List.of("." + normalized));
        List<String> patterns = new ArrayList<>();
        for (String extension : extensions) {
            patterns.add("*" + extension);
            patterns.add("**/*" + extension);
        }
        return patterns;
    }

    private static boolean matchesFileType(Path path, String type) {
        String normalized = normalizeFileType(type);
        String fileName = path.getFileName() == null ? "" : path.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        String extension = dot < 0 ? "" : fileName.substring(dot).toLowerCase();
        List<String> known = TYPE_EXTENSION_MAP.get(normalized);
        if (known != null) {
            return known.contains(extension);
        }
        return extension.equals("." + normalized);
    }

    private static String normalizeFileType(String type) {
        String normalized = type.toLowerCase();
        return normalized.startsWith(".") ? normalized.substring(1) : normalized;
    }

    private static ParsedSearch parseRipgrepJson(String stdout, Path outputRoot, Request request,
                                                 List<GlobFilter> globFilters) {
        List<Entry> entries = new ArrayList<>();
        Set<Path> files = new LinkedHashSet<>();
        int numMatches = 0;
        for (String line : splitOutputLines(stdout)) {
            JSONObject event;
            try {
                event = JSON.parseObject(line);
            } catch (Exception e) {
                throw new SearchException("grep_io_error", "Failed to parse ripgrep JSON output");
            }
            if (event == null) {
                continue;
            }
            String type = event.getString("type");
            if (!"match".equals(type) && !"context".equals(type)) {
                continue;
            }
            JSONObject data = event.getJSONObject("data");
            if (data == null) {
                continue;
            }
            JSONObject pathObject = data.getJSONObject("path");
            String rawPath = pathObject == null ? null : pathObject.getString("text");
            if (rawPath == null || rawPath.isEmpty()) {
                continue;
            }
            Path resolved = resolveRipgrepOutputPath(outputRoot, rawPath);
            if (!keepRipgrepPath(resolved, outputRoot, request, globFilters)) {
                continue;
            }
            boolean matched = "match".equals(type);
            if (matched) {
                files.add(resolved);
                numMatches++;
            }
            if (request.onlyMatching() && matched) {
                JSONArray submatches = data.getJSONArray("submatches");
                if (submatches != null && !submatches.isEmpty()) {
                    Integer lineNumber = data.getInteger("line_number");
                    for (int index = 0; index < submatches.size(); index++) {
                        JSONObject submatch = submatches.getJSONObject(index);
                        JSONObject matchObject = submatch == null ? null : submatch.getJSONObject("match");
                        String text = matchObject == null ? "" : matchObject.getString("text");
                        entries.addAll(createOnlyMatchingEntries(resolved, lineNumber, text == null ? "" : text));
                    }
                    continue;
                }
            }
            JSONObject linesObject = data.getJSONObject("lines");
            String text = linesObject == null ? "" : linesObject.getString("text");
            entries.add(new Entry(resolved, data.getInteger("line_number"),
                    stripTrailingLineEnding(text == null ? "" : text), matched, null));
        }
        return new ParsedSearch(entries, new ArrayList<>(files), numMatches);
    }

    private static ParsedSearch parseRipgrepCount(String stdout, Path outputRoot, Request request,
                                                  List<GlobFilter> globFilters) {
        List<Entry> entries = new ArrayList<>();
        Set<Path> files = new LinkedHashSet<>();
        int numMatches = 0;
        for (String line : splitOutputLines(stdout)) {
            int separator = line.lastIndexOf(':');
            if (separator <= 0) {
                continue;
            }
            String rawPath = line.substring(0, separator);
            int count;
            try {
                count = Integer.parseInt(line.substring(separator + 1).trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (count <= 0) {
                continue;
            }
            Path resolved = resolveRipgrepOutputPath(outputRoot, rawPath);
            if (!keepRipgrepPath(resolved, outputRoot, request, globFilters)) {
                continue;
            }
            files.add(resolved);
            numMatches += count;
            entries.add(new Entry(resolved, null, null, false, count));
        }
        return new ParsedSearch(entries, new ArrayList<>(files), numMatches);
    }

    private static boolean keepRipgrepPath(Path path, Path outputRoot, Request request,
                                           List<GlobFilter> globFilters) {
        String relative = WorkspaceGlobSupport.toPosixRelative(outputRoot, path);
        if (!matchesGlobFilters(globFilters, relative, path.getFileName().toString())) {
            return false;
        }
        return request.type() == null || request.type().isBlank() || matchesFileType(path, request.type());
    }

    private static Path resolveRipgrepOutputPath(Path outputRoot, String rawPath) {
        Path raw = Path.of(rawPath);
        if (raw.isAbsolute()) {
            return raw.normalize();
        }
        String withoutLeadingDot = rawPath.startsWith("./") ? rawPath.substring(2) : rawPath;
        return outputRoot.resolve(withoutLeadingDot).normalize();
    }

    private static String stripTrailingLineEnding(String value) {
        if (value.endsWith("\r\n")) {
            return value.substring(0, value.length() - 2);
        }
        if (value.endsWith("\n")) {
            return value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static List<String> splitOutputLines(String stdout) {
        if (stdout == null || stdout.isEmpty()) {
            return List.of();
        }
        String[] parts = stdout.split("\n", -1);
        List<String> lines = new ArrayList<>();
        for (int index = 0; index < parts.length; index++) {
            String line = parts[index];
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            if (!line.isEmpty() || index < parts.length - 1) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static SearchException mapRipgrepError(String stderr, Path path, String pattern) {
        String message = stderr == null || stderr.isBlank()
                ? "ripgrep failed while searching " + path : stderr.trim();
        String normalized = message.toLowerCase();
        if (normalized.contains("regex parse error") || normalized.contains("error parsing regex")
                || normalized.contains("unclosed")) {
            return new SearchException("grep_invalid_pattern",
                    "Invalid grep regular expression: " + pattern);
        }
        if (normalized.contains("permission denied") || normalized.contains("os error 13")) {
            return new SearchException("grep_permission_denied", message);
        }
        if (normalized.contains("no such file") || normalized.contains("os error 2")) {
            return new SearchException("grep_invalid_path", message);
        }
        return new SearchException("grep_io_error", message);
    }

    record ProcessResult(int code, String stdout, String stderr) {
    }

    @FunctionalInterface
    interface ProcessLauncher {
        Process start(ProcessBuilder builder) throws IOException;
    }

    private static ProcessResult runProcess(Path executable, List<String> args, Path workingDirectory,
                                            SearchControl control) {
        return runProcess(executable, args, workingDirectory, control, ProcessBuilder::start);
    }

    static ProcessResult runProcess(Path executable, List<String> args, Path workingDirectory,
                                    SearchControl control, ProcessLauncher launcher) {
        Process process = null;
        StreamCollector out = null;
        StreamCollector err = null;
        Thread outThread = null;
        Thread errThread = null;
        try {
            List<String> command = new ArrayList<>();
            command.add(executable.toAbsolutePath().toString());
            command.addAll(args);
            process = launcher.start(new ProcessBuilder(command)
                    .directory(workingDirectory.toFile()));
            out = new StreamCollector(process.getInputStream());
            err = new StreamCollector(process.getErrorStream());
            outThread = new Thread(out, "cute-rg-stdout");
            errThread = new Thread(err, "cute-rg-stderr");
            outThread.setDaemon(true);
            errThread.setDaemon(true);
            outThread.start();
            errThread.start();
            while (true) {
                control.check();
                long waitMillis = Math.min(50L, Math.max(1L, control.remainingMillis()));
                if (process.waitFor(waitMillis, TimeUnit.MILLISECONDS)) {
                    break;
                }
            }
            outThread.join(2_000);
            errThread.join(2_000);
            return new ProcessResult(process.exitValue(), out.text(), err.text());
        } catch (SearchException e) {
            terminateProcess(process, out, err, outThread, errThread);
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            terminateProcess(process, out, err, outThread, errThread);
            throw new SearchException("grep_cancelled", "Grep search was cancelled.");
        } catch (Exception e) {
            terminateProcess(process, out, err, outThread, errThread);
            throw new RipgrepRuntimeFailure(e);
        }
    }

    private static void terminateProcess(Process process, StreamCollector out, StreamCollector err,
                                         Thread outThread, Thread errThread) {
        if (process != null) {
            process.destroyForcibly();
            try {
                process.waitFor(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (out != null) {
            out.close();
        }
        if (err != null) {
            err.close();
        }
        joinQuietly(outThread);
        joinQuietly(errThread);
    }

    private static void joinQuietly(Thread thread) {
        if (thread == null) {
            return;
        }
        try {
            thread.join(1_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static final class StreamCollector implements Runnable {
        private final InputStream input;
        private final StringBuilder buffer = new StringBuilder();

        StreamCollector(InputStream input) {
            this.input = input;
        }

        @Override
        public void run() {
            try (Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                char[] chunk = new char[8192];
                int read;
                while ((read = reader.read(chunk)) >= 0) {
                    buffer.append(chunk, 0, read);
                }
            } catch (IOException ignored) {
                // 进程被终止时流关闭属于预期路径。
            }
        }

        synchronized String text() {
            return buffer.toString();
        }

        void close() {
            try {
                input.close();
            } catch (IOException ignored) {
                // 清理失败不覆盖取消/超时错误。
            }
        }
    }

    private static final class BundledRipgrep {
        private static final String VERSION = "14.1.1";
        private static final Set<String> SUPPORTED_PLATFORMS = Set.of(
                "windows/x64", "linux/x64", "macos/x64", "macos/arm64");

        private static volatile boolean located;
        private static volatile Path cached;

        static Path locate() {
            if (located) {
                return cached;
            }
            synchronized (BundledRipgrep.class) {
                if (located) {
                    return cached;
                }
                located = true;
                String override = System.getProperty("cute.workspace.rg");
                if (override != null && !override.isBlank()) {
                    Path path = Path.of(override);
                    if (Files.isRegularFile(path)) {
                        cached = path;
                        return cached;
                    }
                }
                String os = System.getProperty("os.name", "").toLowerCase().contains("win") ? "windows"
                        : System.getProperty("os.name", "").toLowerCase().contains("mac") ? "macos" : "linux";
                String arch = System.getProperty("os.arch", "").toLowerCase().contains("aarch64")
                        || System.getProperty("os.arch", "").toLowerCase().contains("arm64") ? "arm64" : "x64";
                String platform = os + "/" + arch;
                if (!SUPPORTED_PLATFORMS.contains(platform)) {
                    return null;
                }
                String fileName = "rg-" + VERSION + ("windows".equals(os) ? ".exe" : "");
                Path dir = Path.of(System.getProperty("java.io.tmpdir", "."),
                        "cute-ripgrep-cache", VERSION, os + "-" + arch);
                Path target = dir.resolve(fileName);
                Properties checksums = loadChecksums();
                String expectedArchiveHash = checksums.getProperty(platform);
                String expectedBinaryHash = checksums.getProperty(platform + ".raw");
                if (expectedArchiveHash == null || expectedBinaryHash == null) {
                    return null;
                }
                try {
                    Files.createDirectories(dir);
                    if (Files.isRegularFile(target) && expectedBinaryHash.equals(sha256Hex(Files.readAllBytes(target)))) {
                        target.toFile().setExecutable(true, false);
                        cached = target;
                        return cached;
                    }
                    String resource = "/tools/ripgrep/" + platform + "/"
                            + ("windows".equals(os) ? "rg.exe.gz" : "rg.gz");
                    byte[] archive;
                    try (InputStream in = BundledRipgrep.class.getResourceAsStream(resource)) {
                        if (in == null) {
                            return null;
                        }
                        archive = in.readAllBytes();
                    }
                    if (!expectedArchiveHash.equals(sha256Hex(archive))) {
                        return null;
                    }
                    Path temp = Files.createTempFile(dir, "rg-", ".tmp");
                    boolean moved = false;
                    try {
                        byte[] extracted = gunzip(archive);
                        if (!expectedBinaryHash.equals(sha256Hex(extracted))) {
                            return null;
                        }
                        Files.write(temp, extracted);
                        try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                            channel.force(true);
                        }
                        try {
                            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                                    StandardCopyOption.REPLACE_EXISTING);
                        } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                        }
                        moved = true;
                    } finally {
                        if (!moved) {
                            Files.deleteIfExists(temp);
                        }
                    }
                    target.toFile().setExecutable(true, false);
                    cached = target;
                    return cached;
                } catch (Exception e) {
                    return null;
                }
            }
        }

        private static Properties loadChecksums() {
            Properties properties = new Properties();
            try (InputStream in = BundledRipgrep.class.getResourceAsStream("/tools/ripgrep/checksums.properties")) {
                if (in != null) {
                    properties.load(in);
                }
            } catch (IOException ignored) {
                return new Properties();
            }
            return properties;
        }

        private static byte[] gunzip(byte[] archive) throws IOException {
            try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(archive));
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                in.transferTo(out);
                return out.toByteArray();
            }
        }

        private static String sha256Hex(byte[] bytes) throws Exception {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        }
    }

    private static final class RipgrepRuntimeFailure extends RuntimeException {
        RipgrepRuntimeFailure(Throwable cause) {
            super(cause);
        }
    }

    static Result finishResult(Path path, String pattern, String mode, long startedAt,
                               Request request, List<Path> files, List<Entry> entries, int numMatches) {
        if ("files_with_matches".equals(mode)) {
            Limited<Path> limited = applyHeadLimit(files, request.headLimit(), request.offset());
            return new Result(path, pattern, mode, Math.max(0, System.currentTimeMillis() - startedAt),
                    limited.items, List.of(), numMatches, limited.truncated,
                    limited.appliedLimit, limited.appliedOffset);
        }
        Limited<Entry> limited = applyHeadLimit(new ArrayList<>(entries), request.headLimit(), request.offset());
        return new Result(path, pattern, mode, Math.max(0, System.currentTimeMillis() - startedAt),
                files, limited.items, numMatches, limited.truncated,
                limited.appliedLimit, limited.appliedOffset);
    }

    private static <T> Limited<T> applyHeadLimit(List<T> items, Integer headLimit, Integer offsetValue) {
        int offset = offsetValue == null ? 0 : Math.max(0, offsetValue);
        if (headLimit != null && headLimit == 0) {
            List<T> sliced = offset >= items.size() ? List.of() : items.subList(offset, items.size());
            return new Limited<>(new ArrayList<>(sliced), false, null, offset > 0 ? offset : null);
        }
        int effectiveLimit = headLimit == null ? DEFAULT_GREP_HEAD_LIMIT : headLimit;
        long end = Math.min(items.size(), (long) offset + effectiveLimit);
        List<T> sliced = offset >= items.size() ? List.of() : items.subList(offset, (int) end);
        boolean truncated = items.size() - offset > effectiveLimit;
        return new Limited<>(new ArrayList<>(sliced), truncated,
                truncated ? effectiveLimit : null, offset > 0 ? offset : null);
    }

    private static void sortByMtime(List<FileSearchCandidate> candidates) {
        candidates.sort((left, right) -> {
            int timeComparison = Long.compare(right.mtimeMs, left.mtimeMs);
            return timeComparison != 0 ? timeComparison : comparePaths(left.path, right.path);
        });
    }

    private static int comparePaths(Path left, Path right) {
        String normalizedLeft = left.toAbsolutePath().normalize().toString().replace('\\', '/');
        String normalizedRight = right.toAbsolutePath().normalize().toString().replace('\\', '/');
        int comparison;
        synchronized (PATH_COLLATOR) {
            comparison = PATH_COLLATOR.compare(normalizedLeft, normalizedRight);
        }
        return comparison != 0 ? comparison : normalizedLeft.compareTo(normalizedRight);
    }

    private record FileSearchCandidate(Path path, long mtimeMs) {
    }

    private record GlobFilter(Pattern compiled, String normalizedPattern) {
    }

    private record LineRange(int start, int end) {
    }

    private record TextSearchResult(int matchCount, List<Entry> entries) {
    }

    private record ParsedSearch(List<Entry> entries, List<Path> files, int numMatches) {
    }

    private record Limited<T>(List<T> items, boolean truncated, Integer appliedLimit, Integer appliedOffset) {
    }
}
