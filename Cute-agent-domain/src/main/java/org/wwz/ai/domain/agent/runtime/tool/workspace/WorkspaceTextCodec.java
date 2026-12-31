package org.wwz.ai.domain.agent.runtime.tool.workspace;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * 工作区文本编解码（纯字节）：对齐 ZCode text-metadata 的可见行为，
 * 使用 JDK Charset 覆盖 UTF-8、UTF-16LE、GB2312、GBK、GB18030。
 * 文件读写方法已删（Java 直读 Home 迁移第一批）：字节经 Home API
 * 取回后在此解码，Java 不再本地读 Home 文件。
 */
final class WorkspaceTextCodec {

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

    private WorkspaceTextCodec() {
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

    static class WorkspaceUnsupportedTextException extends WorkspaceAccessException {
        WorkspaceUnsupportedTextException(String message) {
            super(message);
        }
    }
}
