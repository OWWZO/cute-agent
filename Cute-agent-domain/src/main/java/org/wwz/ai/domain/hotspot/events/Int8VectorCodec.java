package org.wwz.ai.domain.hotspot.events;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * [0..3] 大端 float32 invQNorm，[4..] signed int8 坐标。
 */
public final class Int8VectorCodec {

    private static final int SCALE = 127;

    private Int8VectorCodec() {
    }

    public static byte[] encode(float[] vector) {
        if (vector == null) {
            return null;
        }
        int dims = vector.length;
        byte[] out = new byte[4 + dims];
        float maxAbs = 0f;
        for (float value : vector) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("Cannot encode non-finite embedding coordinate");
            }
            float abs = Math.abs(value);
            if (abs > maxAbs) {
                maxAbs = abs;
            }
        }
        if (maxAbs == 0f) {
            return out;
        }
        float scale = SCALE / maxAbs;
        long qNormSq = 0L;
        for (int i = 0; i < dims; i++) {
            int q = (int) Math.floor(vector[i] * scale + 0.5d);
            q = Math.max(-127, Math.min(127, q));
            qNormSq += (long) q * q;
            out[4 + i] = (byte) q;
        }
        float invQNorm = qNormSq > 0 ? (float) (1.0d / Math.sqrt(qNormSq)) : 0f;
        ByteBuffer.wrap(out, 0, 4).order(ByteOrder.BIG_ENDIAN).putFloat(invQNorm);
        return out;
    }

    public static byte[] encode(List<Float> vector) {
        if (vector == null) {
            return null;
        }
        float[] values = new float[vector.size()];
        for (int i = 0; i < values.length; i++) {
            Float value = vector.get(i);
            values[i] = value == null ? 0f : value;
        }
        return encode(values);
    }

    public static Int8Vector decode(byte[] buf) {
        if (buf == null || buf.length < 5) {
            return null;
        }
        float invQNorm = ByteBuffer.wrap(buf, 0, 4).order(ByteOrder.BIG_ENDIAN).getFloat();
        if (!Float.isFinite(invQNorm) || invQNorm < 0f) {
            return null;
        }
        byte[] data = new byte[buf.length - 4];
        System.arraycopy(buf, 4, data, 0, data.length);
        return new Int8Vector(invQNorm, data);
    }

    public static float[] decodeToFloat(Int8Vector vector) {
        if (vector == null) {
            return new float[0];
        }
        byte[] data = vector.rawData();
        float[] out = new float[data.length];
        if (vector.invQNorm() == 0f) {
            return out;
        }
        for (int i = 0; i < data.length; i++) {
            out[i] = data[i] * vector.invQNorm();
        }
        return out;
    }

    public static float dot(Int8Vector a, Int8Vector b) {
        if (a == null || b == null || a.dimensions() == 0
                || a.dimensions() != b.dimensions()
                || a.invQNorm() == 0f || b.invQNorm() == 0f) {
            return 0f;
        }
        byte[] left = a.rawData();
        byte[] right = b.rawData();
        long dot = 0L;
        for (int i = 0; i < left.length; i++) {
            dot += (long) left[i] * right[i];
        }
        return (float) (dot * a.invQNorm() * b.invQNorm());
    }

    public static Int8Vector average(List<Int8Vector> vectors) {
        if (vectors == null || vectors.isEmpty()) {
            return null;
        }
        int dims = vectors.stream().filter(v -> v != null && v.dimensions() > 0)
                .findFirst().map(Int8Vector::dimensions).orElse(0);
        if (dims == 0) {
            return null;
        }
        double[] acc = new double[dims];
        int used = 0;
        for (Int8Vector vector : vectors) {
            if (vector == null || vector.dimensions() != dims || vector.invQNorm() == 0f) {
                continue;
            }
            byte[] data = vector.rawData();
            for (int i = 0; i < dims; i++) {
                acc[i] += data[i] * vector.invQNorm();
            }
            used++;
        }
        if (used == 0) {
            return vectors.get(0);
        }
        float[] values = new float[dims];
        for (int i = 0; i < dims; i++) {
            values[i] = (float) acc[i];
        }
        return decode(encode(values));
    }
}
