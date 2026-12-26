package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.content.HotspotTranslationService;
import org.wwz.ai.domain.hotspot.content.ArticleIdentity;
import org.wwz.ai.domain.hotspot.content.HotspotTranslationRepository;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.selection.SelectionConfig;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class QuoteTranslationBatchTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");

    @Test
    public void reusesOwnPostTranslationWithoutCallingModel() {
        HotspotTranslationRepository repository = Mockito.mock(HotspotTranslationRepository.class);
        HotspotModelPort model = Mockito.mock(HotspotModelPort.class);
        Mockito.when(repository.listQuotesNeedingTranslation(Mockito.any(), Mockito.anyInt()))
                .thenReturn(List.of(new HotspotTranslationRepository.QuotedPost(
                        "120", "OpenAI released a new model today", null, null, "OpenAI 今天发布了新模型")));
        HotspotTranslationService service = new HotspotTranslationService(repository, model, pack());

        int stored = service.translatePendingQuotes(NOW, 30);

        Assert.assertEquals(1, stored);
        ArgumentCaptor<HotspotTranslationRepository.QuoteTranslationRecord> captor =
                ArgumentCaptor.forClass(HotspotTranslationRepository.QuoteTranslationRecord.class);
        Mockito.verify(repository).saveQuote(captor.capture());
        Assert.assertEquals("120", captor.getValue().tweetId());
        Assert.assertEquals("OpenAI 今天发布了新模型", captor.getValue().textZh());
        Assert.assertEquals("reused", captor.getValue().origin());
        Assert.assertEquals(ArticleIdentity.contentHash("OpenAI released a new model today", "", ""),
                captor.getValue().textHash());
        Mockito.verifyNoInteractions(model);
    }

    @Test
    public void translatesQuotedPostWithModelWhenNoOwnTranslation() {
        HotspotTranslationRepository repository = Mockito.mock(HotspotTranslationRepository.class);
        HotspotModelPort model = Mockito.mock(HotspotModelPort.class);
        Mockito.when(repository.listQuotesNeedingTranslation(Mockito.any(), Mockito.anyInt()))
                .thenReturn(List.of(new HotspotTranslationRepository.QuotedPost(
                        "121", "Anthropic ships a new coding model for developers", null, null, null)));
        Mockito.when(model.complete(Mockito.any())).thenReturn(HotspotModelPort.ModelCompletion.builder()
                .receiptId(1L).model("test").content("{\"t\":[\"Anthropic 面向开发者推出新的编程模型\"]}")
                .build());
        HotspotTranslationService service = new HotspotTranslationService(repository, model, pack());

        int stored = service.translatePendingQuotes(NOW, 30);

        Assert.assertEquals(1, stored);
        ArgumentCaptor<HotspotTranslationRepository.QuoteTranslationRecord> captor =
                ArgumentCaptor.forClass(HotspotTranslationRepository.QuoteTranslationRecord.class);
        Mockito.verify(repository).saveQuote(captor.capture());
        Assert.assertEquals("Anthropic 面向开发者推出新的编程模型", captor.getValue().textZh());
        Assert.assertEquals("model", captor.getValue().origin());
    }

    @Test
    public void skipsUnchangedChineseAndLinkOnlyQuotes() {
        HotspotTranslationRepository repository = Mockito.mock(HotspotTranslationRepository.class);
        HotspotModelPort model = Mockito.mock(HotspotModelPort.class);
        String english = "OpenAI released a new model today";
        Mockito.when(repository.listQuotesNeedingTranslation(Mockito.any(), Mockito.anyInt()))
                .thenReturn(List.of(
                        new HotspotTranslationRepository.QuotedPost(
                                "122", english, ArticleIdentity.contentHash(english, "", ""), "已有译文", null),
                        new HotspotTranslationRepository.QuotedPost(
                                "123", "OpenAI 今天发布了新模型，值得关注。", null, null, null),
                        new HotspotTranslationRepository.QuotedPost(
                                "124", "https://example.com/a", null, null, null)));
        HotspotTranslationService service = new HotspotTranslationService(repository, model, pack());

        Assert.assertEquals(0, service.translatePendingQuotes(NOW, 30));
        Mockito.verifyNoInteractions(model);
        Mockito.verify(repository, Mockito.never()).saveQuote(Mockito.any());
    }

    private static HotspotIndustryPack pack() {
        return HotspotIndustryPack.builder()
                .prompts(Map.of("translate-post", "translate-post"))
                .selection(SelectionConfig.builder().build())
                .entities(List.of())
                .build();
    }
}
