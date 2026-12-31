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

package stroom.query.language.cases;

import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.SearchRequest;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.DataSourceResolver;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.cases.CaseTable.Case;
import stroom.query.language.functions.Expression;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ref.ValueReferenceIndex;
import stroom.security.mock.MockSecurityContext;
import stroom.util.shared.ResultPage;

import java.text.ParseException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/// The table of cases of which rows a `where` finds, `sources.md`, for the tests of each data source.
///
/// Each source is given [#rows()], with the fields [#FIELDS], and searches by the expression of each of [#cases()],
/// which is the tree that StroomQL makes of its `where`. A source that works out a condition exactly is checked by
/// [#assertFindsExactly], and one that can only narrow it by [#assertFindsAtLeast].
public final class SourceCases {

    /// The name of the data source that the conditions are of.
    public static final String DATA_SOURCE = "Rows";
    /// The field of text.
    public static final String NAME = "Name";
    /// The field of longs.
    public static final String COUNT = "Count";
    /// The field of doubles.
    public static final String SIZE = "Size";
    /// The field of datetimes.
    public static final String TIME = "Time";
    /// The fields of the rows.
    public static final List<QueryField> FIELDS = List.of(
            QueryField.createText(NAME),
            QueryField.createLong(COUNT),
            QueryField.createDouble(SIZE),
            QueryField.createDate(TIME));

    private static final String FILE = "sources.md";
    private static final String ROWS_HEADING = "Rows";
    private static final String NONE = "none";
    private static final DateTimeSettings DATE_TIME_SETTINGS = DateTimeSettings.builder()
            .timeZone(UserTimeZone.utc())
            .referenceTime(Instant.parse("2024-07-01T12:00:00Z").toEpochMilli())
            .build();

    private SourceCases() {
        // Only static.
    }

    /// Gets the rows that each source is given.
    ///
    /// @return The rows, in the order of their numbers.
    public static List<SourceRow> rows() {
        final List<SourceRow> rows = new ArrayList<>();
        for (final Case c : CaseTable.read(FILE)) {
            // Every source is given its rows and its conditions in UTC.
            c.requireNoZone();
            if (ROWS_HEADING.equals(c.heading())) {
                final Map<String, Val> values = new LinkedHashMap<>();
                for (final QueryField field : FIELDS) {
                    values.put(field.getFldName(), value(field, c.get(field.getFldName()), c));
                }
                rows.add(new SourceRow(Integer.parseInt(c.get("Row")), values));
            }
        }
        return rows;
    }

    /// Gets the cases, each with the tree that StroomQL makes of its `where`. A case that is not due is not read,
    /// as its rule may not be built, so it has no tree.
    ///
    /// @return The cases, in the order of the file.
    public static List<SourceCase> cases() {
        final SearchRequestFactory factory = new SearchRequestFactory(
                (keywordGroup, parentTableSettings) -> null,
                new RowsResolver(),
                () -> criteria -> ResultPage.createUnboundedList(FIELDS),
                MockSecurityContext.getInstance());
        final List<SourceCase> cases = new ArrayList<>();
        for (final Case c : CaseTable.read(FILE)) {
            c.requireNoZone();
            if (!ROWS_HEADING.equals(c.heading())) {
                // A case that is not due may be in a form that isn't read yet.
                final ExpressionOperator expression = c.isDue()
                        ? expression(factory, c)
                        : null;
                cases.add(new SourceCase(c, expression, expectedRows(c)));
            }
        }
        return cases;
    }

    /// Gets the numbers of the rows that pass a test.
    ///
    /// @param rows The rows.
    /// @param test The test of a row.
    /// @return The numbers of the rows that pass it.
    public static Set<Integer> matching(final Collection<SourceRow> rows, final Predicate<SourceRow> test) {
        return rows.stream()
                .filter(test)
                .map(SourceRow::number)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /// Checks that a source that works out the condition of a case exactly finds just its rows.
    ///
    /// @param sourceCase The case.
    /// @param found      The numbers of the rows that the source found.
    public static void assertFindsExactly(final SourceCase sourceCase, final Set<Integer> found) {
        assertThat(new TreeSet<>(found))
                .as("The rows that %s finds", sourceCase.where())
                .containsExactlyElementsOf(sourceCase.rows());
    }

    /// Checks that a source that can only narrow the condition of a case finds at least its rows.
    ///
    /// @param sourceCase The case.
    /// @param found      The numbers of the rows that the source found.
    public static void assertFindsAtLeast(final SourceCase sourceCase, final Set<Integer> found) {
        assertThat(found)
                .as("The rows that %s narrows to", sourceCase.where())
                .containsAll(sourceCase.rows());
    }

    /// Gets the settings of dates and times that the conditions are read with.
    ///
    /// @return The settings, of UTC on 2024-07-01 at 12:00.
    public static DateTimeSettings dateTimeSettings() {
        return DATE_TIME_SETTINGS;
    }

    private static ExpressionOperator expression(final SearchRequestFactory factory, final Case c) {
        final String query = "from " + DATA_SOURCE + " where " + c.get("Where") + " select " + NAME;
        try {
            final SearchRequest request = factory.create(query,
                    new SearchRequest(null, new QueryKey("cases"), Query.builder().build(), new ArrayList<>(0),
                            DATE_TIME_SETTINGS, false),
                    ExpressionContext.builder().dateTimeSettings(DATE_TIME_SETTINGS).build());
            return request.getQuery().getExpression();
        } catch (final RuntimeException e) {
            throw new IllegalArgumentException(c.where() + ": The condition doesn't read: " + e.getMessage(), e);
        }
    }

    private static Set<Integer> expectedRows(final Case c) {
        final String rows = c.get("Rows");
        if (NONE.equals(rows)) {
            return Set.of();
        }
        return Arrays.stream(rows.split(","))
                .map(String::trim)
                .map(Integer::parseInt)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    // Reads a value of a row as StroomQL reads the literal, so that it is written as a condition's value is, and
    // checks that it is of the type of its field.
    private static Val value(final QueryField field, final String text, final Case c) {
        final Val val;
        try {
            final Expression expression = new ExpressionParser(new ParamFactory(new HashMap<>()))
                    .parse(ExpressionContext.builder().dateTimeSettings(DATE_TIME_SETTINGS).build(),
                            new FieldIndex(), text);
            final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
            expression.addValueReferences(valueReferenceIndex);
            val = expression.createGenerator().eval(valueReferenceIndex.createStoredValues(), null);
        } catch (final ParseException | RuntimeException e) {
            throw new IllegalArgumentException(c.where() + ": The value " + text + " doesn't read: "
                                               + e.getMessage(), e);
        }
        final Type type = switch (field.getFldType()) {
            case TEXT -> Type.STRING;
            case LONG -> Type.LONG;
            case DOUBLE -> Type.DOUBLE;
            case DATE -> Type.DATETIME;
            default -> throw new IllegalArgumentException(c.where() + ": No values of " + field.getFldType());
        };
        if (!val.type().isNull() && val.type() != type) {
            throw new IllegalArgumentException(c.where() + ": The value " + text + " of " + field.getFldName()
                                               + " is a " + val.type() + ", not a " + type);
        }
        return val;
    }


    // --------------------------------------------------------------------------------


    /// A row that each source is given.
    ///
    /// @param number The number of the row.
    /// @param values The value of each field, which is [ValNull] if there is none.
    public record SourceRow(int number, Map<String, Val> values) {

        /// Gets the value of a field.
        ///
        /// @param field The name of the field.
        /// @return The value, which is [ValNull] if there is none.
        public Val get(final String field) {
            return values.get(field);
        }

        /// Gets the value of a field as a plain Java value, as a store of data holds it: a datetime is its
        /// milliseconds.
        ///
        /// @param field The name of the field.
        /// @return The value, or null if there is none.
        public Object plain(final String field) {
            final Val val = values.get(field);
            return switch (val) {
                case final ValString text -> text.toString();
                case final ValLong number -> number.toLong();
                case final ValDouble number -> number.toDouble();
                case final ValDateTime dateTime -> dateTime.toInstant().toEpochMilli();
                default -> null;
            };
        }
    }


    // --------------------------------------------------------------------------------


    /// A case: a condition and the rows that it finds.
    ///
    /// @param c          The row of the table.
    /// @param expression The tree that StroomQL makes of the condition, or null if the case is not due.
    /// @param rows       The numbers of the rows that it finds.
    public record SourceCase(Case c, ExpressionOperator expression, Set<Integer> rows) {

        /// Gets the condition, as it is written.
        ///
        /// @return The condition.
        public String where() {
            return c.get("Where");
        }

        /// Gets the name of the case in a run of tests.
        ///
        /// @return The name.
        public String name() {
            return c.name();
        }

        /// Says whether the case is to be run.
        ///
        /// @return True if its stage is built, or every case is to be run.
        public boolean isDue() {
            return c.isDue();
        }
    }


    // --------------------------------------------------------------------------------


    // Finds the one data source, by its name.
    private static final class RowsResolver extends DataSourceResolver {

        private RowsResolver() {
            super(() -> null, () -> null);
        }

        @Override
        public DocRef resolveDataSourceRef(final String name) {
            return new DocRef(name, name, name);
        }

        @Override
        public boolean takesNativeQuery(final DocRef dataSourceRef) {
            return false;
        }
    }
}
