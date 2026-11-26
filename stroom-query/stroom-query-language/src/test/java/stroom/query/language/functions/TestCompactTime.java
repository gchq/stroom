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

import stroom.query.language.types.TextReader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.function.IntSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestCompactTime {

    // The bytes were worked out by hand from the layout, not by this code.
    @ParameterizedTest
    @CsvSource({
            "2024-07-01T10:00:00.123456789Z,1dbc28ea411eee4715",
            "2024-07-01T10:00:00.123456Z,1dbc28ea411eee40"})
    void datetimeBytes(final Instant instant, final String hex) {
        assertThat(CompactTime.writeDateTime(instant)).isEqualTo(HexFormat.of().parseHex(hex));
        assertThat(read(hex, true)).isEqualTo(instant);
    }

    @ParameterizedTest
    @CsvSource({
            "PT-0.0015S,7ffffffffffcd7d0",
            "PT0.000000001S,80000000008010020080"})
    void durationBytes(final Duration duration, final String hex) {
        assertThat(CompactTime.writeDuration(duration)).isEqualTo(HexFormat.of().parseHex(hex));
        assertThat(read(hex, false)).isEqualTo(duration);
    }

    // 5 bytes for whole seconds, 7 for milliseconds, 8 for microseconds and 9 for nanoseconds.
    @ParameterizedTest
    @CsvSource({
            "2024-07-01T10:00:00Z,5",
            "2024-07-01T10:00:00.005Z,7",
            "2024-07-01T10:00:00.000005Z,8",
            "2024-07-01T10:00:00.000000005Z,9",
            "0001-01-01T00:00:00Z,5",
            "9999-12-31T23:59:59.999999999Z,9",
            "1969-12-31T23:59:59.999999999Z,9"})
    void datetimeLengths(final Instant instant, final int length) {
        final byte[] bytes = CompactTime.writeDateTime(instant);
        assertThat(bytes).hasSize(length);
        assertThat(read(HexFormat.of().formatHex(bytes), true)).isEqualTo(instant);
    }

    // 6 bytes for whole seconds, 7 for milliseconds, 8 for microseconds and 10 for nanoseconds.
    @ParameterizedTest
    @CsvSource({
            "PT1S,6",
            "PT1.005S,7",
            "PT1.000005S,8",
            "PT1.000000005S,10",
            "PT0S,6",
            "PT-0.000000001S,10",
            "PT-1H,6"})
    void durationLengths(final Duration duration, final int length) {
        final byte[] bytes = CompactTime.writeDuration(duration);
        assertThat(bytes).hasSize(length);
        assertThat(read(HexFormat.of().formatHex(bytes), false)).isEqualTo(duration);
    }

    @Test
    void ends() {
        for (final Duration duration : new Duration[]{TextReader.MAX_DURATION, TextReader.MAX_DURATION.negated()}) {
            assertThat(read(HexFormat.of().formatHex(CompactTime.writeDuration(duration)), false))
                    .isEqualTo(duration);
        }
        assertThatThrownBy(() -> CompactTime.writeDateTime(Instant.parse("+10000-01-01T00:00:00Z")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CompactTime.writeDuration(Duration.ofSeconds(1L << 40)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // The reader asks for exactly the bytes that were written, so a value marks its own end.
    private static Object read(final String hex, final boolean dateTime) {
        final byte[] bytes = HexFormat.of().parseHex(hex);
        final int[] next = {0};
        final IntSupplier supplier = () -> bytes[next[0]++];
        final Object value = dateTime
                ? CompactTime.readDateTime(supplier)
                : CompactTime.readDuration(supplier);
        assertThat(next[0]).isEqualTo(bytes.length);
        return value;
    }
}
