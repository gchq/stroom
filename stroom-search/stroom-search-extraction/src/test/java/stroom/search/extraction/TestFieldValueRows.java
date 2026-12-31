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

import stroom.index.shared.IndexFieldImpl;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.IndexField;
import stroom.query.api.datasource.QueryField;
import stroom.query.common.v2.ErrorConsumerImpl;
import stroom.query.common.v2.StringFieldValue;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValString;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class TestFieldValueRows {

    private static final IndexField GROUPS = IndexFieldImpl.builder()
            .fldName("Groups")
            .fldType(FieldType.TEXT)
            .manyValues(true)
            .build();
    private static final IndexField USER = IndexFieldImpl.builder()
            .fldName("User")
            .fldType(FieldType.TEXT)
            .build();
    private static final IndexField COUNT = IndexFieldImpl.builder()
            .fldName("Count")
            .fldType(FieldType.LONG)
            .manyValues(true)
            .build();

    private final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

    @Test
    void aFieldWithManyValuesGivesAListOfThemAll() {
        final FieldValueRows rows = rows();
        final Val[] row = rows.row(List.of(
                value(GROUPS, "a"),
                value(USER, "bob"),
                value(GROUPS, "b")));

        assertThat(row[0]).isEqualTo(ValList.ofAny(List.of(ValString.create("a"), ValString.create("b"))));
        assertThat(row[1]).isEqualTo(ValString.create("bob"));
        assertThat(errorConsumer.getErrorMessages()).isEmpty();
    }

    // A field that can have many is a list whatever it has, so that its type is the same in every row.
    @Test
    void aFieldWithManyValuesAndOneGivesAListOfOne() {
        final Val[] row = rows().row(List.of(value(GROUPS, "a")));

        assertThat(row[0]).isEqualTo(ValList.ofAny(List.of(ValString.create("a"))));
    }

    @Test
    void aFieldWithNoValuesHasNone() {
        final Val[] row = rows().row(List.of(value(USER, "bob")));

        assertThat(row[0]).isNull();
        assertThat(row[2]).isNull();
    }

    // Before, the last of the values was kept, which a search of the index's stored values didn't agree with.
    @Test
    void anotherFieldWithMoreThanOneValueGivesItsFirstAndWarnsOnce() {
        final FieldValueRows rows = rows();
        final Val[] row = rows.row(List.of(value(USER, "bob"), value(USER, "carol")));
        rows.row(List.of(value(USER, "dave"), value(USER, "erin")));

        assertThat(row[1]).isEqualTo(ValString.create("bob"));
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getSeverity, ErrorMessage::getMessage)
                .containsExactly(tuple(Severity.WARNING,
                        "The field 'User' had more than one value, but only its first is used. Set the field as "
                        + "having many values to have them all as a list"));
    }

    // A pipeline that gives fields of its own, as dynamic extraction does, still gives a list where the index says
    // that the field can have many.
    @Test
    void theIndexSaysAFieldHasManyValuesWhereTheValuesDoNot() {
        final IndexField pipelineGroups = IndexFieldImpl.builder().fldName("Groups").build();
        final Val[] row = rows().row(List.of(value(pipelineGroups, "a"), value(pipelineGroups, "b")));

        assertThat(row[0]).isEqualTo(ValList.ofAny(List.of(ValString.create("a"), ValString.create("b"))));
    }

    @Test
    void valuesThatAreTextAreReadAsTheirFieldsTypes() {
        final FieldIndex fieldIndex = fieldIndex();
        final FieldValueExtractor extractor = extractor(fieldIndex);
        final StandardFieldListConsumer consumer = new StandardFieldListConsumer(extractor, errorConsumer, null);
        final Val[][] received = new Val[1][];
        consumer.setReceiver(values -> received[0] = values);
        consumer.setFieldIndex(fieldIndex);

        consumer.acceptStringValues(List.of(
                new StringFieldValue("Count", "1"),
                new StringFieldValue("Count", "2")));

        assertThat(received[0][2]).isEqualTo(ValList.ofAny(List.of(ValLong.create(1), ValLong.create(2))));
    }

    // The field cache can be older than the query's types, which its expressions were checked against, so those
    // decide: a field newly marked gives a list, and one newly unmarked gives its first value.
    @Test
    void theQuerysTypesDecideWhetherAFieldGivesAList() {
        final FieldIndex fieldIndex = fieldIndex();
        fieldIndex.setFieldTypes(List.of(
                QueryField.createText("Groups"),
                QueryField.createText("User").copy().manyValues(true).build()));
        final FieldValueRows rows = new FieldValueRows(fieldIndex,
                extractor(fieldIndex),
                FieldValueRows.warningTo(errorConsumer),
                null);

        final Val[] row = rows.row(List.of(
                value(GROUPS, "a"),
                value(GROUPS, "b"),
                value(USER, "bob")));

        assertThat(row[0]).isEqualTo(ValString.create("a"));
        assertThat(row[1]).isEqualTo(ValList.ofAny(List.of(ValString.create("bob"))));
        // The field is set as having many, so the user need only run the query again
        assertThat(errorConsumer.getErrorMessages())
                .extracting(ErrorMessage::getMessage)
                .singleElement()
                .asString()
                .startsWith("The field 'Groups' had more than one value")
                .contains("run the query again");
    }

    // A search makes rows for each stream separately, but warns of each field once in all of them.
    @Test
    void rowsThatShareTheirWarnedFieldsWarnOnceBetweenThem() {
        final Set<String> warnedFields = new HashSet<>();
        final FieldIndex fieldIndex = fieldIndex();
        for (int i = 0; i < 3; i++) {
            new FieldValueRows(fieldIndex, extractor(fieldIndex), FieldValueRows.warningTo(errorConsumer), warnedFields)
                    .row(List.of(value(USER, "bob"), value(USER, "carol")));
        }

        assertThat(errorConsumer.getErrorMessages()).hasSize(1);
        assertThat(warnedFields).containsExactly("User");
    }

    @Test
    void noWarningIsGivenWithoutOne() {
        final FieldIndex fieldIndex = fieldIndex();
        final Val[] row = new FieldValueRows(fieldIndex, extractor(fieldIndex), null, null)
                .row(List.of(value(USER, "bob"), value(USER, "carol")));

        assertThat(row[1]).isEqualTo(ValString.create("bob"));
        assertThat(FieldValueRows.warningTo(null)).isNull();
    }

    @Test
    void aValueThatIsNullIsNoValue() {
        final Val[] row = rows().row(List.of(new FieldValue(GROUPS, null)));

        assertThat(row[0]).isNull();
    }

    private FieldValueRows rows() {
        final FieldIndex fieldIndex = fieldIndex();
        return new FieldValueRows(fieldIndex, extractor(fieldIndex), FieldValueRows.warningTo(errorConsumer), null);
    }

    private static FieldIndex fieldIndex() {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("Groups");
        fieldIndex.create("User");
        fieldIndex.create("Count");
        return fieldIndex;
    }

    private static FieldValueExtractor extractor(final FieldIndex fieldIndex) {
        return new FieldValueExtractor(fieldIndex, new IndexField[]{GROUPS, USER, COUNT});
    }

    private static FieldValue value(final IndexField field, final String value) {
        return new FieldValue(field, ValString.create(value));
    }
}
