/*
 * Copyright 2026 Crown Copyright
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package stroom.query.language.functions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDurationBytes {

    private static final Duration MAX_MILLIS = Duration.ofMillis(Long.MAX_VALUE);
    private static final Duration MIN_MILLIS = Duration.ofMillis(Long.MIN_VALUE);

    @Test
    void wholeMillisecondsOf64BitsAreTheShortForm() {
        for (final long millis : new long[]{0L, 1L, -1L, 999L, -999L, 1_000L, -1_001L, Long.MAX_VALUE,
                Long.MIN_VALUE, Long.MAX_VALUE - 807, Long.MIN_VALUE + 808}) {
            final Duration duration = Duration.ofMillis(millis);
            assertThat(DurationBytes.isWholeMillis(duration)).isTrue();
            assertThat(DurationBytes.toMillis(duration)).isEqualTo(millis);
            assertThat(DurationBytes.wholeMillis(duration)).isEqualTo(millis);
        }
    }

    @Test
    void anyOtherDurationIsTheLongForm() {
        for (final Duration duration : new Duration[]{
                Duration.ofNanos(1L),
                Duration.ofNanos(-1L),
                Duration.ofNanos(999_999L),
                MAX_MILLIS.plusMillis(1),
                MIN_MILLIS.minusMillis(1),
                MAX_MILLIS.plusNanos(1),
                MIN_MILLIS.minusNanos(1),
                Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L),
                Duration.ofSeconds(Long.MIN_VALUE, 1L)}) {
            assertThat(DurationBytes.isWholeMillis(duration)).isFalse();
            assertThatThrownBy(() -> DurationBytes.toMillis(duration)).isInstanceOf(IllegalArgumentException.class);
            final byte[] bytes = DurationBytes.toLongForm(duration);
            assertThat(bytes).hasSize(DurationBytes.LONG_FORM_LENGTH);
            assertThat(DurationBytes.readLongForm(bytes)).isEqualTo(duration);
            assertThat(DurationBytes.readLongForm(ByteBuffer.wrap(bytes))).isEqualTo(duration);
        }
    }

    // The bytes were worked out by hand from the layout, not by this code.
    @ParameterizedTest
    @CsvSource({
            "PT0.000000001S,000000000000000000000001",
            "PT-0.000000001S,ffffffffffffffff3b9ac9ff",
            "PT1.5000005S,00000000000000011dcd66f4"})
    void longFormBytes(final Duration duration, final String hex) {
        assertThat(DurationBytes.toLongForm(duration)).isEqualTo(HexFormat.of().parseHex(hex));
        assertThat(DurationBytes.readLongForm(HexFormat.of().parseHex(hex))).isEqualTo(duration);
    }

    // Any part of a millisecond is cut off towards zero, and milliseconds that don't fit 64 bits are not given.
    @Test
    void wholeMillis() {
        assertThat(DurationBytes.wholeMillis(Duration.ofNanos(-1_500_000L))).isEqualTo(-1L);
        assertThat(DurationBytes.wholeMillis(Duration.ofNanos(1_500_000L))).isEqualTo(1L);
        assertThat(DurationBytes.wholeMillis(Duration.ofNanos(-1L))).isZero();
        assertThat(DurationBytes.wholeMillis(MAX_MILLIS.plusNanos(999_999L))).isEqualTo(Long.MAX_VALUE);
        assertThat(DurationBytes.wholeMillis(MIN_MILLIS.minusNanos(999_999L))).isEqualTo(Long.MIN_VALUE);
        assertThat(DurationBytes.wholeMillis(MAX_MILLIS.plusMillis(1))).isNull();
        assertThat(DurationBytes.wholeMillis(MIN_MILLIS.minusMillis(1))).isNull();
        assertThat(DurationBytes.wholeMillis(Duration.ofSeconds(Long.MAX_VALUE))).isNull();
        assertThat(DurationBytes.wholeMillis(Duration.ofSeconds(Long.MIN_VALUE))).isNull();
    }

    @Test
    void badLongForm() {
        // A thousand million nanoseconds are a second, so are never the nanoseconds of one.
        assertThatThrownBy(() -> DurationBytes.readLongForm(HexFormat.of().parseHex("00000000000000003b9aca00")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DurationBytes.readLongForm(HexFormat.of().parseHex("0000000000000000ffffffff")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DurationBytes.readLongForm(new byte[5]))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
