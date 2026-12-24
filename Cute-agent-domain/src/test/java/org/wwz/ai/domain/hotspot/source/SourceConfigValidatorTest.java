package org.wwz.ai.domain.hotspot.source;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.SourceKind;

import java.util.List;

public class SourceConfigValidatorTest {

    @Test
    public void acceptsRepresentativeConfigsForAllSixKinds() {
        SourceConfigValidator.assertSupportedConfig(SourceKind.RSS,
                config("feedUrl", "https://example.com/feed.xml"));
        SourceConfigValidator.assertSupportedConfig(SourceKind.WEB_LIST,
                config("url", "https://example.com/news", "parseMode", "html"));
        SourceConfigValidator.assertSupportedConfig(SourceKind.JSON_LIST,
                config("url", "https://example.com/api", "itemsPath", "data.items"));
        SourceConfigValidator.assertSupportedConfig(SourceKind.X_SEARCH,
                config("query", "OpenAI", "searchType", "Latest"));
        SourceConfigValidator.assertSupportedConfig(SourceKind.MP_ACCOUNT,
                config("wxid", "MzA1MjM0"));
        SourceConfigValidator.assertSupportedConfig(SourceKind.EXTERNAL,
                config("publisherRole", "organization"));
    }

    @Test
    public void rejectsUnknownTopLevelAndNestedKeys() {
        List<String> bad = SourceConfigValidator.unsupportedConfig(SourceKind.RSS,
                config("feedUrl", "https://example.com/feed.xml", "unexpected", true));
        Assert.assertTrue(bad.contains("unexpected"));
        List<String> nested = SourceConfigValidator.unsupportedConfig(SourceKind.WEB_LIST,
                config("url", "https://example.com", "_aihot", config("mystery", 1)));
        Assert.assertTrue(nested.contains("_aihot.mystery"));
        try {
            SourceConfigValidator.assertSupportedConfig(SourceKind.RSS, config());
            Assert.fail("feedUrl should be required");
        } catch (IllegalArgumentException e) {
            Assert.assertTrue(e.getMessage().contains("feedUrl"));
        }
    }

    @Test
    public void validatesPrivateHostWhitelistAndExposesIt() {
        JSONObject valid = config("feedUrl", "https://intranet.example/feed",
                "_aihot", config("privateHosts", new JSONArray(List.of("intranet.example", "*.internal"))));
        SourceConfigValidator.assertSupportedConfig(SourceKind.RSS, valid);
        Assert.assertTrue(SourceConfigValidator.privateHosts(valid).contains("intranet.example"));
        Assert.assertTrue(SourceConfigValidator.privateHosts(valid).contains("*.internal"));

        JSONObject invalid = config("feedUrl", "https://intranet.example/feed",
                "_aihot", config("privateHosts", new JSONArray(List.of(""))));
        List<String> bad = SourceConfigValidator.unsupportedConfig(SourceKind.RSS, invalid);
        Assert.assertTrue(bad.contains("_aihot.privateHosts"));

        JSONObject notArray = config("feedUrl", "https://intranet.example/feed",
                "_aihot", config("privateHosts", "intranet.example"));
        Assert.assertTrue(SourceConfigValidator.unsupportedConfig(SourceKind.RSS, notArray)
                .contains("_aihot.privateHosts"));
    }

    @Test
    public void identifiesDuplicateEndpointsAndRestrictsReplacement() {
        Source left = source("a", SourceKind.RSS, config("feedUrl", "https://Example.com/feed/"));
        Source right = source("b", SourceKind.RSS, config("feedUrl", "https://example.com/feed"));
        Assert.assertTrue(SourceIdentity.isDuplicate(left, right));
        Assert.assertEquals(SourceIdentity.duplicateKey(left), SourceIdentity.duplicateKey(right));

        Source web = source("c", SourceKind.WEB_LIST, config("url", "https://example.com/feed"));
        Assert.assertFalse(SourceIdentity.isDuplicate(left, web));

        Assert.assertTrue(SourceConfigValidator.canReplace(SourceKind.RSS, SourceKind.JSON_LIST));
        Assert.assertFalse(SourceConfigValidator.canReplace(SourceKind.X_SEARCH, SourceKind.RSS));
        try {
            SourceConfigValidator.assertReplaceable(SourceKind.X_SEARCH, SourceKind.RSS);
            Assert.fail("X search must not be replaceable by RSS");
        } catch (IllegalArgumentException e) {
            Assert.assertTrue(e.getMessage().contains("不可替换"));
        }
    }

    @Test
    public void normalizesXSearchIdentityByTypeAndQuery() {
        Source a = source("x1", SourceKind.X_SEARCH, config("query", " OpenAI ", "searchType", "LATEST"));
        Source b = source("x2", SourceKind.X_SEARCH, config("query", "openai", "searchType", "latest"));
        Assert.assertTrue(SourceIdentity.isDuplicate(a, b));
        Source c = source("x3", SourceKind.X_SEARCH, config("query", "openai", "searchType", "Top"));
        Assert.assertFalse(SourceIdentity.isDuplicate(a, c));
    }

    private static JSONObject config(Object... pairs) {
        JSONObject json = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) {
            json.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return json;
    }

    private static Source source(String id, SourceKind kind, JSONObject config) {
        return Source.builder()
                .id(id)
                .name(id)
                .kind(kind)
                .config(config)
                .build();
    }
}
