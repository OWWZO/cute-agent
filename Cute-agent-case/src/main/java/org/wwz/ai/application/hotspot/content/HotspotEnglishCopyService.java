package org.wwz.ai.application.hotspot.content;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.operations.HotspotEnglishCopyRepository;
import org.wwz.ai.domain.hotspot.operations.HotspotEnglishCopyRepository.Untranslated;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 英文版文案：公开精选内容的标题、摘要、推荐理由批量翻译并缓存；未命中时回退中文。
 */
@Slf4j
@Service
public class HotspotEnglishCopyService {

    private static final int BATCH = 20;

    private final HotspotEnglishCopyRepository repository;
    private final HotspotModelPort modelPort;
    private final HotspotIndustryPack industry;

    public HotspotEnglishCopyService(HotspotEnglishCopyRepository repository,
                                     HotspotModelPort modelPort,
                                     HotspotIndustryPack industry) {
        this.repository = repository;
        this.modelPort = modelPort;
        this.industry = industry;
    }

    public Map<String, String> lookup(List<String> zhTexts) {
        if (zhTexts == null || zhTexts.isEmpty()) {
            return Map.of();
        }
        List<String> distinct = zhTexts.stream()
                .filter(text -> text != null && !text.isBlank())
                .distinct().toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        return repository.findEnglish(distinct);
    }

    public int translatePending(int limit) {
        List<Untranslated> pending = repository.listUntranslatedPublicTexts(limit);
        if (pending == null || pending.isEmpty()) {
            return 0;
        }
        int saved = 0;
        for (int start = 0; start < pending.size(); start += BATCH) {
            List<Untranslated> batch = pending.subList(start, Math.min(pending.size(), start + BATCH));
            saved += translateBatch(batch);
        }
        return saved;
    }

    private int translateBatch(List<Untranslated> batch) {
        JSONArray texts = new JSONArray();
        for (int i = 0; i < batch.size(); i++) {
            JSONObject row = new JSONObject();
            row.put("id", i);
            row.put("kind", batch.get(i).kind());
            row.put("zh", batch.get(i).zh());
            texts.add(row);
        }
        JSONObject user = new JSONObject();
        user.put("texts", texts);
        user.put("names", Map.of());
        String userPrompt = user.toJSONString();
        HotspotModelPort.ModelCompletion completion;
        try {
            completion = modelPort.complete(HotspotModelPort.ModelRequest.builder()
                    .logicalKey("translate-copy-en:" + HotspotJson.sha256(userPrompt).substring(0, 24))
                    .purpose("translate_copy_en")
                    .subject("english-copy:" + batch.get(0).zh().length() + "x" + batch.size())
                    .promptVersion(industry.promptVersion("translate-copy-en"))
                    .systemPrompt(industry.renderPrompt("translate-copy-en",
                            Map.of("siteName", "AI热点", "glossary", "")))
                    .userPrompt(userPrompt)
                    .temperature(0.0d)
                    .build());
        } catch (RuntimeException e) {
            log.warn("Hotspot English copy translation failed: {}", e.getMessage());
            return 0;
        }
        JSONObject parsed = HotspotJson.parseObject(completion.getContent());
        JSONArray items = parsed == null ? null : parsed.getJSONArray("t");
        Map<Integer, String> translated = new LinkedHashMap<>();
        if (items != null) {
            for (Object raw : items) {
                if (raw instanceof JSONObject item) {
                    Integer id = item.getInteger("id");
                    String en = item.getString("en");
                    if (id != null && en != null && !en.isBlank()) {
                        translated.put(id, en.trim());
                    }
                }
            }
        }
        int saved = 0;
        for (int i = 0; i < batch.size(); i++) {
            Untranslated source = batch.get(i);
            String en = translated.get(i);
            if (en == null || en.isBlank()) {
                repository.recordFailure(source.zh(), source.kind());
                continue;
            }
            repository.save(source.zh(), en, source.kind());
            saved++;
        }
        return saved;
    }
}
