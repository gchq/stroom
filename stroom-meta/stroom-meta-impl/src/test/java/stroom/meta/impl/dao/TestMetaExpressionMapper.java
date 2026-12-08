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

package stroom.meta.impl.dao;

import stroom.meta.shared.MetaFields;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestMetaExpressionMapper {

    @Test
    void durationFieldIsADuration() {
        assertThat(MetaFields.DURATION.getFldType()).isEqualTo(FieldType.DURATION);
    }

    // A duration is held as its milliseconds, and a term's value can be a duration or a number of them, as it was
    // when the field was a long.
    @Test
    void durationIsReadAsMilliseconds() {
        assertThat(MetaExpressionMapper.toLong(MetaFields.DURATION, "1h")).isEqualTo(3_600_000L);
        assertThat(MetaExpressionMapper.toLong(MetaFields.DURATION, "PT1.5S")).isEqualTo(1_500L);
        assertThat(MetaExpressionMapper.toLong(MetaFields.DURATION, "3600000")).isEqualTo(3_600_000L);
        assertThat(MetaExpressionMapper.toLong(MetaFields.DURATION, " 5 ")).isEqualTo(5L);
        // A whole number in any form, as the other sources read it.
        assertThat(MetaExpressionMapper.toLong(MetaFields.DURATION, "1e3")).isEqualTo(1_000L);
        assertThat(MetaExpressionMapper.toLong(MetaFields.DURATION, "5.0")).isEqualTo(5L);
        assertThat(MetaExpressionMapper.toLong(MetaFields.DURATION, "2000us")).isEqualTo(2L);
    }

    // A duration held in milliseconds can't compare part of one, so `>= 1500us` would find 1ms.
    @Test
    void durationWithPartOfAMillisecondIsRefused() {
        assertThatThrownBy(() -> MetaExpressionMapper.toLong(MetaFields.DURATION, "1500us"))
                .isInstanceOf(NumberFormatException.class)
                .hasMessageContaining("The duration '1500us' has part of a millisecond");
    }

    @Test
    void longIsReadAsANumberOnly() {
        final QueryField size = QueryField.createLong("Size");

        assertThat(MetaExpressionMapper.toLong(size, "42")).isEqualTo(42L);
        assertThatThrownBy(() -> MetaExpressionMapper.toLong(size, "1h"))
                .isInstanceOf(NumberFormatException.class);
    }

    @Test
    void durationThatCantBeReadIsRefused() {
        assertThatThrownBy(() -> MetaExpressionMapper.toLong(MetaFields.DURATION, "an hour"))
                .isInstanceOf(NumberFormatException.class);
    }
}
