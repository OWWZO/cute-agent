package org.wwz.ai.test.domain.websearch;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.common.WebSearchTool;

public class WebSearchToolDescriptionTest {

    @Test
    public void descriptionCarriesCurrentDateTimezoneAndExactDateInputs() {
        String description = new WebSearchTool().getDescription();

        Assert.assertTrue(description.contains("Current date:"));
        Assert.assertTrue(description.contains("start_date / end_date"));
        Assert.assertTrue(description.contains("YYYY-MM-DD"));
        Assert.assertTrue(description.contains("include_images"));
        Assert.assertFalse(description.contains("time_range"));
        Assert.assertFalse(description.toLowerCase().contains("best-effort"));
        Assert.assertFalse(description.contains("尽力而为"));
    }
}
