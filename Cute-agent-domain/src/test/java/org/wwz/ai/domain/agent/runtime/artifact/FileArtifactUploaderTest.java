package org.wwz.ai.domain.agent.runtime.artifact;

import org.junit.Assert;
import org.junit.Test;

public class FileArtifactUploaderTest {

    @Test
    public void defaultAutogenFileNameIsUniqueAndStableInShape() {
        String first = FileArtifactUploader.defaultAutogenFileName();
        String second = FileArtifactUploader.defaultAutogenFileName();

        Assert.assertTrue(first.matches("autogen_\\d{14}_[0-9a-f]{4}"));
        Assert.assertNotEquals(first, second);
    }
}
