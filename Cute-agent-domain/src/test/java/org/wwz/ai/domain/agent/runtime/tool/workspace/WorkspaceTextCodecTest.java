package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;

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

    private static byte[] concat(byte[] prefix, byte[] body) {
        byte[] result = new byte[prefix.length + body.length];
        System.arraycopy(prefix, 0, result, 0, prefix.length);
        System.arraycopy(body, 0, result, prefix.length, body.length);
        return result;
    }
}
