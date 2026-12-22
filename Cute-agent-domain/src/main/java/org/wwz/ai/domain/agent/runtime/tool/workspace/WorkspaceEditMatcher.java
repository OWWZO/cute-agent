package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 移植 ZCode edit-matchers.ts 的 8 级匹配策略。
 */
final class WorkspaceEditMatcher {

    private static final double BLOCK_ANCHOR_MIN_SIMILARITY = 0.8;
    private static final String LEFT_SINGLE_CURLY_QUOTE = "\u2018";
    private static final String RIGHT_SINGLE_CURLY_QUOTE = "\u2019";
    private static final String LEFT_DOUBLE_CURLY_QUOTE = "\u201C";
    private static final String RIGHT_DOUBLE_CURLY_QUOTE = "\u201D";
    private static final Set<String> BROAD_MATCHERS = Set.of(
            "line_trimmed", "indentation_flexible", "block_anchor");
    private static final Pattern COLON_PREFIX = Pattern.compile("^\\d+: (.*)$");
    private static final Pattern TAB_PREFIX = Pattern.compile("^\\d+\\t(.*)$");
    private static final Pattern LETTER = Pattern.compile("\\p{L}");

    private WorkspaceEditMatcher() {
    }

    record Result(String status, String actualString, String strategy, int candidateCount) {
        boolean matched() {
            return "matched".equals(status);
        }

        boolean ambiguous() {
            return "ambiguous".equals(status);
        }
    }

    static Result find(String content, String search, boolean replaceAll) {
        List<Candidate> exact = collectSubstringCandidates(content, search);
        if (!exact.isEmpty()) {
            return toResult("exact", exact);
        }
        String[] strategies = {
                "quote_normalized",
                "line_number_prefix_stripped",
                "escape_normalized",
                "unicode_escape_normalized",
                "line_trimmed",
                "indentation_flexible",
                "block_anchor"
        };
        for (String strategy : strategies) {
            if (replaceAll && BROAD_MATCHERS.contains(strategy)) {
                continue;
            }
            List<Candidate> candidates = collect(strategy, content, search);
            if (candidates.isEmpty()) {
                continue;
            }
            return toResult(strategy, candidates);
        }
        return new Result("not_found", null, null, 0);
    }

    static String normalizeReplacementForMatch(String strategy, String newString) {
        return "escape_normalized".equals(strategy) ? unescapeVisibleCharacters(newString) : newString;
    }

    static String preserveQuoteStyle(String oldString, String actualOldString, String newString) {
        if (oldString.equals(actualOldString)) {
            return newString;
        }
        String result = newString;
        if (actualOldString.contains(LEFT_DOUBLE_CURLY_QUOTE)
                || actualOldString.contains(RIGHT_DOUBLE_CURLY_QUOTE)) {
            result = applyCurlyDoubleQuotes(result);
        }
        if (actualOldString.contains(LEFT_SINGLE_CURLY_QUOTE)
                || actualOldString.contains(RIGHT_SINGLE_CURLY_QUOTE)) {
            result = applyCurlySingleQuotes(result);
        }
        return result;
    }

    static int countOccurrences(String content, String needle) {
        if (needle == null || needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int position = 0;
        while (position < content.length()) {
            int index = content.indexOf(needle, position);
            if (index < 0) {
                break;
            }
            count++;
            position = index + needle.length();
        }
        return count;
    }

    private static List<Candidate> collect(String strategy, String content, String search) {
        return switch (strategy) {
            case "exact" -> collectSubstringCandidates(content, search);
            case "quote_normalized" -> collectNormalizedCandidates(content, search,
                    WorkspaceEditMatcher::normalizeQuotes);
            case "line_number_prefix_stripped" -> {
                String stripped = stripReadLineNumberPrefixes(search);
                if (stripped == null || stripped.equals(search)) {
                    yield List.of();
                }
                yield collectSubstringCandidates(content, stripped);
            }
            case "escape_normalized" -> {
                String unescaped = unescapeVisibleCharacters(search);
                if (unescaped.equals(search)) {
                    yield List.of();
                }
                yield collectSubstringCandidates(content, unescaped);
            }
            case "unicode_escape_normalized" -> {
                String unescaped = unescapeUnicodeCharacters(search);
                if (unescaped.equals(search)) {
                    yield List.of();
                }
                yield collectSubstringCandidates(content, unescaped);
            }
            case "line_trimmed" -> collectLineTrimmedCandidates(content, search);
            case "indentation_flexible" -> collectIndentationFlexibleCandidates(content, search);
            case "block_anchor" -> collectBlockAnchorCandidates(content, search);
            default -> List.of();
        };
    }

    private static Result toResult(String strategy, List<Candidate> candidates) {
        Set<String> uniqueValues = new LinkedHashSet<>();
        for (Candidate candidate : candidates) {
            uniqueValues.add(candidate.value);
        }
        if (uniqueValues.size() != 1) {
            return new Result("ambiguous", null, strategy, candidates.size());
        }
        return new Result("matched", uniqueValues.iterator().next(), strategy, candidates.size());
    }

    private static List<Candidate> collectLineTrimmedCandidates(String content, String search) {
        String[] contentLines = content.split("\n", -1);
        String[] searchLines = trimTrailingEmptyLine(search.split("\n", -1));
        if (searchLines.length == 0) {
            return List.of();
        }
        List<Candidate> candidates = new ArrayList<>();
        for (int index = 0; index <= contentLines.length - searchLines.length; index++) {
            boolean allMatch = true;
            for (int offset = 0; offset < searchLines.length; offset++) {
                if (!contentLines[index + offset].trim().equals(searchLines[offset].trim())) {
                    allMatch = false;
                    break;
                }
            }
            if (allMatch) {
                candidates.add(blockCandidate(contentLines, index, searchLines.length));
            }
        }
        return candidates;
    }

    private static List<Candidate> collectIndentationFlexibleCandidates(String content, String search) {
        String[] contentLines = content.split("\n", -1);
        String[] searchLines = trimTrailingEmptyLine(search.split("\n", -1));
        if (searchLines.length < 2) {
            return List.of();
        }
        String normalizedSearch = removeCommonIndent(searchLines);
        List<Candidate> candidates = new ArrayList<>();
        for (int index = 0; index <= contentLines.length - searchLines.length; index++) {
            String[] block = slice(contentLines, index, searchLines.length);
            if (!removeCommonIndent(block).equals(normalizedSearch)) {
                continue;
            }
            candidates.add(blockCandidate(contentLines, index, searchLines.length));
        }
        return candidates;
    }

    private static List<Candidate> collectBlockAnchorCandidates(String content, String search) {
        String[] contentLines = content.split("\n", -1);
        String[] searchLines = trimTrailingEmptyLine(search.split("\n", -1));
        if (searchLines.length < 3) {
            return List.of();
        }
        String first = searchLines[0].trim();
        String last = searchLines[searchLines.length - 1].trim();
        List<Candidate> candidates = new ArrayList<>();
        for (int index = 0; index <= contentLines.length - searchLines.length; index++) {
            String[] block = slice(contentLines, index, searchLines.length);
            if (!block[0].trim().equals(first) || !block[block.length - 1].trim().equals(last)) {
                continue;
            }
            if (averageMiddleSimilarity(block, searchLines) < BLOCK_ANCHOR_MIN_SIMILARITY) {
                continue;
            }
            candidates.add(blockCandidate(contentLines, index, searchLines.length));
        }
        return candidates;
    }

    private static List<Candidate> collectSubstringCandidates(String content, String search) {
        if (search == null || search.isEmpty()) {
            return List.of();
        }
        List<Candidate> candidates = new ArrayList<>();
        int position = 0;
        while (position <= content.length()) {
            int index = content.indexOf(search, position);
            if (index < 0) {
                break;
            }
            candidates.add(new Candidate(search, index));
            position = index + Math.max(search.length(), 1);
        }
        return candidates;
    }

    private static List<Candidate> collectNormalizedCandidates(String content, String search,
                                                              java.util.function.UnaryOperator<String> normalize) {
        String normalizedContent = normalize.apply(content);
        String normalizedSearch = normalize.apply(search);
        List<Candidate> candidates = new ArrayList<>();
        int position = 0;
        while (position <= normalizedContent.length()) {
            int index = normalizedContent.indexOf(normalizedSearch, position);
            if (index < 0) {
                break;
            }
            int end = Math.min(content.length(), index + search.length());
            candidates.add(new Candidate(content.substring(index, end), index));
            position = index + Math.max(normalizedSearch.length(), 1);
        }
        return candidates;
    }

    private static String stripReadLineNumberPrefixes(String search) {
        String[] lines = search.split("\n", -1);
        String[] stripped = new String[lines.length];
        for (int index = 0; index < lines.length; index++) {
            Matcher colon = COLON_PREFIX.matcher(lines[index]);
            if (colon.matches()) {
                stripped[index] = colon.group(1);
                continue;
            }
            Matcher tab = TAB_PREFIX.matcher(lines[index]);
            if (tab.matches()) {
                stripped[index] = tab.group(1);
                continue;
            }
            return null;
        }
        return String.join("\n", stripped);
    }

    private static String unescapeVisibleCharacters(String search) {
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < search.length(); index++) {
            char current = search.charAt(index);
            if (current == '\\' && index + 1 < search.length()) {
                char next = search.charAt(index + 1);
                switch (next) {
                    case 'n' -> {
                        out.append('\n');
                        index++;
                        continue;
                    }
                    case 't' -> {
                        out.append('\t');
                        index++;
                        continue;
                    }
                    case 'r' -> {
                        out.append('\r');
                        index++;
                        continue;
                    }
                    case '"', '\'', '`', '\\', '$' -> {
                        out.append(next);
                        index++;
                        continue;
                    }
                    default -> {
                    }
                }
            }
            out.append(current);
        }
        return out.toString();
    }

    private static String unescapeUnicodeCharacters(String search) {
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < search.length(); index++) {
            char current = search.charAt(index);
            if (current == '\\' && index + 1 < search.length()) {
                char next = search.charAt(index + 1);
                if (next == '\\') {
                    out.append("\\\\");
                    index++;
                    continue;
                }
                if (next == 'u' && index + 5 < search.length()) {
                    String hex = search.substring(index + 2, index + 6);
                    if (hex.matches("[0-9a-fA-F]{4}")) {
                        out.append((char) Integer.parseInt(hex, 16));
                        index += 5;
                        continue;
                    }
                }
            }
            out.append(current);
        }
        return out.toString();
    }

    private static Candidate blockCandidate(String[] lines, int startLine, int lineCount) {
        int index = 0;
        for (int line = 0; line < startLine; line++) {
            index += lines[line].length() + 1;
        }
        return new Candidate(String.join("\n", slice(lines, startLine, lineCount)), index);
    }

    private static String[] trimTrailingEmptyLine(String[] lines) {
        if (lines.length > 0 && lines[lines.length - 1].isEmpty()) {
            String[] trimmed = new String[lines.length - 1];
            System.arraycopy(lines, 0, trimmed, 0, trimmed.length);
            return trimmed;
        }
        return lines;
    }

    private static String removeCommonIndent(String[] lines) {
        int minIndent = Integer.MAX_VALUE;
        boolean hasNonEmpty = false;
        for (String line : lines) {
            if (line.trim().isEmpty()) {
                continue;
            }
            hasNonEmpty = true;
            int indent = 0;
            while (indent < line.length()
                    && (line.charAt(indent) == ' ' || line.charAt(indent) == '\t')) {
                indent++;
            }
            minIndent = Math.min(minIndent, indent);
        }
        if (!hasNonEmpty) {
            return String.join("\n", lines);
        }
        String[] normalized = new String[lines.length];
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            normalized[index] = line.trim().isEmpty() ? line
                    : line.substring(Math.min(minIndent, line.length()));
        }
        return String.join("\n", normalized);
    }

    private static double averageMiddleSimilarity(String[] actual, String[] expected) {
        if (actual.length <= 2) {
            return 1;
        }
        double total = 0;
        int count = 0;
        for (int index = 1; index < actual.length - 1; index++) {
            total += lineSimilarity(actual[index].trim(), expected[index].trim());
            count++;
        }
        return count == 0 ? 1 : total / count;
    }

    private static double lineSimilarity(String left, String right) {
        if (left.equals(right)) {
            return 1;
        }
        int maxLength = Math.max(left.length(), right.length());
        if (maxLength == 0) {
            return 1;
        }
        return 1.0 - (double) levenshtein(left, right) / maxLength;
    }

    static int levenshtein(String left, String right) {
        int[] previous = new int[right.length() + 1];
        for (int index = 0; index <= right.length(); index++) {
            previous[index] = index;
        }
        for (int leftIndex = 1; leftIndex <= left.length(); leftIndex++) {
            int[] current = new int[right.length() + 1];
            current[0] = leftIndex;
            for (int rightIndex = 1; rightIndex <= right.length(); rightIndex++) {
                int cost = left.charAt(leftIndex - 1) == right.charAt(rightIndex - 1) ? 0 : 1;
                current[rightIndex] = Math.min(
                        Math.min(previous[rightIndex] + 1, current[rightIndex - 1] + 1),
                        previous[rightIndex - 1] + cost);
            }
            previous = current;
        }
        return previous[right.length()];
    }

    private static String normalizeQuotes(String value) {
        return value
                .replace(LEFT_SINGLE_CURLY_QUOTE, "'")
                .replace(RIGHT_SINGLE_CURLY_QUOTE, "'")
                .replace(LEFT_DOUBLE_CURLY_QUOTE, "\"")
                .replace(RIGHT_DOUBLE_CURLY_QUOTE, "\"");
    }

    private static String applyCurlyDoubleQuotes(String value) {
        int[] codePoints = value.codePoints().toArray();
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < codePoints.length; index++) {
            int current = codePoints[index];
            if (current != '"') {
                out.appendCodePoint(current);
                continue;
            }
            out.append(isOpeningQuoteContext(codePoints, index)
                    ? LEFT_DOUBLE_CURLY_QUOTE : RIGHT_DOUBLE_CURLY_QUOTE);
        }
        return out.toString();
    }

    private static String applyCurlySingleQuotes(String value) {
        int[] codePoints = value.codePoints().toArray();
        StringBuilder out = new StringBuilder();
        for (int index = 0; index < codePoints.length; index++) {
            int current = codePoints[index];
            if (current != '\'') {
                out.appendCodePoint(current);
                continue;
            }
            int previous = index > 0 ? codePoints[index - 1] : -1;
            int next = index + 1 < codePoints.length ? codePoints[index + 1] : -1;
            if (isLetter(previous) && isLetter(next)) {
                out.append(RIGHT_SINGLE_CURLY_QUOTE);
                continue;
            }
            out.append(isOpeningQuoteContext(codePoints, index)
                    ? LEFT_SINGLE_CURLY_QUOTE : RIGHT_SINGLE_CURLY_QUOTE);
        }
        return out.toString();
    }

    private static boolean isOpeningQuoteContext(int[] chars, int index) {
        if (index == 0) {
            return true;
        }
        int previous = chars[index - 1];
        return previous == ' ' || previous == '\t' || previous == '\n' || previous == '\r'
                || previous == '(' || previous == '[' || previous == '{'
                || previous == '\u2014' || previous == '\u2013';
    }

    private static boolean isLetter(int codePoint) {
        return codePoint >= 0 && LETTER.matcher(new String(Character.toChars(codePoint))).matches();
    }

    private static String[] slice(String[] source, int start, int length) {
        String[] result = new String[length];
        System.arraycopy(source, start, result, 0, length);
        return result;
    }

    private record Candidate(String value, int index) {
    }
}
