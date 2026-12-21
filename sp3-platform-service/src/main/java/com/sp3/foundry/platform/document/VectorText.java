package com.sp3.foundry.platform.document;

/** Converts a vector to pgvector's text form, "[0.1,0.2,...]", refusing values a database could not compare (NaN, infinity). */
public final class VectorText {

    private VectorText() {}

    public static String of(float[] vector) {
        if (vector == null || vector.length == 0) {
            throw new IllegalArgumentException("A vector needs at least one value");
        }
        StringBuilder sb = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            if (!Float.isFinite(vector[i])) {
                throw new IllegalArgumentException("A vector must not contain NaN or infinity");
            }
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        return sb.append(']').toString();
    }
}
