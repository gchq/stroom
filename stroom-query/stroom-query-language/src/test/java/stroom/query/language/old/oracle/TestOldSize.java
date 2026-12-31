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

package stroom.query.language.old.oracle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// How an old size was read, as `SimpleDurationUtil.parse()` read it at commit `3d7f4ca611`.
class TestOldSize {

    @ParameterizedTest
    @CsvSource({
            "100ns, 100, NANOSECONDS",
            "1ms, 1, MILLISECONDS",
            "30s, 30, SECONDS",
            "5m, 5, MINUTES",
            "1h, 1, HOURS",
            "7d, 7, DAYS",
            "7D, 7, DAYS",
            "1w, 1, WEEKS",
            "1W, 1, WEEKS",
            "1M, 1, MONTHS",
            "1y, 1, YEARS",
            "1Y, 1, YEARS",
            "0m, 0, MINUTES",
            "' 7d ', 7, DAYS",
            "9000000000000000000h, 9000000000000000000, HOURS"})
    void readsANumberAndAUnit(final String text, final long time, final OldUnit unit) {
        assertThat(OldSize.parse(text)).isEqualTo(new OldSize(time, unit));
    }

    // A unit in the wrong case, a sign, a fraction, a space inside and a number too long for a long.
    @ParameterizedTest
    @ValueSource(strings = {"", "d", "7", "7 d", "-7d", "1.5h", "1H", "1S", "1MS", "PT1H", "1mo", "7days",
            "99999999999999999999h"})
    void textThatIsNotASize(final String text) {
        assertThatThrownBy(() -> OldSize.parse(text))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Format of duration string is invalid: " + text.trim());
    }

    @Test
    void sizeIsShownAsItWasWritten() {
        assertThat(new OldSize(7, OldUnit.DAYS)).hasToString("7d");
        assertThat(new OldSize(1, OldUnit.MONTHS)).hasToString("1M");
        assertThat(OldSize.parse("5m")).hasToString("5m");
        assertThat(OldUnit.MILLISECONDS.shortForm()).isEqualTo("ms");
    }

    @Test
    void sizeNeedsAUnit() {
        assertThatThrownBy(() -> new OldSize(1, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> OldSize.parse(null)).isInstanceOf(NullPointerException.class);
    }
}
