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

package stroom.index.lucene;

import stroom.index.shared.LuceneIndexField;
import stroom.query.api.datasource.FieldType;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValLong;
import stroom.query.language.types.FieldValueReader;
import stroom.search.extraction.FieldValue;

import org.apache.lucene.document.Field;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Collection;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestFieldFactory {

    static Stream<Arguments> typedValues() {
        return Stream.of(
                Arguments.of(FieldType.DURATION, "1h30m"),
                Arguments.of(FieldType.DURATION, "-1500ns"),
                Arguments.of(FieldType.DAY, "2026-12-08"),
                Arguments.of(FieldType.DAY, "1969-12-31"),
                Arguments.of(FieldType.IPV4_ADDRESS, "10.0.0.1"),
                Arguments.of(FieldType.IPV4_ADDRESS, "2001:db8::1"),
                // A decimal is stored exactly, though it is found by its nearest double.
                Arguments.of(FieldType.DECIMAL, "0.30000000000000000001"),
                Arguments.of(FieldType.DECIMAL, "-12345678901234567890.5"));
    }

    @ParameterizedTest
    @MethodSource("typedValues")
    void storedValueIsReadBackAsItWasGiven(final FieldType type, final String text) {
        final Val value = FieldValueReader.read(type, text);
        final LuceneIndexField indexField = field(type, true);

        final List<Field> stored = new FieldFactory().create(new FieldValue(indexField, value))
                .stream()
                .filter(field -> field.fieldType().stored())
                .toList();

        assertThat(stored).hasSize(1);
        assertThat(new FieldFactory().convertValue(indexField, stored.getFirst()))
                .isEqualTo(value);
    }

    @ParameterizedTest
    @MethodSource("typedValues")
    void valueNotStoredHasNoStoredField(final FieldType type, final String text) {
        final Collection<Field> fields = new FieldFactory()
                .create(new FieldValue(field(type, false), FieldValueReader.read(type, text)));

        assertThat(fields).isNotEmpty();
        assertThat(fields).noneMatch(field -> field.fieldType().stored());
    }

    // A value of another type makes no field, as a value that can't be read as the type of its field doesn't.
    @ParameterizedTest
    @MethodSource("typedValues")
    void valueOfAnotherTypeMakesNoField(final FieldType type, final String ignored) {
        assertThat(new FieldFactory().create(new FieldValue(field(type, true), ValLong.create(5))))
                .isEmpty();
    }

    private static LuceneIndexField field(final FieldType type, final boolean stored) {
        return LuceneIndexField.builder()
                .fldName("f")
                .fldType(type)
                .indexed(true)
                .stored(stored)
                .build();
    }
}
