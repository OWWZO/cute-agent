package org.wwz.ai.domain.hotspot.events;

import lombok.Builder;
import lombok.Value;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Value
@Builder
public class GroupingPack {
    @Builder.Default
    List<EntityPattern> entities = List.of();
    @Builder.Default
    List<String> productFamilies = List.of();
    @Builder.Default
    Map<String, String> familyAliases = Map.of();
    @Builder.Default
    List<String> ambiguousBareFamilies = List.of();
    @Builder.Default
    List<Pattern> hostSurfaces = List.of();
    @Builder.Default
    List<BenchmarkPattern> benchmarks = List.of();
    @Builder.Default
    List<String> researchOrgs = List.of();
    @Builder.Default
    List<String> rollingUrlPrefixes = List.of();

    public record EntityPattern(String id, Pattern pattern) {
    }

    public record BenchmarkPattern(String id, Pattern pattern) {
    }

    public static GroupingPack empty() {
        return GroupingPack.builder().build();
    }
}
