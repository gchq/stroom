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

package stroom.index.lucene553;

import stroom.docref.DocRef;
import stroom.index.shared.LuceneIndexField;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.datasource.FieldType;
import stroom.query.common.v2.MockIndexFieldCache;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValInteger;
import stroom.query.language.functions.ValLong;
import stroom.query.language.types.FieldValueReader;
import stroom.search.extraction.FieldValue;
import stroom.search.impl.SearchException;

import org.apache.lucene553.analysis.core.KeywordAnalyzer;
import org.apache.lucene553.document.Document;
import org.apache.lucene553.document.Field;
import org.apache.lucene553.index.DirectoryReader;
import org.apache.lucene553.index.IndexWriter;
import org.apache.lucene553.index.IndexWriterConfig;
import org.apache.lucene553.search.IndexSearcher;
import org.apache.lucene553.search.Query;
import org.apache.lucene553.search.ScoreDoc;
import org.apache.lucene553.store.RAMDirectory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFieldFactory {

    private static final List<String> NAMES = List.of("Duration", "Day", "Ip", "Decimal");
    private static final List<FieldType> TYPES = List.of(FieldType.DURATION, FieldType.DAY, FieldType.IPV4_ADDRESS,
            FieldType.DECIMAL);
    private static final LuceneIndexField ROW = LuceneIndexField.builder()
            .fldName("Row")
            .fldType(FieldType.INTEGER)
            .indexed(true)
            .stored(true)
            .build();

    private static RAMDirectory directory;

    @BeforeAll
    static void writeRows() throws IOException {
        directory = new RAMDirectory();
        try (final IndexWriter writer = new IndexWriter(directory, new IndexWriterConfig(new KeywordAnalyzer()))) {
            for (int row = 1; row <= 4; row++) {
                final Document document = new Document();
                FieldFactory.create(new FieldValue(ROW, ValInteger.create(row))).forEach(document::add);
                final List<String> values = rowValues(row);
                for (int i = 0; i < NAMES.size(); i++) {
                    final Val value = FieldValueReader.read(TYPES.get(i), values.get(i));
                    if (value != null) {
                        FieldFactory.create(new FieldValue(field(NAMES.get(i), TYPES.get(i), true), value))
                                .forEach(document::add);
                    }
                }
                writer.addDocument(document);
            }
        }
    }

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
        final LuceneIndexField indexField = field("f", type, true);

        final List<Field> stored = FieldFactory.create(new FieldValue(indexField, value))
                .stream()
                .filter(field -> field.fieldType().stored())
                .toList();

        assertThat(stored).hasSize(1);
        assertThat(FieldFactory.convertValue(indexField, stored.getFirst()))
                .isEqualTo(value);
    }

    @ParameterizedTest
    @MethodSource("typedValues")
    void valueNotStoredHasNoStoredField(final FieldType type, final String text) {
        final List<Field> fields = FieldFactory
                .create(new FieldValue(field("f", type, false), FieldValueReader.read(type, text)));

        assertThat(fields).isNotEmpty();
        assertThat(fields).noneMatch(field -> field.fieldType().stored());
    }

    // A value of another type makes no field, as a value that can't be read as the type of its field doesn't.
    @ParameterizedTest
    @MethodSource("typedValues")
    void valueOfAnotherTypeMakesNoField(final FieldType type, final String ignored) {
        assertThat(FieldFactory.create(new FieldValue(field("f", type, true), ValLong.create(5))))
                .isEmpty();
    }

    // The rows each term finds. A decimal is found by its nearest double, so a term of one finds every row that
    // might meet it.
    @TestFactory
    Stream<DynamicTest> typedFieldsAreFound() {
        return Stream.of(
                        typed("Duration", Condition.EQUALS, "1h", 1),
                        typed("Duration", Condition.EQUALS, "3600000", 1),
                        typed("Duration", Condition.NOT_EQUALS, "1h", 2, 3, 4),
                        typed("Duration", Condition.GREATER_THAN, "1h", 2),
                        typed("Duration", Condition.GREATER_THAN_OR_EQUAL_TO, "1h", 1, 2),
                        typed("Duration", Condition.LESS_THAN, "1500ms", 4),
                        typed("Duration", Condition.LESS_THAN_OR_EQUAL_TO, "1500ms", 3, 4),
                        typed("Duration", Condition.BETWEEN, "1s,1h", 1, 3),
                        typed("Duration", Condition.IN, "1h, 90m", 1, 2),
                        typed("Duration", Condition.IN, "1h30m", 2),
                        typed("Day", Condition.EQUALS, "2026-01-01", 1),
                        typed("Day", Condition.LESS_THAN, "2026-01-01", 3),
                        typed("Day", Condition.GREATER_THAN, "1970-01-01", 1, 2),
                        typed("Day", Condition.BETWEEN, "2026-01-01,2026-06-30", 1, 2),
                        typed("Day", Condition.BETWEEN, "2026-01-01, datetime('2026-06-29T00:00:00Z') + 1d", 1, 2),
                        typed("Ip", Condition.EQUALS, "10.0.0.1", 2),
                        typed("Ip", Condition.EQUALS, "::ffff:10.0.0.1", 2),
                        typed("Ip", Condition.EQUALS, "2001:DB8::1", 3),
                        typed("Ip", Condition.NOT_EQUALS, "10.0.0.1", 1, 3, 4),
                        typed("Ip", Condition.GREATER_THAN, "10.0.0.1", 1, 3, 4),
                        typed("Ip", Condition.LESS_THAN, "10.0.0.2", 2),
                        typed("Ip", Condition.BETWEEN, "10.0.0.0,10.255.255.255", 2, 4),
                        typed("Ip", Condition.EQUALS, "10.0.0.0/8", 2, 4),
                        typed("Ip", Condition.NOT_EQUALS, "10.0.0.0/8", 1, 3),
                        // A day began before a datetime later on it.
                        typed("Day", Condition.LESS_THAN, "2026-01-01T00:00:01Z", 1, 3),
                        typed("Day", Condition.GREATER_THAN_OR_EQUAL_TO, "2026-01-01T00:00:01Z", 2),
                        typed("Decimal", Condition.EQUALS, "0.1", 1),
                        typed("Decimal", Condition.EQUALS, "0.3", 2),
                        typed("Decimal", Condition.GREATER_THAN, "0", 1, 2),
                        typed("Decimal", Condition.GREATER_THAN, "0.1", 1, 2),
                        typed("Decimal", Condition.LESS_THAN, "0", 3),
                        typed("Decimal", Condition.NOT_EQUALS, "0.1", 1, 2, 3, 4))
                .map(typedCase -> DynamicTest.dynamicTest(
                        typedCase.field() + " " + typedCase.condition().getDisplayValue() + " " + typedCase.value(),
                        () -> assertThat(search(typedCase.field(), typedCase.condition(), typedCase.value()))
                                .containsExactlyElementsOf(typedCase.rows())));
    }

    @Test
    void typedValueThatCantBeReadIsRefused() {
        assertThatThrownBy(() -> search("Duration", Condition.EQUALS, "an hour"))
                .isInstanceOf(SearchException.class)
                .hasMessageContaining("'an hour' can't be read as a duration");
    }

    private static List<Integer> search(final String field,
                                        final Condition condition,
                                        final String value) throws IOException {
        final MockIndexFieldCache indexFieldCache = new MockIndexFieldCache();
        for (int i = 0; i < NAMES.size(); i++) {
            indexFieldCache.put(NAMES.get(i), field(NAMES.get(i), TYPES.get(i), true));
        }
        final SearchExpressionQueryBuilder builder = new SearchExpressionQueryBuilder(
                new DocRef("Index", "index"),
                indexFieldCache,
                null,
                1024,
                DateTimeSettings.builder().build());
        final Query query = builder.buildQuery(ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder().field(field).condition(condition).value(value).build())
                        .build())
                .getQuery();

        try (final DirectoryReader reader = DirectoryReader.open(directory)) {
            final IndexSearcher searcher = new IndexSearcher(reader);
            final List<Integer> rows = new ArrayList<>();
            for (final ScoreDoc scoreDoc : searcher.search(query, 10).scoreDocs) {
                rows.add(searcher.doc(scoreDoc.doc).getField("Row").numericValue().intValue());
            }
            rows.sort(Integer::compare);
            return rows;
        }
    }

    private static List<String> rowValues(final int row) {
        return switch (row) {
            case 1 -> List.of("1h", "2026-01-01", "192.168.0.1", "0.1");
            case 2 -> List.of("90m", "2026-06-30", "10.0.0.1", "0.30000000000000000001");
            case 3 -> List.of("1500ms", "1969-12-31", "2001:db8::1", "-5");
            default -> List.of("-2s", "", "::ffff:10.0.0.2", "");
        };
    }

    private static TypedCase typed(final String field,
                                   final Condition condition,
                                   final String value,
                                   final Integer... rows) {
        return new TypedCase(field, condition, value, List.of(rows));
    }

    private static LuceneIndexField field(final String name, final FieldType type, final boolean stored) {
        return LuceneIndexField.builder()
                .fldName(name)
                .fldType(type)
                .indexed(true)
                .stored(stored)
                .build();
    }


    // --------------------------------------------------------------------------------


    private record TypedCase(String field, Condition condition, String value, List<Integer> rows) {

    }
}
