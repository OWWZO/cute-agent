package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.events.HotspotHeatService;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * T154 校准基线：精选阈值、措辞规则、归组阈值和热度参数必须与黄金样本采集时的参照版本一致。
 */
public class HotspotCalibrationParityTest {

    @Test
    public void selectionThresholdsMatchGoldenBaseline() throws IOException {
        JSONObject selection = resourceJson("hotspot/selection.json");
        JSONObject expected = resourceJson("hotspot/golden/manifest.json")
                .getJSONObject("thresholdsAtCapture").getJSONObject("selection");
        JSONObject thresholds = selection.getJSONObject("thresholds");
        Assert.assertEquals(expected.getDoubleValue("T1"), thresholds.getDoubleValue("T1"), 0.0001d);
        Assert.assertEquals(expected.getDoubleValue("T1_5"), thresholds.getDoubleValue("T1_5"), 0.0001d);
        Assert.assertEquals(expected.getDoubleValue("T2"), thresholds.getDoubleValue("T2"), 0.0001d);
        Assert.assertEquals(expected.getDoubleValue("ecosystem"),
                selection.getJSONObject("classes").getJSONObject("ecosystem").getDoubleValue("threshold"), 0.0001d);
        Assert.assertEquals(expected.getDoubleValue("leaderboard"),
                selection.getJSONObject("classes").getJSONObject("leaderboard").getDoubleValue("threshold"), 0.0001d);
        Assert.assertEquals(expected.getIntValue("understandFloor"), selection.getIntValue("understandFloor"));
        Assert.assertEquals(expected.getIntValue("browseFloor"), selection.getIntValue("browseFloor"));
    }

    @Test
    public void wordingRulesMatchEmptyReferenceSet() throws IOException {
        JSONObject wording = resourceJson("hotspot/wording.json");
        JSONArray readerWording = wording.getJSONArray("readerWording");
        Assert.assertNotNull(readerWording);
        Assert.assertTrue("AIHOT 参照版本的 READER_WORDING 为空，保持同步", readerWording.isEmpty());
    }

    @Test
    public void groupingThresholdsMatchGoldenBaseline() throws IOException {
        JSONObject expected = resourceJson("hotspot/golden/manifest.json")
                .getJSONObject("thresholdsAtCapture").getJSONObject("grouping");
        Assert.assertEquals(expected.getDoubleValue("factAutoCos"), GroupingPolicy.FACT_AUTO_COS, 0.0001d);
        Assert.assertEquals(expected.getDoubleValue("factGrayCos"), GroupingPolicy.FACT_GRAY_COS, 0.0001d);
        Assert.assertEquals(expected.getDoubleValue("storyGrayCos"), GroupingPolicy.STORY_GRAY_COS, 0.0001d);
        Assert.assertEquals(0.82d, GroupingPolicy.GRAY_SAME_STORY_MIN_CONF, 0.0001d);
        Assert.assertEquals(0.78d, GroupingPolicy.GRAY_SAME_OCC_MIN_CONF, 0.0001d);
    }

    @Test
    public void heatParametersMatchGoldenBaseline() throws IOException {
        JSONObject expected = resourceJson("hotspot/golden/manifest.json")
                .getJSONObject("thresholdsAtCapture").getJSONObject("heat");
        Assert.assertEquals(expected.getIntValue("windowHours"), HotspotHeatService.HEAT_WINDOW_HOURS);
        Assert.assertEquals(expected.getIntValue("halfLifeHours"), HotspotHeatService.HALF_LIFE_HOURS);
        Assert.assertEquals(expected.getIntValue("minParticipants"), HotspotHeatService.MIN_PARTICIPANTS);
    }

    private static JSONObject resourceJson(String name) throws IOException {
        ClassLoader loader = HotspotCalibrationParityTest.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(name)) {
            Assert.assertNotNull("missing resource " + name, in);
            return JSON.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
