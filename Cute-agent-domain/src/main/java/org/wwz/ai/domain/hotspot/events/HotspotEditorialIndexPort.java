package org.wwz.ai.domain.hotspot.events;

import org.wwz.ai.domain.hotspot.events.GroupingPolicy.IndexedFact;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.StoryCandidate;

import java.time.Instant;
import java.util.List;

public interface HotspotEditorialIndexPort {

    List<IndexedFact> activeFacts(Instant now);

    List<StoryCandidate> activeStories(Instant now);

    void upsert(IndexedFact fact);

    void removeFact(long factId);

    void refresh(Instant now);
}
