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

package stroom.query.common.v2;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.Expansion;
import stroom.query.api.TableSettings;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValJson;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.util.shared.ErrorMessage;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestRowExpander {

    private static final Expansion GROUPS = new Expansion("${Groups}", "__expand_1__", null);
    private static final Expansion GROUPS_WITH_INDEX = new Expansion("${Groups}", "__expand_1__", "__expand_1_index__");

    private final ErrorConsumerImpl errorConsumer = new ErrorConsumerImpl();

    @Test
    void aTableWithNoExpandClausesHasNoExpander() {
        assertThat(RowExpander.create(TableSettings.builder().build(), context(), new FieldIndex(), Map.of(), 10,
                errorConsumer)).isNull();
    }

    @Test
    void aListGivesARowForEachValue() {
        assertThat(expand(List.of(GROUPS), 10, Map.of("UserId", ValString.create("ann"),
                "Groups", list("a", "b", "c")), "UserId", "__expand_1__"))
                .containsExactly(
                        List.of("ann", "a"),
                        List.of("ann", "b"),
                        List.of("ann", "c"));
    }

    @Test
    void theIndexIsThePositionOfEachValue() {
        assertThat(expand(List.of(GROUPS_WITH_INDEX), 10, Map.of("Groups", list("a", "b")),
                "__expand_1__", "__expand_1_index__"))
                .containsExactly(
                        List.of("a", "0"),
                        List.of("b", "1"));
    }

    @Test
    void anEmptyOrNullListGivesOneRowWithNull() {
        assertThat(expand(List.of(GROUPS_WITH_INDEX), 10, Map.of("Groups", ValList.ofAny(List.of())),
                "__expand_1__", "__expand_1_index__"))
                .containsExactly(List.of("null", "null"));
        assertThat(expand(List.of(GROUPS_WITH_INDEX), 10, Map.of("Groups", ValNull.INSTANCE),
                "__expand_1__", "__expand_1_index__"))
                .containsExactly(List.of("null", "null"));
        // A field that the source has no value for is null too.
        assertThat(expand(List.of(GROUPS), 10, Map.of(), "__expand_1__"))
                .containsExactly(List.of("null"));
    }

    @Test
    void aValueThatIsNotAListGivesOneRowOfItself() {
        // It is as a list of one, so its index is 0.
        assertThat(expand(List.of(GROUPS_WITH_INDEX), 10, Map.of("Groups", ValString.create("a")),
                "__expand_1__", "__expand_1_index__"))
                .containsExactly(List.of("a", "0"));
        assertThat(expand(List.of(GROUPS), 10, Map.of("Groups", ValErr.create("bad")), "__expand_1__"))
                .containsExactly(List.of("ERR: bad"));
        assertThat(expand(List.of(GROUPS), 10, Map.of("Groups", ValJson.parse("{\"a\":1}")), "__expand_1__"))
                .containsExactly(List.of("{\"a\":1}"));
    }

    @Test
    void jsonThatIsAListGivesARowForEachValueAsJson() {
        final List<Val[]> rows = new ArrayList<>();
        final RowExpander expander = expander(List.of(GROUPS), 10);
        expander.expand(source(expander, Map.of("Groups", ValJson.parse("[\"a\", {\"b\": 2}]"))), rows::add);

        final int pos = expander.getFieldIndex().getPos("__expand_1__");
        assertThat(rows).extracting(row -> row[pos]).allSatisfy(value -> assertThat(value).isInstanceOf(ValJson.class));
        assertThat(rows).extracting(row -> row[pos].toString()).containsExactly("a", "{\"b\":2}");
    }

    @Test
    void anExpressionCanGiveTheList() {
        final Expansion fromJson = new Expansion("parseJson(${Doc})['groups']", "__expand_1__", null);
        assertThat(expand(List.of(fromJson), 10, Map.of("Doc", ValString.create("{\"groups\": [\"a\", \"b\"]}")),
                "__expand_1__"))
                .containsExactly(List.of("a"), List.of("b"));
    }

    @Test
    void twoExpandClausesGiveEveryPair() {
        final Expansion hosts = new Expansion("${Hosts}", "__expand_2__", null);
        assertThat(expand(List.of(GROUPS, hosts), 10, Map.of(
                "Groups", list("a", "b"),
                "Hosts", list("h1", "h2")), "__expand_1__", "__expand_2__"))
                .containsExactly(
                        List.of("a", "h1"),
                        List.of("a", "h2"),
                        List.of("b", "h1"),
                        List.of("b", "h2"));
    }

    @Test
    void aLaterExpandClauseReadsTheValueOfAnEarlierOne() {
        // As in `expand Groups` then `expand Marked = concat(Groups, '!')`, which reads one group of each row.
        final Expansion letters = new Expansion("concat(${__expand_1__}, '!')", "__expand_2__", null);
        assertThat(expand(List.of(GROUPS, letters), 10, Map.of("Groups", list("a", "b")), "__expand_2__"))
                .containsExactly(List.of("a!"), List.of("b!"));
    }

    @Test
    void anEventGivesAtMostTheMostRowsAndTheSearchIsWarnedOnce() {
        final RowExpander expander = expander(List.of(GROUPS), 2);
        final List<Val[]> rows = new ArrayList<>();
        expander.expand(source(expander, Map.of("Groups", list("a", "b", "c"))), rows::add);
        expander.expand(source(expander, Map.of("Groups", list("d", "e", "f"))), rows::add);
        expander.expand(source(expander, Map.of("Groups", list("g"))), rows::add);

        final int pos = expander.getFieldIndex().getPos("__expand_1__");
        assertThat(rows).extracting(row -> row[pos].toString()).containsExactly("a", "b", "d", "e", "g");
        assertThat(errorConsumer.getErrorMessages()).singleElement().satisfies(message -> {
            assertThat(message.getSeverity()).isEqualTo(Severity.WARNING);
            assertThat(message.getMessage()).isEqualTo("An event had more than 2 values to expand, so only its "
                                                       + "first 2 rows are kept. The most is set by "
                                                       + "maxExpandedRowsPerEvent");
        });
    }

    @Test
    void theCopiesThatAWindowMakesShareTheMostRows() {
        final RowExpander expander = expander(List.of(GROUPS), 10);
        // Each row is added to 3 windows, so an event gives at most 3 rows, which are 9 copies.
        expander.shareWithWindowCopies(3);
        final List<Val[]> rows = new ArrayList<>();
        expander.expand(source(expander, Map.of("Groups", list("a", "b", "c", "d"))), rows::add);

        final int pos = expander.getFieldIndex().getPos("__expand_1__");
        assertThat(rows).extracting(row -> row[pos].toString()).containsExactly("a", "b", "c");
        assertThat(errorConsumer.getErrorMessages()).singleElement().satisfies(message ->
                assertThat(message.getMessage()).isEqualTo("An event had more than 3 values to expand, so only its "
                                                           + "first 3 rows are kept, as each is added to 3 windows "
                                                           + "and the most rows of an event, 10, counts each. The "
                                                           + "most is set by maxExpandedRowsPerEvent"));
    }

    @Test
    void anEventGivesOneRowHoweverManyWindowCopiesThereAre() {
        final RowExpander expander = expander(List.of(GROUPS), 10);
        expander.shareWithWindowCopies(100);
        final List<Val[]> rows = new ArrayList<>();
        expander.expand(source(expander, Map.of("Groups", list("a", "b"))), rows::add);

        assertThat(rows).hasSize(1);
    }

    @Test
    void theMostRowsCountsEveryExpandClause() {
        final Expansion hosts = new Expansion("${Hosts}", "__expand_2__", null);
        assertThat(expand(List.of(GROUPS, hosts), 3, Map.of(
                "Groups", list("a", "b"),
                "Hosts", list("h1", "h2")), "__expand_1__", "__expand_2__"))
                .containsExactly(
                        List.of("a", "h1"),
                        List.of("a", "h2"),
                        List.of("b", "h1"));
        assertThat(errorConsumer.getErrorMessages()).extracting(ErrorMessage::getSeverity)
                .containsExactly(Severity.WARNING);
    }

    @Test
    void theSourceIsAskedForTheFieldsThatTheTableReadsButNotThoseOfExpand() {
        final FieldIndex sourceFieldIndex = new FieldIndex();
        sourceFieldIndex.create("Host");
        final RowExpander expander = RowExpander.create(
                TableSettings.builder().expansions(List.of(GROUPS_WITH_INDEX)).build(),
                context(), sourceFieldIndex, Map.of(), 10, errorConsumer);
        // As a column of the table that reads a field of the source does.
        expander.getFieldIndex().create("UserId");
        expander.link();

        assertThat(sourceFieldIndex.getFields()).containsExactly("Host", "Groups", "UserId");
        assertThat(expander.getFieldIndex().getFields())
                .containsExactly("Groups", "__expand_1__", "__expand_1_index__", "UserId");
    }

    @Test
    void aFieldThatTheTableReadsAfterTheSearchStartsIsNull() {
        final RowExpander expander = expander(List.of(GROUPS), 10);
        final Val[] source = source(expander, Map.of("Groups", list("a")));
        expander.getFieldIndex().create("Late");
        final List<Val[]> rows = new ArrayList<>();
        expander.expand(source, rows::add);

        assertThat(rows).singleElement().satisfies(row ->
                assertThat(row[expander.getFieldIndex().getPos("Late")]).isEqualTo(ValNull.INSTANCE));
    }

    private List<List<String>> expand(final List<Expansion> expansions,
                                      final int maxRows,
                                      final Map<String, Val> values,
                                      final String... fields) {
        final RowExpander expander = expander(expansions, maxRows);
        for (final String field : fields) {
            expander.getFieldIndex().create(field);
        }
        expander.link();
        final List<List<String>> rows = new ArrayList<>();
        expander.expand(source(expander, values), row -> rows.add(Arrays.stream(fields)
                .map(field -> describe(row[expander.getFieldIndex().getPos(field)]))
                .toList()));
        return rows;
    }

    private RowExpander expander(final List<Expansion> expansions, final int maxRows) {
        final RowExpander expander = RowExpander.create(
                TableSettings.builder().expansions(expansions).build(),
                context(), new FieldIndex(), Map.of(), maxRows, errorConsumer);
        expander.link();
        return expander;
    }

    // A row of the source, by the fields that the expander asked it for.
    private Val[] source(final RowExpander expander, final Map<String, Val> values) {
        // The fields of the source are those of the table that aren't made by expand.
        final List<String> fields = new ArrayList<>();
        for (final String field : expander.getFieldIndex().getFields()) {
            if (!field.startsWith("__expand_")) {
                fields.add(field);
            }
        }
        final Val[] row = new Val[fields.size()];
        for (int i = 0; i < row.length; i++) {
            row[i] = values.getOrDefault(fields.get(i), ValNull.INSTANCE);
        }
        return row;
    }

    // A value as text, with null for null.
    private static String describe(final Val value) {
        return value.type().isNull()
                ? "null"
                : value.toString();
    }

    private static ExpressionContext context() {
        return ExpressionContext.builder()
                .maxStringLength(1000)
                .dateTimeSettings(DateTimeSettings.builder().build())
                .build();
    }

    private static ValList list(final String... values) {
        return ValList.ofAny(Arrays.stream(values).map(value -> (Val) ValString.create(value)).toList());
    }
}
