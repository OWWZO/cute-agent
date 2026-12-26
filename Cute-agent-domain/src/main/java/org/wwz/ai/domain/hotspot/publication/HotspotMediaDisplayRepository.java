package org.wwz.ai.domain.hotspot.publication;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

public interface HotspotMediaDisplayRepository {

    List<String> listTranslationBodyHtml(String articleId, int minRevision);

    Map<String, String> listDisplays(String articleId);

    Set<String> listDisplayedHashesElsewhere(Collection<String> urlHashes, String articleId);

    void deleteDisplays(String articleId, Collection<String> urlHashes);

    void insertDisplays(String articleId, Map<String, String> hashToUrl);

    void revoke(Collection<String> urlHashes, Instant expiresAt);

    void deleteRevocations(Collection<String> urlHashes);
}
