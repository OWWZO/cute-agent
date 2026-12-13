package org.wwz.ai.test.domain.skill;

import org.junit.Assert;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * bsk-browser skill 的 argv 写法必须和 CLI 一致。
 * <p>skill 是模型唯一的命令面文档；写反了参数位置，模型每次都会撞同一个错误。</p>
 */
public class BskBrowserSkillContractTest {

    @Test
    public void skillMatchesCliArgvContract() throws Exception {
        String text = Files.readString(repoRoot().resolve("runtime/skills/bsk-browser/SKILL.md"),
                StandardCharsets.UTF_8);

        for (String line : text.split("\n")) {
            if (line.contains("tab select --tab-id")
                    && !line.contains("wrong")
                    && !line.contains("错误")) {
                Assert.fail("把错误的 tab select --tab-id 当成了正确写法：" + line.strip());
            }
        }
        Assert.assertFalse("allowFailure 已取消", text.contains("allowFailure"));
        Assert.assertTrue("必须说明 --session 是全局参数", text.contains("--session <name>"));
        Assert.assertTrue("必须给出 tab create --url 写法", text.contains("tab create --url"));
        Assert.assertTrue("必须给出 tab select 位置参数写法", text.contains("tab select <id>"));
    }

    private static Path repoRoot() {
        Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (current != null) {
            if (Files.isDirectory(current.resolve("runtime/skills"))) {
                return current;
            }
            current = current.getParent();
        }
        throw new IllegalStateException("找不到仓库根（runtime/skills 不存在）");
    }
}
