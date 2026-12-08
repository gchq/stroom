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

package stroom.query.language.types;

import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValIp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFieldValueReader {

    @Test
    void readsTheNewTypes() {
        assertThat(FieldValueReader.read(FieldType.DURATION, "1h30m"))
                .isEqualTo(ValDuration.create(Duration.ofMinutes(90)));
        assertThat(FieldValueReader.read(FieldType.DECIMAL, "0.30000000000000000001"))
                .isEqualTo(ValDecimal.create(new BigDecimal("0.30000000000000000001")));
        assertThat(FieldValueReader.read(FieldType.DAY, "2026-12-08"))
                .isEqualTo(ValDate.create(LocalDate.of(2026, 12, 8)));
        assertThat(FieldValueReader.read(FieldType.IPV4_ADDRESS, "10.0.0.1"))
                .isInstanceOf(ValIp.class)
                .hasToString("10.0.0.1");
        assertThat(FieldValueReader.read(FieldType.IPV4_ADDRESS, "2001:DB8::1"))
                .hasToString("2001:db8::1");
    }

    // Text that can't be read as the type of its field is null, as a value that is missing is.
    @Test
    void textThatCantBeReadIsNull() {
        assertThat(FieldValueReader.read(FieldType.DURATION, "an hour")).isNull();
        assertThat(FieldValueReader.read(FieldType.DECIMAL, "ten")).isNull();
        assertThat(FieldValueReader.read(FieldType.DAY, "2026-02-30")).isNull();
        assertThat(FieldValueReader.read(FieldType.IPV4_ADDRESS, "10.0.0.256")).isNull();
        assertThat(FieldValueReader.read(FieldType.DAY, null)).isNull();
        assertThat(FieldValueReader.read(FieldType.DAY, "")).isNull();
    }

    @ParameterizedTest
    @EnumSource(value = FieldType.class, names = {"DURATION", "DECIMAL", "DAY", "IPV4_ADDRESS"})
    void readsTheNewTypesOnly(final FieldType type) {
        assertThat(FieldValueReader.reads(type)).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = FieldType.class, names = {"DURATION", "DECIMAL", "DAY", "IPV4_ADDRESS"},
            mode = EnumSource.Mode.EXCLUDE)
    void otherTypesAreNotRead(final FieldType type) {
        assertThat(FieldValueReader.reads(type)).isFalse();
        assertThatThrownBy(() -> FieldValueReader.read(type, "1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void noTypeIsNotRead() {
        assertThat(FieldValueReader.reads(null)).isFalse();
    }
}
