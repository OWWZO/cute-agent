package org.wwz.ai.application.hotspot.job;

import org.wwz.ai.domain.hotspot.model.Job;

public interface HotspotJobHandler {

    String queue();

    void handle(Job job) throws Exception;
}
