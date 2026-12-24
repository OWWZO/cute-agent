package org.wwz.ai.hotspot;

import org.junit.Assume;
import org.junit.Test;

public class HotspotQualityEvalTest {

    @Test
    public void runWhenExplicitlyEnabled() throws Exception {
        Assume.assumeTrue("true".equalsIgnoreCase(System.getenv("HOTSPOT_QUALITY_EVAL")));
        HotspotQualityEvalCli.run(new String[0]);
    }
}
