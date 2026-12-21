package org.wwz.ai.domain.agent.runtime.artifact;

import org.junit.Assert;
import org.junit.Test;

public class FileArtifactUploaderTest {

    @Test
    public void defaultAutogenFileNameIsUniqueAndStableInShape() {
        String first = FileArtifactUploader.defaultAutogenFileName();
        String second = FileArtifactUploader.defaultAutogenFileName();

        Assert.assertTrue(first.matches("autogen_\\d{17}_[0-9a-f]{8}"));
        Assert.assertNotEquals(first, second);
    }

    @Test
    public void batchInSameMillisecondNeverCollides() {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (int index = 0; index < 2_000; index++) {
            Assert.assertTrue(names.add(FileArtifactUploader.defaultAutogenFileName()));
        }
    }
}
