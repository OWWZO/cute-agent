package org.wwz.ai.test.domain;

import okhttp3.OkHttpClient;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.runtime.dto.FileRequest;
import org.wwz.ai.infrastructure.adapter.port.CuteToolFileArtifactAdapter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 文件产物物化：第三批起统一 upload 流式，register 模式（发 localPath
 * 让 Python 自己读）已退役。这里锁定失败边界，真实 multipart 传输
 * 由 CuteToolFileArtifactAdapterTest 覆盖。
 */
public class FileArtifactMaterializeModeTest {

    @Test
    public void shouldFailFastWhenLocalFileMissing() throws Exception {
        Path root = Files.createTempDirectory("upload-mode");
        CuteToolFileArtifactAdapter adapter = new CuteToolFileArtifactAdapter(
                Mockito.mock(RemoteHttpPort.class), new OkHttpClient(), root.toString());
        Path missing = root.resolve("missing.png");
        try {
            adapter.materializeLocalFile("http://127.0.0.1:1601", FileRequest.builder()
                    .requestId("session-1")
                    .fileName("missing.png")
                    .localPath(missing.toString())
                    .build());
            Assert.fail("upload 必须校验本地文件存在");
        } catch (IOException e) {
            Assert.assertTrue(e.getMessage().contains("local file not found"));
        } finally {
            Files.deleteIfExists(root);
        }
    }

    @Test
    public void shouldRejectLocalFileOutsideAllowedRoot() throws Exception {
        Path root = Files.createTempDirectory("upload-allowed-");
        Path outside = Files.createTempDirectory("upload-outside-");
        Path file = Files.createFile(outside.resolve("a.png"));
        try {
            CuteToolFileArtifactAdapter adapter = new CuteToolFileArtifactAdapter(
                    Mockito.mock(RemoteHttpPort.class), new OkHttpClient(), root.toString());
            adapter.materializeLocalFile("http://127.0.0.1:1601", FileRequest.builder()
                    .requestId("session-1")
                    .fileName("a.png")
                    .localPath(file.toString())
                    .build());
            Assert.fail("allowed-root 外的本地文件必须被拒绝");
        } catch (IOException e) {
            Assert.assertTrue(e.getMessage().contains("outside allowed root"));
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(outside);
            Files.deleteIfExists(root);
        }
    }

    @Test
    public void shouldRejectLocalFileLargerThanUploadLimit() throws Exception {
        Path root = Files.createTempDirectory("upload-mode-big-");
        CuteToolFileArtifactAdapter adapter = new CuteToolFileArtifactAdapter(
                Mockito.mock(RemoteHttpPort.class), new OkHttpClient(), root.toString());
        Path oversized = Files.createFile(root.resolve("big.bin"));
        try {
            // 只创建稀疏文件元数据，不真正写满 200MB
            try (var channel = Files.newByteChannel(oversized,
                    java.nio.file.StandardOpenOption.WRITE)) {
                channel.position(201L * 1024 * 1024);
                channel.write(java.nio.ByteBuffer.wrap("x".getBytes(StandardCharsets.UTF_8)));
            }
            adapter.materializeLocalFile("http://127.0.0.1:1601", FileRequest.builder()
                    .requestId("session-1")
                    .fileName("big.bin")
                    .localPath(oversized.toString())
                    .build());
            Assert.fail("超过上限的文件必须被拒绝");
        } catch (IOException e) {
            Assert.assertTrue(e.getMessage().contains("exceeds upload limit"));
        } finally {
            Files.deleteIfExists(oversized);
            Files.deleteIfExists(root);
        }
    }
}
