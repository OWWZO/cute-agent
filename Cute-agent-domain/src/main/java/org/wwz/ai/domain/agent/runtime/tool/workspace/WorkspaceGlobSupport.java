package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Glob 匹配与文件遍历：对齐 ZCode searchFiles（全量收集、VCS 跳过、brace、mtime 排序）。
 */
final class WorkspaceGlobSupport {

    static final Set<String> VCS_DIRECTORIES = Set.of(".git", ".svn", ".hg", ".bzr", ".jj", ".sl");
    private static final Collator PATH_COLLATOR = Collator.getInstance(Locale.ROOT);

    record SearchResult(List<Path> files, List<String> relativePaths, boolean truncated) {
    }

    private WorkspaceGlobSupport() {
    }

    static Pattern compileGlob(String pattern) {
        String normalized = pattern.replace('\\', '/').replaceFirst("^\\./", "");
        StringBuilder regex = new StringBuilder("^");
        for (int index = 0; index < normalized.length(); index++) {
            char current = normalized.charAt(index);
            char next = index + 1 < normalized.length() ? normalized.charAt(index + 1) : '\0';
            if (current == '*') {
                if (next == '*') {
                    char afterNext = index + 2 < normalized.length() ? normalized.charAt(index + 2) : '\0';
                    if (afterNext == '/') {
                        regex.append("(?:.*/)?");
                        index += 2;
                    } else {
                        regex.append(".*");
                        index += 1;
                    }
                } else {
                    regex.append("[^/]*");
                }
                continue;
            }
            if (current == '?') {
                regex.append("[^/]");
                continue;
            }
            if (current == '{') {
                int end = normalized.indexOf('}', index + 1);
                if (end > index) {
                    String[] parts = normalized.substring(index + 1, end).split(",", -1);
                    StringBuilder alternation = new StringBuilder();
                    for (int partIndex = 0; partIndex < parts.length; partIndex++) {
                        if (partIndex > 0) {
                            alternation.append('|');
                        }
                        alternation.append(escapeRegexChars(parts[partIndex]));
                    }
                    regex.append("(?:").append(alternation).append(')');
                    index = end;
                    continue;
                }
            }
            regex.append(escapeRegexChar(current));
        }
        regex.append('$');
        try {
            return Pattern.compile(regex.toString());
        } catch (Exception e) {
            throw new WorkspaceAccessException("Invalid glob pattern: " + pattern);
        }
    }

    static boolean matches(Pattern compiled, String normalizedPattern, String relativePath, String fileName) {
        if (compiled.matcher(relativePath).matches()) {
            return true;
        }
        return !normalizedPattern.contains("/") && compiled.matcher(fileName).matches();
    }

    static String normalizePattern(String pattern) {
        return pattern.replace('\\', '/').replaceFirst("^\\./", "");
    }

    static SearchResult search(Path searchRoot, String pattern, int maxResults) throws IOException {
        String normalizedPattern = normalizePattern(pattern);
        Pattern compiled = compileGlob(pattern);
        List<Match> matches = new ArrayList<>();
        Files.walkFileTree(searchRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(searchRoot)) {
                    return FileVisitResult.CONTINUE;
                }
                if (VCS_DIRECTORIES.contains(dir.getFileName().toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isSymbolicLink() || !attrs.isRegularFile()) {
                    return FileVisitResult.CONTINUE;
                }
                String relative = toPosixRelative(searchRoot, file);
                if (matches(compiled, normalizedPattern, relative, file.getFileName().toString())) {
                    matches.add(new Match(file, attrs.lastModifiedTime().toMillis()));
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });

        matches.sort((left, right) -> {
            int timeComparison = Long.compare(right.mtimeMs, left.mtimeMs);
            if (timeComparison != 0) {
                return timeComparison;
            }
            return comparePaths(left.path, right.path);
        });
        boolean truncated = matches.size() > maxResults;
        List<Path> files = new ArrayList<>();
        List<String> relativePaths = new ArrayList<>();
        for (int index = 0; index < Math.min(maxResults, matches.size()); index++) {
            Path file = matches.get(index).path;
            files.add(file);
            relativePaths.add(toPosixRelative(searchRoot, file));
        }
        return new SearchResult(files, relativePaths, truncated);
    }

    static String toPosixRelative(Path root, Path file) {
        return root.toAbsolutePath().normalize().relativize(file.toAbsolutePath().normalize())
                .toString().replace('\\', '/');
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

    private static String escapeRegexChars(String value) {
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            out.append(escapeRegexChar(value.charAt(index)));
        }
        return out.toString();
    }

    private static String escapeRegexChar(char value) {
        if ("\\^$.*+?()[]{}|".indexOf(value) >= 0) {
            return "\\" + value;
        }
        return String.valueOf(value);
    }

    private record Match(Path path, long mtimeMs) {
    }
}
