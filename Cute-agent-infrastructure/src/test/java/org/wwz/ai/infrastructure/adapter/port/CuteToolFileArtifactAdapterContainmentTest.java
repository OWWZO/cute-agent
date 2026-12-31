package org.wwz.ai.infrastructure.adapter.port;

import okhttp3.OkHttpClient;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.runtime.dto.FileRequest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 第三批：register 模式退役，统一 upload。allowed-root 只约束 Java
 * 本地临时文件读取范围（默认系统临时目录），不再是用户 Home。
 */
public class CuteToolFileArtifactAdapterContainmentTest {

    @Test
    public void shouldPassContainmentForFileInsideAllowedRoot() throws Exception {
        Path allowedRoot = Files.createTempDirectory("artifact-allowed-");
        Path file = Files.createFile(allowedRoot.resolve("inside.txt"));
        try {
            CuteToolFileArtifactAdapter adapter = new CuteToolFileArtifactAdapter(
                    new StubRemoteHttpPort(), new OkHttpClient(), allowedRoot.toString());
            try {
                // 指向不可达地址：失败只能是连接失败，不能是 containment 拒绝
                adapter.materializeLocalFile("http://127.0.0.1:1",
                        request(file.toAbsolutePath().toString()));
                Assert.fail("不可达文件服务必须报错");
            } catch (IOException e) {
                Assert.assertFalse(String.valueOf(e.getMessage())
                        .contains("outside allowed root"));
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(allowedRoot);
        }
    }

    @Test
    public void shouldRejectParentTraversalAndAbsoluteEscape() throws Exception {
        Path allowedRoot = Files.createTempDirectory("artifact-allowed-");
        Path outside = Files.createTempFile("artifact-outside-", ".txt");
        try {
            CuteToolFileArtifactAdapter adapter = new CuteToolFileArtifactAdapter(
                    new StubRemoteHttpPort(), new OkHttpClient(), allowedRoot.toString());
            assertRejected(() -> adapter.materializeLocalFile("http://127.0.0.1:1601",
                    request("../" + outside.getFileName())));
            assertRejected(() -> adapter.materializeLocalFile("http://127.0.0.1:1601",
                    request(outside.toAbsolutePath().toString())));
        } finally {
            Files.deleteIfExists(outside);
            Files.deleteIfExists(allowedRoot);
        }
    }

    private FileRequest request(String localPath) {
        return FileRequest.builder()
                .requestId("req-1")
                .fileName("inside.txt")
                .localPath(localPath)
                .build();
    }

    private void assertRejected(ThrowingOperation operation) throws Exception {
        try {
            operation.run();
            Assert.fail("localPath outside the allowed root must be rejected");
        } catch (IOException e) {
            Assert.assertTrue(e.getMessage().contains("outside allowed root"));
        }
    }

    @FunctionalInterface
    private interface ThrowingOperation {
        void run() throws Exception;
    }

    private static final class StubRemoteHttpPort implements RemoteHttpPort {
        @Override
        public String execute(RemoteHttpRequest request) {
            return "{\"ossUrl\":\"http://files/inside.txt\"}";
        }
    }
}
