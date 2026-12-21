package com.sp3.foundry.platform.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Plain unit tests for the settings and helpers of EPIC-06. */
class IndexingRulesTest {

    @Test
    @DisplayName("vector text: pgvector format, refuses NaN, infinity and empty vectors")
    void vectorText() {
        assertThat(VectorText.of(new float[] {0.5f, -1f, 2f})).isEqualTo("[0.5,-1.0,2.0]");
        assertThat(VectorText.of(new float[] {1e-7f})).isEqualTo("[1.0E-7]");
        assertThatThrownBy(() -> VectorText.of(new float[] {1f, Float.NaN})).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VectorText.of(new float[] {Float.POSITIVE_INFINITY})).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VectorText.of(new float[0])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VectorText.of(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("settings: defaults and range checks")
    void settings() {
        IndexingProperties d = new IndexingProperties(null, null, null, null, null, null);
        assertThat(d.enabled()).isTrue();
        assertThat(d.batchSize()).isEqualTo(32);
        assertThat(d.maxAttempts()).isEqualTo(3);
        assertThat(d.leaseSeconds()).isEqualTo(300);
        assertThat(d.backoffSeconds()).isEqualTo(30);
        assertThat(d.pollMillis()).isEqualTo(5000);
        assertThatThrownBy(() -> new IndexingProperties(null, null, 0, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IndexingProperties(null, null, 257, null, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IndexingProperties(null, null, null, 0, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IndexingProperties(null, null, null, null, 5, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IndexingProperties(null, null, null, null, null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new IndexingProperties(null, 10L, null, null, null, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
