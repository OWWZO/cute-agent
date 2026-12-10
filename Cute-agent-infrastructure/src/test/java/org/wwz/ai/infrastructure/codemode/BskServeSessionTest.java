package org.wwz.ai.infrastructure.codemode;

import org.junit.Assume;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.cli.CliInvocation;
import org.wwz.ai.domain.agent.adapter.port.cli.CliResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * 常驻会话的契约：一个进程连续执行多条命令，单条失败不影响后续。
 * 依赖本机 node 与 adapter-host 构建产物，缺失时跳过。
 */
public class BskServeSessionTest {

    @Test
    public void reusesOneProcessForSequentialCommands() {
        Path script = locateServeScript();
        Assume.assumeTrue("bsk serve 脚本不存在，跳过", script != null);
        Assume.assumeTrue("node 不可用，跳过", nodeAvailable());

        try (BskServeSession session = new BskServeSession(script.toString(), 0)) {
            for (int i = 0; i < 3; i++) {
                CliResult result = session.exec(invocation("--help"));
                assertEquals("第 " + (i + 1) + " 条命令应成功", 0, result.getExitCode());
                assertTrue("第 " + (i + 1) + " 条命令应有输出", result.getStdout().length() > 100);
            }
        }
    }

    @Test
    public void isolatesFailureAndKeepsSessionAlive() {
        Path script = locateServeScript();
        Assume.assumeTrue("bsk serve 脚本不存在，跳过", script != null);
        Assume.assumeTrue("node 不可用，跳过", nodeAvailable());

        try (BskServeSession session = new BskServeSession(script.toString(), 0)) {
            CliResult bad = session.exec(invocation("--definitely-not-a-flag"));
            assertNotEquals("非法参数应失败", 0, bad.getExitCode());
            CliResult good = session.exec(invocation("--help"));
            assertEquals("失败后会话仍可继续", 0, good.getExitCode());
        }
    }

    private static CliInvocation invocation(String arg) {
        return CliInvocation.builder()
                .tool("node")
                .args(List.of(arg))
                .timeoutMs(60_000L)
                .build();
    }

    private static Path locateServeScript() {
        Path root = Path.of("").toAbsolutePath();
        while (root != null) {
            Path candidate = root.resolve("Cute-BrowserStack/adapter-host/scripts/bsk-serve.mjs");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            root = root.getParent();
        }
        return null;
    }

    private static boolean nodeAvailable() {
        try {
            Process process = new ProcessBuilder("node", "-v").redirectErrorStream(true).start();
            return process.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
