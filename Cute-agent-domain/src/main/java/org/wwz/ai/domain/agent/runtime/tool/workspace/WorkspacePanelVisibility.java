package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Panel/archive visibility mirror of Python {@code denylist.py} +
 * {@code sync_scope.py}: secret names and dependency/build/cache dirs
 * are hidden, never listed, statted, opened, archived, or minted a
 * preview ticket. Python remains the enforcement source for Home API
 * content access; this guards the Java panel and local-disk paths so
 * list/tree/archive share one rule with the E2B sync scope.
 *
 * <p>Skip dirs are judged relative to {@code basePath}: explicitly
 * listing {@code workspace/target} shows its children, while a tree
 * from the root hides the whole {@code target} subtree. Denied names
 * are judged on the full path regardless of base.</p>
 */
public final class WorkspacePanelVisibility {

    private static final Set<String> DENIED_DIRS =
            Set.of(".ssh", ".aws", ".gnupg");
    private static final List<String> DENIED_PATTERNS = List.of(
            ".env*", "*.pem", "*.key", "credentials*", "*secret*",
            "id_rsa*", "id_ed25519*", "id_ecdsa*", "id_dsa*",
            ".netrc", "_netrc", ".git-credentials");
    private static final Set<String> SYNC_SKIP_DIRS = Set.of(
            "node_modules", ".venv", "venv", "target", "__pycache__",
            ".git", ".cache", ".pytest_cache", ".mypy_cache", "dist",
            "build", ".svn", ".hg");
    private static final Set<String> TRANSIENT_FILES =
            Set.of("__last_source__.py", "__code_execution__.py");
    private static final List<String> CUTE_SKIP_PREFIXES = List.of(
            ".cute/tmp", ".cute/trash", ".cute/worktrees");

    private WorkspacePanelVisibility() {
    }

    public static boolean isVisible(String homePath, String basePath) {
        if (homePath == null || homePath.isBlank()) {
            return false;
        }
        String[] parts = homePath.replace('\\', '/').split("/");
        int baseDepth = basePath == null || basePath.isBlank() ? 0
                : basePath.replace('\\', '/').split("/").length;
        for (int i = 0; i < parts.length; i++) {
            String segment = normalizeSegment(parts[i]);
            if (isDeniedSegment(segment)) {
                return false;
            }
            if (i < baseDepth) {
                continue;
            }
            if (SYNC_SKIP_DIRS.contains(segment)
                    || TRANSIENT_FILES.contains(segment)) {
                return false;
            }
        }
        String joined = String.join("/", java.util.Arrays.stream(parts)
                .map(WorkspacePanelVisibility::normalizeSegment).toList());
        for (String prefix : CUTE_SKIP_PREFIXES) {
            if (joined.equals(prefix) || joined.startsWith(prefix + "/")) {
                // Explicit navigation into the prefix itself is allowed
                // only when it is the base; panel roots never show it.
                String base = basePath == null ? ""
                        : basePath.replace('\\', '/');
                if (!joined.equals(base) && !base.startsWith(prefix)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Denied-name check for a single explicit path (stat/open). */
    public static boolean isDenied(String homePath) {
        if (homePath == null || homePath.isBlank()) {
            return false;
        }
        for (String part : homePath.replace('\\', '/').split("/")) {
            if (isDeniedSegment(normalizeSegment(part))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDeniedSegment(String segment) {
        return DENIED_DIRS.contains(segment)
                || DENIED_PATTERNS.stream()
                        .anyMatch(pattern -> globMatch(segment, pattern));
    }

    private static String normalizeSegment(String segment) {
        String text = segment == null ? "" : segment;
        int colon = text.indexOf(':');
        if (colon >= 0) {
            text = text.substring(0, colon);
        }
        int end = text.length();
        while (end > 0 && (text.charAt(end - 1) == ' '
                || text.charAt(end - 1) == '.')) {
            end--;
        }
        return text.substring(0, end).toLowerCase(Locale.ROOT);
    }

    private static boolean globMatch(String value, String pattern) {
        if (pattern.startsWith("*") && pattern.endsWith("*")
                && pattern.length() > 2) {
            return value.contains(
                    pattern.substring(1, pattern.length() - 1));
        }
        if (pattern.startsWith("*")) {
            return value.endsWith(pattern.substring(1));
        }
        if (pattern.endsWith("*")) {
            return value.startsWith(pattern.substring(0, pattern.length() - 1));
        }
        return value.equals(pattern);
    }
}
