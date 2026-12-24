package org.wwz.ai.domain.hotspot.operations;

public interface HotspotIngestRepository {

    void insertEvent(String client, String kind, String status, Object summary, String error);
}
