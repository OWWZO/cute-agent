package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.MentionTarget;
import org.wwz.ai.application.hotspot.publication.HotspotMentions;
import org.wwz.ai.config.hotspot.HotspotTopicLoader;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;

import java.util.List;

public class HotspotMentionsTest {

    private static HotspotMentions mentions;

    @BeforeClass
    public static void setUp() {
        HotspotTopicCatalog catalog = new HotspotTopicLoader().catalog();
        mentions = new HotspotMentions(catalog);
    }

    @Test
    public void companyTargetsUseNamesAndOrgNamesInFirstMentionOrder() {
        List<MentionTarget> found = mentions.mentionsIn(
                "OpenAI 发布新模型，随后 Google DeepMind 与 OpenAI 再次发声");

        Assert.assertEquals(2, found.size());
        Assert.assertEquals("/topics/openai", found.get(0).href());
        Assert.assertEquals(List.of("OpenAI"), found.get(0).names());
        Assert.assertEquals("/topics/google", found.get(1).href());
        Assert.assertEquals(List.of("Google DeepMind"), found.get(1).names());
    }

    @Test
    public void longerNameWinsInsideLongerName() {
        List<MentionTarget> found = mentions.mentionsIn("阿里巴巴 Qwen 发布新版");

        Assert.assertEquals(1, found.size());
        Assert.assertEquals("/topics/qwen", found.get(0).href());
        Assert.assertEquals(List.of("阿里巴巴", "Qwen"), found.get(0).names());
    }

    @Test
    public void heldSpansAreStillListedForPageLinking() {
        Assert.assertEquals("/topics/cursor",
                mentions.mentionsIn("cursor 更新了功能").get(0).href());
        Assert.assertEquals("/topics/meta",
                mentions.mentionsIn("Metaverse 正在发展").get(0).href());
        Assert.assertEquals("/topics/openai",
                mentions.mentionsIn("MyOpenAI 项目").get(0).href());
        Assert.assertEquals("/topics/openai",
                mentions.mentionsIn("OpenAI-5 发布").get(0).href());
    }

    @Test
    public void mentionLookupKeepsFirstMentionOrderAndDeduplicates() {
        Assert.assertEquals("/topics/openai", mentions.mentionsIn("OpenAI's API").get(0).href());
        List<MentionTarget> repeated = mentions.mentionsIn(List.of("OpenAI 发布", "OpenAI 再次发布"));
        Assert.assertEquals(1, repeated.size());
        Assert.assertEquals(List.of("OpenAI"), repeated.get(0).names());
    }

    @Test
    public void builtinTopicsLinkByAlias() {
        List<MentionTarget> found = mentions.mentionsIn("聊聊 AI Agent、MCP 与 RAG");

        Assert.assertEquals(List.of("/topics/agent", "/topics/mcp", "/topics/rag"),
                found.stream().map(MentionTarget::href).toList());
        Assert.assertEquals(List.of("AI Agent"), found.get(0).names());
        Assert.assertEquals(List.of("MCP"), found.get(1).names());
        Assert.assertEquals(List.of("RAG"), found.get(2).names());
    }

    @Test
    public void sharedNamesHoldTheirPlaceWithoutLinking() {
        HotspotTopicCatalog catalog = new HotspotTopicCatalog(
                List.of(),
                List.of(
                        HotspotTopicCatalog.Topic.builder()
                                .slug("alpha").name("Alpha").group("company")
                                .entityId("alpha").aliases(List.of("Shared")).build(),
                        HotspotTopicCatalog.Topic.builder()
                                .slug("beta").name("Beta").group("company")
                                .entityId("beta").aliases(List.of("Shared")).build()));
        HotspotMentions custom = new HotspotMentions(catalog);

        List<MentionTarget> found = custom.mentionsIn("Shared 与 Alpha 同时出现");

        Assert.assertEquals(2, found.size());
        Assert.assertNull(found.get(0).href());
        Assert.assertEquals(List.of("Shared"), found.get(0).names());
        Assert.assertEquals("/topics/alpha", found.get(1).href());
        Assert.assertEquals(List.of("Alpha"), found.get(1).names());
    }

    @Test
    public void nullAndEmptyTextsAreSkipped() {
        Assert.assertTrue(mentions.mentionsIn((String) null).isEmpty());
        Assert.assertTrue(mentions.mentionsIn(List.of()).isEmpty());
    }
}
