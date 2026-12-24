package org.wwz.ai.domain.hotspot.events;

public enum ConflictLevel {
    HARD_M(3), HARD_D(2), DIFF_OCC(1);

    private final int rank;

    ConflictLevel(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }
}
