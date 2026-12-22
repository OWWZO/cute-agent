package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.junit.Assert;
import org.junit.Test;

import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 文本编解码边界：BOM 保留在内容中并自然写回；换行与原编码同样保持。
 */
public class WorkspaceTextCodecTest {

    @Test
    public void retainsUtf8BomInDecodedContentAndWritesItBack() {
        byte[] original = concat(new byte[]{(byte) 0xef, (byte) 0xbb, (byte) 0xbf},
                "hello\r\nworld\r\n".getBytes(StandardCharsets.UTF_8));

        WorkspaceTextCodec.DecodedText decoded = WorkspaceTextCodec.decode(original);

        Assert.assertEquals("\uFEFFhello\nworld\n", decoded.content());
        Assert.assertEquals(WorkspaceTextCodec.Encoding.UTF8, decoded.encoding());
        Assert.assertEquals(WorkspaceTextCodec.LineEndings.CRLF, decoded.lineEndings());
        Assert.assertArrayEquals(original, WorkspaceTextCodec.encode(
                decoded.content(), decoded.encoding(), decoded.lineEndings()));
    }

    @Test
    public void retainsUtf16LeBomInDecodedContentAndWritesItBack() {
        byte[] body = "hello\n".getBytes(StandardCharsets.UTF_16LE);
        byte[] original = concat(new byte[]{(byte) 0xff, (byte) 0xfe}, body);

        WorkspaceTextCodec.DecodedText decoded = WorkspaceTextCodec.decode(original);

        Assert.assertEquals("\uFEFFhello\n", decoded.content());
        Assert.assertEquals(WorkspaceTextCodec.Encoding.UTF16LE, decoded.encoding());
        Assert.assertArrayEquals(original, WorkspaceTextCodec.encode(
                decoded.content(), decoded.encoding(), decoded.lineEndings()));
    }

    @Test
    public void keepsLegacyGbkRoundTrip() {
        byte[] original = "中文镕内容\r\n第二行\r\n".getBytes(java.nio.charset.Charset.forName("GBK"));

        WorkspaceTextCodec.DecodedText decoded = WorkspaceTextCodec.decode(original);

        Assert.assertEquals(WorkspaceTextCodec.Encoding.GBK, decoded.encoding());
        Assert.assertEquals(WorkspaceTextCodec.LineEndings.CRLF, decoded.lineEndings());
        Assert.assertArrayEquals(original, WorkspaceTextCodec.encode(
                decoded.content(), decoded.encoding(), decoded.lineEndings()));
    }

    @Test
    public void streamsLargeUtf8RangeWithoutOverflowingLongOffset() throws Exception {
        Path file = Files.createTempFile("cute-range-utf8-", ".txt");
        try {
            StringBuilder content = new StringBuilder(12_000_000);
            for (int line = 1; line <= 1_000_000; line++) {
                content.append("line-").append(line).append('\n');
            }
            Files.writeString(file, content.toString(), StandardCharsets.UTF_8);

            WorkspaceTextCodec.TextRange range = WorkspaceTextCodec.readRange(
                    file, null, 999_998L, 2L);

            Assert.assertEquals("line-999999\nline-1000000", range.content());
            Assert.assertEquals(1_000_001L, range.totalLines());
            Assert.assertEquals(2, range.numLines());
            Assert.assertEquals(WorkspaceTextCodec.Encoding.UTF8, range.encoding());
            Assert.assertEquals(Files.size(file), range.bytesRead());

            WorkspaceTextCodec.TextRange huge = WorkspaceTextCodec.readRange(
                    file, null, (long) Integer.MAX_VALUE + 10L, (long) Integer.MAX_VALUE + 5L);
            Assert.assertEquals("", huge.content());
            Assert.assertEquals(0, huge.numLines());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    public void streamsLargeGbkRangeAcrossDecodedChunks() throws Exception {
        Path file = Files.createTempFile("cute-range-gbk-", ".txt");
        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                Files.newOutputStream(file), Charset.forName("GBK")))) {
            for (int line = 0; line < 1_200_000; line++) {
                writer.write("中文镕测试\r\n");
            }
        }

        WorkspaceTextCodec.TextRange range = WorkspaceTextCodec.readRange(
                file, null, 1_199_998L, 2L);

        Assert.assertEquals("中文镕测试\n中文镕测试", range.content());
        Assert.assertEquals(1_200_001L, range.totalLines());
        Assert.assertEquals(2, range.numLines());
        Assert.assertEquals(WorkspaceTextCodec.Encoding.GBK, range.encoding());
        Assert.assertEquals(WorkspaceTextCodec.LineEndings.CRLF, range.lineEndings());
        Files.deleteIfExists(file);
    }

    private static byte[] concat(byte[] prefix, byte[] body) {
        byte[] result = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, result, 0, prefix.length);
        System.arraycopy(body, 0, result, prefix.length, body.length);
        return result;
    }
}
