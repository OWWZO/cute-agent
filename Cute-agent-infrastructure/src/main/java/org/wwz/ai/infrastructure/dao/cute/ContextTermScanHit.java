package org.wwz.ai.infrastructure.dao.cute;

import lombok.Getter;
import lombok.Setter;
import org.wwz.ai.domain.agent.memory.ContextSearchMessage;

/** Keeps the SQL term group alongside the original search-row shape. */
@Getter
@Setter
public class ContextTermScanHit extends ContextSearchMessage {
    private Integer termGroup;
}
