package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.io.IOException;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * 工作区文本编解码与原子写：对齐 ZCode text-metadata/atomicWrite 的可见行为，
 * 使用 JDK Charset 覆盖 UTF-8、UTF-16LE、GB2312、GBK、GB18030。
 */
final class WorkspaceTextCodec {

    private static final long FAST_PATH_MAX_BYTES = 10L * 1024 * 1024;
    private static final int ENCODING_SAMPLE_BYTES = 4096;

    enum Encoding {
        UTF8("utf8", StandardCharsets.UTF_8),
        UTF16LE("utf16le", StandardCharsets.UTF_16LE),
        GB2312("gb2312", Charset.forName("GB2312")),
        GBK("gbk", Charset.forName("GBK")),
        GB18030("gb18030", Charset.forName("GB18030"));

        final String wireName;
        final Charset charset;

        Encoding(String wireName, Charset charset) {
            this.wireName = wireName;
            this.charset = charset;
        }

        static Encoding fromWireName(String name) {
            if (name == null) {
                return null;
            }
            for (Encoding encoding : values()) {
                if (encoding.wireName.equalsIgnoreCase(name)) {
                    return encoding;
                }
            }
            return null;
        }
    }

    enum LineEndings {
        LF, CRLF
    }

    record DecodedText(String content, Encoding encoding, LineEndings lineEndings,
                       long sizeBytes, byte[] rawBytes) {
    }

    record TextRange(String content, Encoding encoding, LineEndings lineEndings,
                     long sizeBytes, long bytesRead, long startLine,
                     int numLines, long totalLines) {
    }

    private WorkspaceTextCodec() {
    }

    static DecodedText readText(Path path, Long maxBytes) throws IOException {
        long size = Files.size(path);
        if (maxBytes != null && size > maxBytes) {
            throw new WorkspaceTextTooLargeException(
                    "File content (" + formatFileSize(size) + ") exceeds maximum allowed size ("
                            + formatFileSize(maxBytes)
                            + "). Use offset and limit parameters to read specific portions of the file, "
                            + "or search for specific content instead of reading the whole file.");
        }
        byte[] bytes = Files.readAllBytes(path);
        DecodedText decoded = decode(bytes);
        return new DecodedText(decoded.content(), decoded.encoding(), decoded.lineEndings(),
                size, bytes);
    }

    static TextRange readRange(Path path, Long maxBytes, long offsetLine, Long limitLines)
            throws IOException {
        long size = Files.size(path);
        if (maxBytes != null && size > maxBytes) {
            throw new WorkspaceTextTooLargeException(
                    "File content (" + formatFileSize(size) + ") exceeds maximum allowed size ("
                            + formatFileSize(maxBytes)
                            + "). Use offset and limit parameters to read specific portions of the file, "
                            + "or search for specific content instead of reading the whole file.");
        }
        if (size <= FAST_PATH_MAX_BYTES) {
            return readRangeFast(path, size, offsetLine, limitLines);
        }
        return readRangeStreaming(path, size, offsetLine, limitLines);
    }

    private static TextRange readRangeFast(Path path, long size, long offsetLine, Long limitLines)
            throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        DecodedText decoded = decode(bytes);
        List<String> lines = decoded.content().isEmpty()
                ? List.of() : Arrays.asList(decoded.content().split("\n", -1));
        long start = Math.min(Math.max(0L, offsetLine), lines.size());
        long end = limitLines == null
                ? lines.size()
                : Math.min((long) lines.size(), addSaturated(start, Math.max(0L, limitLines)));
        List<String> selected = start >= lines.size()
                ? List.of() : lines.subList((int) start, (int) Math.max(start, end));
        return new TextRange(String.join("\n", selected), decoded.encoding(), decoded.lineEndings(),
                size, bytes.length, offsetLine + 1, selected.size(), lines.size());
    }

    private static TextRange readRangeStreaming(Path path, long size, long offsetLine, Long limitLines)
            throws IOException {
        Encoding encoding = detectEncodingFromHead(path);
        List<String> selected = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        long lineIndex = 0;
        int crlfCount = 0;
        int lfCount = 0;
        boolean sawAnyBytes = size > 0;
        long bytesRead;
        try (CountingInputStream counting = new CountingInputStream(Files.newInputStream(path));
             Reader reader = new InputStreamReader(counting, encoding.charset)) {
            char[] chunk = new char[8192];
            int read;
            while ((read = reader.read(chunk)) >= 0) {
                for (int index = 0; index < read; index++) {
                    char current = chunk[index];
                    if (current != '\n') {
                        line.append(current);
                        continue;
                    }
                    boolean crlf = line.length() > 0 && line.charAt(line.length() - 1) == '\r';
                    if (crlf) {
                        line.setLength(line.length() - 1);
                        crlfCount++;
                    } else {
                        lfCount++;
                    }
                    if (shouldSelectLine(lineIndex, offsetLine, limitLines, selected.size())) {
                        selected.add(line.toString());
                    }
                    line.setLength(0);
                    lineIndex++;
                }
            }
            bytesRead = counting.count();
            if (sawAnyBytes) {
                if (line.length() > 0 && line.charAt(line.length() - 1) == '\r') {
                    line.setLength(line.length() - 1);
                }
                if (shouldSelectLine(lineIndex, offsetLine, limitLines, selected.size())) {
                    selected.add(line.toString());
                }
                lineIndex++;
            }
        }
        LineEndings endings = crlfCount > lfCount ? LineEndings.CRLF : LineEndings.LF;
        return new TextRange(String.join("\n", selected), encoding, endings,
                size, bytesRead, offsetLine + 1, selected.size(), lineIndex);
    }

    private static Encoding detectEncodingFromHead(Path path) throws IOException {
        byte[] sample = new byte[ENCODING_SAMPLE_BYTES];
        int read;
        try (InputStream input = Files.newInputStream(path)) {
            read = input.read(sample);
        }
        if (read < 0) {
            return Encoding.UTF8;
        }
        return detectEncoding(Arrays.copyOf(sample, read), true);
    }

    private static boolean shouldSelectLine(long lineIndex, long offsetLine,
                                            Long limitLines, int selectedCount) {
        if (lineIndex < offsetLine) {
            return false;
        }
        return limitLines == null || selectedCount < Math.max(0L, limitLines);
    }

    private static long addSaturated(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    static DecodedText decode(byte[] bytes) {
        Encoding encoding = detectEncoding(bytes);
        String raw = decodeWithEncoding(bytes, encoding);
        LineEndings endings = detectLineEndings(raw);
        String normalized = normalizeLineEndings(raw);
        return new DecodedText(normalized, encoding, endings, bytes.length, bytes);
    }

    static byte[] encode(String content, Encoding encoding, LineEndings lineEndings) {
        Encoding target = encoding == null ? Encoding.UTF8 : encoding;
        String withEndings = applyLineEndings(content, lineEndings);
        if (target == Encoding.UTF8) {
            return withEndings.getBytes(StandardCharsets.UTF_8);
        }
        if (target == Encoding.UTF16LE) {
            return withEndings.getBytes(StandardCharsets.UTF_16LE);
        }
        byte[] encoded = withEndings.getBytes(target.charset);
        String roundTrip = new String(encoded, target.charset);
        if (!roundTrip.equals(withEndings)) {
            throw new WorkspaceAccessException("Content cannot be encoded as " + target.wireName);
        }
        return encoded;
    }

    static Encoding detectEncoding(byte[] bytes) {
        return detectEncoding(bytes, false);
    }

    private static Encoding detectEncoding(byte[] bytes, boolean allowTrailingPartial) {
        if (hasUtf8Bom(bytes)) {
            return Encoding.UTF8;
        }
        if (hasUtf16LeBom(bytes)) {
            return Encoding.UTF16LE;
        }
        if (looksLikeBinary(bytes)) {
            throw new WorkspaceUnsupportedTextException("Unsupported or binary text encoding");
        }
        if (isValidUtf8(bytes, allowTrailingPartial)) {
            return Encoding.UTF8;
        }
        for (Encoding legacy : new Encoding[]{Encoding.GB2312, Encoding.GBK, Encoding.GB18030}) {
            if (roundTripsWithOptionalTrailingDrop(bytes, legacy)) {
                return legacy;
            }
        }
        throw new WorkspaceUnsupportedTextException("Unsupported or binary text encoding");
    }

    static LineEndings detectLineEndings(String content) {
        int crlf = 0;
        int lf = 0;
        for (int index = 0; index < content.length(); index++) {
            if (content.charAt(index) != '\n') {
                continue;
            }
            if (index > 0 && content.charAt(index - 1) == '\r') {
                crlf++;
            } else {
                lf++;
            }
        }
        return crlf > lf ? LineEndings.CRLF : LineEndings.LF;
    }

    static String normalizeLineEndings(String content) {
        return content == null ? null : content.replace("\r\n", "\n");
    }

    static String applyLineEndings(String content, LineEndings lineEndings) {
        if (lineEndings == null) {
            return content;
        }
        String normalized = normalizeLineEndings(content);
        return lineEndings == LineEndings.CRLF ? normalized.replace("\n", "\r\n") : normalized;
    }

    static boolean looksLikeBinary(byte[] bytes) {
        if (bytes.length == 0) {
            return false;
        }
        int controlBytes = 0;
        for (byte raw : bytes) {
            int value = raw & 0xff;
            if (value == 0) {
                return true;
            }
            if (value < 0x09 || (value > 0x0d && value < 0x20)) {
                controlBytes++;
            }
        }
        return (double) controlBytes / bytes.length > 0.3;
    }

    static void atomicWrite(Path target, byte[] content) throws IOException {
        Path normalized = target.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalized)) {
            throw new WorkspaceAccessException("Refusing to write through symlink: "
                    + normalized + ". Resolve the symlink and pass the real target path explicitly.");
        }
        Path parent = normalized.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Set<PosixFilePermission> existingPermissions = null;
        try {
            if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
                existingPermissions = Files.getPosixFilePermissions(normalized);
            }
        } catch (UnsupportedOperationException ignored) {
            existingPermissions = null;
        }

        Path temp = normalized.resolveSibling(
                "." + normalized.getFileName() + ".tmp." + ProcessHandle.current().pid() + "."
                        + Long.toHexString(System.nanoTime()));
        try {
            try (FileChannel channel = FileChannel.open(temp,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            if (existingPermissions != null) {
                try {
                    Files.setPosixFilePermissions(temp, existingPermissions);
                } catch (UnsupportedOperationException ignored) {
                    // Windows 文件系统不支持 POSIX 权限，保留默认权限。
                }
            }
            try {
                Files.move(temp, normalized, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, normalized, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException ignored) {
                // 清理失败不覆盖原始写入错误。
            }
            throw e;
        }
    }

    static String formatFileSize(long bytes) {
        if (bytes < 1024) {
            return bytes + "B";
        }
        if (bytes < 1024 * 1024) {
            return formatUnit(bytes / 1024.0) + "KB";
        }
        return formatUnit(bytes / (1024.0 * 1024.0)) + "MB";
    }

    private static String formatUnit(double value) {
        if (value == Math.rint(value)) {
            return String.valueOf((long) value);
        }
        String text = String.format(java.util.Locale.ROOT, "%.1f", value);
        return text.endsWith(".0") ? text.substring(0, text.length() - 2) : text;
    }

    private static String decodeWithEncoding(byte[] bytes, Encoding encoding) {
        if (encoding == Encoding.UTF8) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        if (encoding == Encoding.UTF16LE) {
            return new String(bytes, StandardCharsets.UTF_16LE);
        }
        return new String(bytes, encoding.charset);
    }

    private static boolean hasUtf8Bom(byte[] bytes) {
        return bytes.length >= 3
                && (bytes[0] & 0xff) == 0xef
                && (bytes[1] & 0xff) == 0xbb
                && (bytes[2] & 0xff) == 0xbf;
    }

    private static boolean hasUtf16LeBom(byte[] bytes) {
        return bytes.length >= 2
                && (bytes[0] & 0xff) == 0xff
                && (bytes[1] & 0xff) == 0xfe;
    }

    private static boolean roundTripsWithOptionalTrailingDrop(byte[] bytes, Encoding encoding) {
        if (bytes.length == 0) {
            return true;
        }
        int maxDrop = Math.min(3, bytes.length);
        for (int drop = 0; drop <= maxDrop; drop++) {
            byte[] candidate = drop == 0 ? bytes : Arrays.copyOf(bytes, bytes.length - drop);
            if (candidate.length == 0) {
                continue;
            }
            String decoded = new String(candidate, encoding.charset);
            byte[] encoded = decoded.getBytes(encoding.charset);
            if (Arrays.equals(encoded, candidate)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidUtf8(byte[] bytes, boolean allowTrailingPartial) {
        if (allowTrailingPartial && bytes.length > 0) {
            for (int drop = 0; drop <= Math.min(3, bytes.length); drop++) {
                byte[] candidate = drop == 0 ? bytes : Arrays.copyOf(bytes, bytes.length - drop);
                if (decodesAsUtf8(candidate)) {
                    return true;
                }
            }
            return false;
        }
        return decodesAsUtf8(bytes);
    }

    private static boolean decodesAsUtf8(byte[] bytes) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            decoder.decode(ByteBuffer.wrap(bytes));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static final class CountingInputStream extends FilterInputStream {
        private long count;

        private CountingInputStream(InputStream input) {
            super(input);
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) {
                count++;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read > 0) {
                count += read;
            }
            return read;
        }

        long count() {
            return count;
        }
    }

    static class WorkspaceTextTooLargeException extends WorkspaceAccessException {
        WorkspaceTextTooLargeException(String message) {
            super(message);
        }
    }

    static class WorkspaceUnsupportedTextException extends WorkspaceAccessException {
        WorkspaceUnsupportedTextException(String message) {
            super(message);
        }
    }
}
