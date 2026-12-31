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
        assertThat(read(hex)).isEqualTo(instant);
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
        assertThat(read(HexFormat.of().formatHex(bytes))).isEqualTo(instant);
    }

    @Test
    void ends() {
        for (final Instant instant : new Instant[]{TextReader.MIN_DATE_TIME, TextReader.MAX_DATE_TIME}) {
            assertThat(read(HexFormat.of().formatHex(CompactTime.writeDateTime(instant)))).isEqualTo(instant);
        }
        assertThatThrownBy(() -> CompactTime.writeDateTime(Instant.parse("+10000-01-01T00:00:00Z")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // The reader asks for exactly the bytes that were written, so a value marks its own end.
    private static Instant read(final String hex) {
        final byte[] bytes = HexFormat.of().parseHex(hex);
        final int[] next = {0};
        final IntSupplier supplier = () -> bytes[next[0]++];
        final Instant value = CompactTime.readDateTime(supplier);
        assertThat(next[0]).isEqualTo(bytes.length);
        return value;
    }
}
