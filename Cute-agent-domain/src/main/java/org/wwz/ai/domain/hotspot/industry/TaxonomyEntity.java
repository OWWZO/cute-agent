package org.wwz.ai.domain.hotspot.industry;

import lombok.Builder;
import lombok.Value;

import java.util.List;
import java.util.regex.Pattern;

@Value
@Builder
public class TaxonomyEntity {
    String id;
    String name;
    List<String> aliases;
    List<Pattern> patterns;

    public String searchableText() {
        return (name == null ? "" : name) + " " + String.join(" ", aliases == null ? List.of() : aliases);
    }
}
