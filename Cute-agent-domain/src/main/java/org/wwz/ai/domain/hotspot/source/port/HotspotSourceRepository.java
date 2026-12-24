package org.wwz.ai.domain.hotspot.source.port;

import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.FetchRunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HotspotSourceRepository {

    boolean existsById(String id);

    void insert(Source source);

    Optional<Source> findById(String id);

    List<Source> listEnabled();

    List<Source> listAll();

    List<Source> listDue(Instant now);

    void update(Source source);

    Long insertFetchRun(String sourceId, Instant startedAt);

    void finishFetchRun(Long runId, FetchRunStatus status, int foundCount, int newCount,
                        String error, Object detail);
}
