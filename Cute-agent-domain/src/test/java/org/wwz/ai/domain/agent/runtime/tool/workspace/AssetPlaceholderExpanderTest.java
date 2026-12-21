package org.wwz.ai.domain.agent.runtime.tool.workspace;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionFile;

import java.util.List;

public class AssetPlaceholderExpanderTest {

    @Test
    public void expandsTokensInPlaceWithWorkspacePaths() {
        String query = "首页 [Image #1] 改成苹果风，弹窗 [File #2] 放大按钮。";
        List<MaterializedSessionFile> files = List.of(
                ready(1, "image", "home.png", "attachments/a/home.png", "image/png", 327680L),
                ready(2, "file", "dialog.pdf", "attachments/b/dialog.pdf", "application/pdf", 184320L)
        );

        String expanded = AssetPlaceholderExpander.expand(query, files);

        Assert.assertEquals(
                "首页 [asset:1 kind=image name=\"home.png\" path=\"attachments/a/home.png\""
                        + " mime=\"image/png\" size=327680] 改成苹果风，弹窗"
                        + " [asset:2 kind=file name=\"dialog.pdf\" path=\"attachments/b/dialog.pdf\""
                        + " mime=\"application/pdf\" size=184320] 放大按钮。",
                expanded
        );
        Assert.assertFalse(expanded.contains("base64"));
        Assert.assertFalse(expanded.contains("data:image"));
    }

    @Test
    public void escapesQuotesAndNewlinesInDisplayName() {
        String expanded = AssetPlaceholderExpander.expand(
                "看 [Image #1]",
                List.of(ready(1, "image", "a\"b\n.png", "attachments/a.png", null, 12L)));

        Assert.assertEquals(
                "看 [asset:1 kind=image name=\"a\\\"b\\n.png\" path=\"attachments/a.png\""
                        + " mime=\"application/octet-stream\" size=12]",
                expanded
        );
    }

    @Test
    public void validatesRequestBindingsFailClosed() {
        AssetPlaceholderExpander.validateRequest(
                "看 [Image #1]",
                List.of(executionFile(1, "image", "attachments/a/home.png"))
        );

        Assert.assertThrows(IllegalArgumentException.class,
                () -> AssetPlaceholderExpander.validateRequest("看 [Image #1] [Image #1]",
                        List.of(executionFile(1, "image", "attachments/a/home.png"))));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> AssetPlaceholderExpander.validateRequest("看 [Image #1]",
                        List.of(executionFile(null, "image", "attachments/a/home.png"))));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> AssetPlaceholderExpander.validateRequest("看 [Image #1]",
                        List.of(executionFile(1, "file", "attachments/a/home.png"))));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> AssetPlaceholderExpander.validateRequest("看 [Image #1]",
                        List.of(executionFile(1, "image", "../home.png"))));
        Assert.assertThrows(IllegalArgumentException.class,
                () -> AssetPlaceholderExpander.validateRequest("看 [Image #2]",
                        List.of(executionFile(1, "image", "attachments/a/home.png"))));
    }

    @Test
    public void treatsPlaceholderAsPlainTextWhenRequestHasNoAttachments() {
        String query = "请解释 [Image #1] 这个协议标记的含义";

        AssetPlaceholderExpander.validateRequest(query, List.of());
        AssetPlaceholderExpander.validateRequest(query, null);

        Assert.assertEquals(query, AssetPlaceholderExpander.expand(query, List.of()));
    }

    @Test
    public void failsClosedWhenReferencedFileWasNotMaterialized() {
        Assert.assertThrows(IllegalArgumentException.class,
                () -> AssetPlaceholderExpander.expand(
                        "看 [Image #1]",
                        List.of(new MaterializedSessionFile(
                                "home.png", null, "image/png", 12L,
                                MaterializedSessionFile.Status.DOWNLOAD_FAILED,
                                "download_failed", 1, "image"))));
    }

    @Test
    public void ignoresUnreferencedFilesAndReturnsPlainTextUnchanged() {
        String query = "普通问题";
        List<MaterializedSessionFile> files = List.of(
                ready(1, "image", "home.png", "attachments/a/home.png", "image/png", 12L));

        Assert.assertEquals(query, AssetPlaceholderExpander.expand(query, files));
    }

    private static MaterializedSessionFile ready(int slot,
                                                 String kind,
                                                 String name,
                                                 String path,
                                                 String mime,
                                                 Long size) {
        return new MaterializedSessionFile(
                name, path, mime, size,
                MaterializedSessionFile.Status.READY, null, slot, kind);
    }

    private static AgentExecutionFile executionFile(Integer slot, String kind, String path) {
        return AgentExecutionFile.builder()
                .slot(slot)
                .assetKind(kind)
                .relativePath(path)
                .fileName("home.png")
                .build();
    }
}
