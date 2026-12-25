package org.wwz.ai.domain.agent.runtime.util;

import org.junit.Assert;
import org.junit.Test;

public class StringUtilTextTest {

    @Test
    public void abbreviateTreatsNullEmptyAndWhitespaceAsNoText() {
        Assert.assertEquals("", StringUtil.abbreviate(null, 5));
        Assert.assertEquals("", StringUtil.abbreviate("", 5));
        Assert.assertEquals("", StringUtil.abbreviate(" \t\n", 5));
    }

    @Test
    public void firstNonBlankSkipsNullEmptyAndWhitespaceValues() {
        Assert.assertEquals("value", StringUtil.firstNonBlank(null, "", " \t\n", "  value  "));
        Assert.assertNull(StringUtil.firstNonBlank(null, "", " \t\n"));
    }
}
