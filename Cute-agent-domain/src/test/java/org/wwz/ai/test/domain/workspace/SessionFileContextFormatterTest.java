package org.wwz.ai.test.domain.workspace;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.workspace.MaterializedSessionFile;
import org.wwz.ai.domain.agent.runtime.tool.workspace.SessionFileContextFormatter;

import java.util.ArrayList;
import java.util.List;

/**
 * 附件清单只包含事实，不掺入工具指引或行为指导。
 */
public class SessionFileContextFormatterTest {

    @Test
    public void formatsReadyFilesInStableOrder() {
        String text = SessionFileContextFormatter.format(List.of(
                ready("report.pdf", "report.pdf", "application/pdf", 1_258_291L),
                ready("photo.png", "photo.png", "image/png", 327_680L)
        ));

        Assert.assertEquals("""
                <system-reminder>
                本轮用户随消息上传了 2 个文件，系统已尝试放入会话工作区。
                以下只是附件清单，不代表内容已经被读取：

                - report.pdf → 工作区路径 `report.pdf`（application/pdf，1.2 MB，可读取）
                - photo.png → 工作区路径 `photo.png`（image/png，320 KB，可读取）
                </system-reminder>""", text);
    }

    @Test
    public void returnsNullWhenThereIsNoReport() {
        Assert.assertNull(SessionFileContextFormatter.format(null));
        Assert.assertNull(SessionFileContextFormatter.format(List.of()));
    }

    @Test
    public void failureLineNeverExposesPath() {
        String text = SessionFileContextFormatter.format(List.of(
                new MaterializedSessionFile("broken.xlsx", null, "application/vnd.ms-excel",
                        1024L, MaterializedSessionFile.Status.DOWNLOAD_FAILED, "download_failed")
        ));

        Assert.assertTrue(text.contains("- broken.xlsx → 未成功放入工作区（下载失败）"));
        Assert.assertFalse(text.contains("工作区路径"));
        Assert.assertFalse(text.contains("可读取"));
    }

    @Test
    public void escapesXmlAndTruncatesLongDisplayName() {
        String longName = "a".repeat(130) + "<&>.txt";
        String text = SessionFileContextFormatter.format(List.of(
                ready(longName, "dir/\n<file>&.txt", "text/plain;\ncharset=<utf-8>", 5L)
        ));

        Assert.assertTrue(text.contains("dir/ &lt;file&gt;&amp;.txt"));
        Assert.assertTrue(text.contains("text/plain; charset=&lt;utf-8&gt;"));
        Assert.assertFalse(text.contains("<&>"));
        Assert.assertTrue(text.contains("…"));
        Assert.assertTrue(text.contains("5 B"));
    }

    @Test
    public void capsListedFilesAndReportsRemainder() {
        List<MaterializedSessionFile> files = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            files.add(ready("file-" + i + ".txt", "file-" + i + ".txt", "text/plain", 1L));
        }

        String text = SessionFileContextFormatter.format(files);

        Assert.assertTrue(text.contains("本轮用户随消息上传了 23 个文件"));
        Assert.assertEquals(20, countOccurrences(text, "工作区路径"));
        Assert.assertTrue(text.contains("- 另有 3 个文件未列出"));
    }

    private static MaterializedSessionFile ready(String displayName,
                                                 String relativePath,
                                                 String mimeType,
                                                 long fileSize) {
        return new MaterializedSessionFile(displayName, relativePath, mimeType, fileSize,
                MaterializedSessionFile.Status.READY, null);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }
}
