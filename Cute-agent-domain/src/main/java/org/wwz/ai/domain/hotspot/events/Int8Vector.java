package org.wwz.ai.domain.hotspot.events;

import java.util.Arrays;

/**
 * 256 维 int8 量化向量：invQNorm 让点积无需开方。
 */
public final class Int8Vector {

    private final float invQNorm;
    private final byte[] data;

    public Int8Vector(float invQNorm, byte[] data) {
        this.invQNorm = invQNorm;
        this.data = data == null ? new byte[0] : Arrays.copyOf(data, data.length);
    }

    public float invQNorm() {
        return invQNorm;
    }

    public byte[] data() {
        return Arrays.copyOf(data, data.length);
    }

    public byte[] rawData() {
        return data;
    }

    public int dimensions() {
        return data.length;
    }
}
