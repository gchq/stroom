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

import stroom.index.shared.IndexFieldImpl;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.search.extraction.FieldValue;
import stroom.util.shared.ErrorMessage;

import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexableField;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

// The value that a search reads of a stored field, of a document with the values that indexing adds.
class TestLuceneShardSearcherStoredValue {

    private final FieldFactory fieldFactory = new FieldFactory();
    private final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();
    private final Set<String> warnedFields = new HashSet<>();

    @Test
    void aFieldWithManyValuesGivesAListOfThemAll() {
        final IndexFieldImpl field = field(FieldType.LONG, true);

        assertThat(read(field, ValLong.create(1), ValLong.create(2)))
                .isEqualTo(ValList.ofAny(List.of(ValLong.create(1), ValLong.create(2))));
        assertThat(read(field, ValLong.create(1)))
                .isEqualTo(ValList.ofAny(List.of(ValLong.create(1))));
        assertThat(errorConsumer.getErrorMessages()).isEmpty();
    }

    @Test
    void anotherFieldGivesItsFirstAndWarnsOnce() {
        final IndexFieldImpl field = field(FieldType.TEXT, false);

        assertThat(read(field, ValString.create("a"), ValString.create("b"))).isEqualTo(ValString.create("a"));
        read(field, ValString.create("c"), ValString.create("d"));

        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .containsExactly("The field 'Groups' had more than one value, but only its first is used. Set the "
                                 + "field as having many values to have them all as a list");
    }

    @Test
    void anotherFieldWithOneValueGivesItWithoutWarning() {
        assertThat(read(field(FieldType.TEXT, false), ValString.create("a"))).isEqualTo(ValString.create("a"));
        assertThat(errorConsumer.getErrorMessages()).isEmpty();
    }

    private Val read(final IndexFieldImpl field, final Val... values) {
        final Document document = new Document();
        for (final Val value : values) {
            fieldFactory.create(new FieldValue(field, value)).forEach(document::add);
        }
        final IndexableField[] stored = Arrays.stream(document.getFields(field.getFldName()))
                .filter(indexableField -> indexableField.fieldType().stored())
                .toArray(IndexableField[]::new);
        return LuceneShardSearcher.storedValue(fieldFactory, field, stored, warnedFields, errorConsumer);
    }

    private static IndexFieldImpl field(final FieldType type, final boolean manyValues) {
        return IndexFieldImpl.builder()
                .fldName("Groups")
                .fldType(type)
                .stored(true)
                .manyValues(manyValues)
                .build();
    }
}
