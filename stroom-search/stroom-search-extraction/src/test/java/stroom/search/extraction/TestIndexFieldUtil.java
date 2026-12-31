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

package stroom.search.extraction;

import stroom.index.shared.LuceneIndexField;
import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.ValDuration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestIndexFieldUtil {

    @Test
    void typedValueIsRead() {
        assertThat(IndexFieldUtil.convertValue(field(FieldType.DURATION), "1h"))
                .isEqualTo(ValDuration.create(Duration.ofHours(1)));
    }

    // A value that can't be read is an error, as it is for the other types, so the indexing filter reports it.
    @ParameterizedTest
    @EnumSource(value = FieldType.class, names = {"DURATION", "DECIMAL", "DAY", "IPV4_ADDRESS"})
    void typedValueThatCantBeReadIsAnError(final FieldType type) {
        assertThatThrownBy(() -> IndexFieldUtil.convertValue(field(type), "nonsense"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'nonsense' can't be read as a value of type " + type.getDisplayValue())
                .hasMessageContaining("'f'");
    }

    // An index holds a duration as nanoseconds in 64 bits, so one that is longer is not stored as the longest that
    // fits, which would be another duration, but is an error that the indexing filter reports.
    @Test
    void durationThatAnIndexCantHoldIsAnError() {
        assertThat(IndexFieldUtil.convertValue(field(FieldType.DURATION), "9223372036854775807ns"))
                .isEqualTo(ValDuration.create(Duration.ofNanos(Long.MAX_VALUE)));
        assertThat(IndexFieldUtil.convertValue(field(FieldType.DURATION), "106751d"))
                .isEqualTo(ValDuration.create(Duration.ofDays(106_751)));
        for (final String text : new String[]{"106752d", "-106752d", "9223372036854775807s"}) {
            assertThatThrownBy(() -> IndexFieldUtil.convertValue(field(FieldType.DURATION), text))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("The duration '" + text + "' is more than an index holds, which is about 292 years "
                                + "either way, so is not stored for the field 'f'");
        }
    }

    @Test
    void noValueIsNull() {
        assertThat(IndexFieldUtil.convertValue(field(FieldType.DAY), null)).isNull();
    }

    private static LuceneIndexField field(final FieldType type) {
        return LuceneIndexField.builder().fldName("f").fldType(type).build();
    }
}
