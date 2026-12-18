package org.wwz.ai.infrastructure.gateway;

import org.junit.Assert;
import org.junit.Test;

public class CuteFileGatewayUploadPathTest {

    @Test
    public void keepsFileNameUnderSessionAttachmentDirectory() {
        String path = CuteFileGateway.buildUploadRelativePath("home.png");

        Assert.assertTrue(path.startsWith("attachments/"));
        Assert.assertTrue(path.endsWith("/home.png"));
    }

    @Test
    public void stripsDirectoryTraversalFromFileName() {
        String path = CuteFileGateway.buildUploadRelativePath("../../etc/passwd");

        Assert.assertTrue(path.startsWith("attachments/"));
        Assert.assertTrue(path.endsWith("/passwd"));
        Assert.assertFalse(path.contains(".."));
    }

    @Test
    public void fallsBackForDotAndEmptyNames() {
        for (String name : new String[]{".", "..", "", null}) {
            String path = CuteFileGateway.buildUploadRelativePath(name);
            Assert.assertTrue(path.startsWith("attachments/"));
            Assert.assertTrue(path.endsWith("/uploaded-file"));
        }
    }
}
