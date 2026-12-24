package org.wwz.ai.domain.hotspot.selection;

import lombok.Builder;
import lombok.Value;

import java.util.regex.Pattern;

@Value
@Builder
public class WordingRule {
    Pattern pattern;
    String replacement;
}
