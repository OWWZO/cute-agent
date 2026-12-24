package org.wwz.ai.domain.hotspot.events;

import lombok.Builder;
import lombok.Value;

import java.util.Map;
import java.util.Set;

@Value
@Builder
public class CanonicalSignature {
    String id;
    Set<String> entities;
    Set<String> primarySubjects;
    Set<String> surfaces;
    Set<String> hardwareSkus;
    Set<String> factObjTokens;
    Set<String> rawProper;
    Map<String, Set<String>> titlePvs;
    Map<String, Set<String>> objPvs;
    Map<String, Set<String>> bareProductVers;
    Set<String> standaloneVers;
    Set<String> namedModels;
    Set<String> adapterSeries;
    Set<String> titleBenchmarks;
    Set<String> researchOrgs;
    boolean roundup;
    ActionClass action;
    Set<String> artifacts;
    Set<String> tweetRefs;
    Set<String> slotTokens;
    Set<String> titleEn;
    Set<String> titleZh;
    Set<String> enTokens;
    Set<String> zhTokens;
    Set<String> coreTokens;
    Long effMs;
    boolean dateOnly;
    String sourceId;
    boolean firstParty;
    String titleBoth;
}
