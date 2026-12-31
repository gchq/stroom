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

package stroom.query.impl;

import stroom.docref.DocRef;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Param;
import stroom.query.api.Query;
import stroom.query.api.QueryKey;
import stroom.query.api.ResultRequest;
import stroom.query.api.SearchRequest;
import stroom.query.api.TermLiterals;
import stroom.query.api.TimeRange;
import stroom.query.api.TimeRanges;
import stroom.query.api.UserTimeZone;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.language.DataSourceResolver;
import stroom.query.language.SearchRequestFactory;
import stroom.query.language.cases.CaseTable;
import stroom.query.language.functions.Expression;
import stroom.query.language.functions.ExpressionContext;
import stroom.query.language.functions.ExpressionParser;
import stroom.query.language.functions.FieldIndex;
import stroom.query.language.functions.ParamFactory;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;
import stroom.query.shared.QueryHelpDetail;
import stroom.query.shared.QueryHelpRow;
import stroom.security.api.SecurityContext;
import stroom.ui.config.shared.UiConfig;
import stroom.util.resultpage.ResultPageBuilder;
import stroom.util.shared.PageRequest;
import stroom.util.shared.ResultPage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A guard of the language: every piece of StroomQL that Stroom holds in its code or writes for its users is read by
/// the language as it is in this build. It is kept as the language changes, so that a form that is taken out of the
/// language is taken out of what Stroom writes in the same change.
///
/// The queries of the floor map are written by `FloorMapQueryBuilder` in the client, which no module with the
/// language can see, so `TestFloorMapQueryBuilder` pins their text and the copies here are read.
class TestWhatStroomWritesStroomReads {

    private static final String FENCE = "```";
    private static final String TRIPLE_QUOTE = "\"\"\"";
    private static final String STROOM_QL_FENCE = FENCE + "stroomql";

    // An example of the help of a type, as ` * Midnight a month ago: 'startOfDay() - P1M'`.
    private static final Pattern TOOLTIP_EXAMPLE = Pattern.compile("(?m)^ \\* [^:]+: '([^']+)'$");

    // The clauses that a query has once.
    private static final Set<String> SINGLE_CLAUSES = Set.of("from", "window", "select", "limit", "show");

    private static final List<QueryField> FIELDS = List.of(
            QueryField.createDate("EventTime"),
            QueryField.createText("UserId"));

    private static final List<String> FLOOR_MAP_QUERIES = List.of(
            "from param('FactStore')\nselect \n  Key, \n  EffectiveTime, \n"
            + "  toEpoch(EffectiveTime, 'ms') as \"Effective Time Ms\"",
            "from param('EventStore')\n"
            + "eval bucket = floor(EffectiveTime, parseDuration(param('bucketWidth')))\n"
            + "group by bucket\n"
            + "sort by bucket\n"
            + "select bucket, count()",
            "from param('EventStore')\n"
            + "eval allRows = 1\n"
            + "group by allRows\n"
            + "select allRows, min(EffectiveTime), max(EffectiveTime)");
    // What the floor map gives its queries: the width of a bucket is the text of a duration in StroomQL's short
    // form, as FloorMapHistogramBuckets makes it.
    private static final List<Param> FLOOR_MAP_PARAMS = List.of(
            new Param("FactStore", "Facts"),
            new Param("EventStore", "Events"),
            new Param("bucketWidth", "1h"));
    // Every width of a bucket that the floor map can send, which TestFloorMapQueryBuilder pins as the whole of
    // what its ladder makes, with the length of each in milliseconds.
    private static final Map<String, Long> FLOOR_MAP_BUCKET_WIDTHS = Map.of(
            "5m", 300_000L,
            "10m", 600_000L,
            "1h", 3_600_000L,
            "1d", 86_400_000L,
            "30d", 2_592_000_000L);
    // The queries that Stroom writes that don't compile yet: a piece of the text of each, the stage of the plan
    // that rewrites it, and a part of the message that it is refused with until then.
    private static final List<NotDue> NOT_DUE = List.of();

    private static final ExpressionContext CONTEXT = ExpressionContext.builder()
            .dateTimeSettings(DateTimeSettings.builder()
                    .timeZone(UserTimeZone.utc())
                    .referenceTime(Instant.parse("2024-07-01T12:00:00Z").toEpochMilli())
                    .build())
            .maxStringLength(100)
            .build();

    @Test
    void presetTimeRangesAreRead() {
        for (final TimeRange timeRange : TimeRanges.ALL_RANGES) {
            for (final String end : new String[]{timeRange.getFrom(), timeRange.getTo()}) {
                if (end != null) {
                    assertThat(ExpressionParser.parseDateTerm(CONTEXT, end))
                            .as("%s: %s", timeRange.getName(), end)
                            .isNotNull();
                }
            }
        }
    }

    // Every value is written by its own type as StroomQL, and read back as the same value.
    @Test
    void writtenValuesAreReadAsTheSameValue() throws ParseException {
        final List<Val> values = List.of(
                ValDateTime.create(Instant.parse("2024-07-01T09:30:00Z")),
                ValDateTime.create(Instant.parse("2024-07-01T09:30:00.250Z")),
                ValDateTime.create(Instant.parse("1969-12-31T23:59:59Z")),
                ValDate.create(LocalDate.of(2024, 2, 29)),
                ValDuration.create(Duration.ZERO),
                ValDuration.create(Duration.ofMinutes(90)),
                ValDuration.create(Duration.ofHours(24)),
                ValDuration.create(Duration.ofDays(7)),
                ValDuration.create(Duration.ofDays(1).plusHours(2).plusMinutes(30)),
                ValDuration.create(Duration.ofMillis(-1_500)),
                ValDuration.create(Duration.ofNanos(1_001)),
                ValPeriod.create(0, 0, 0),
                ValPeriod.create(0, 0, 1),
                ValPeriod.create(1, 2, 3),
                ValPeriod.create(0, -1, 0),
                ValPeriod.create(0, 1, -3),
                ValPeriod.create(0, 0, 14));
        for (final Val value : values) {
            final StringBuilder written = new StringBuilder();
            value.appendString(written);
            assertThat(evaluate(written.toString()))
                    .as("%s, written as %s", value.type(), written)
                    .isEqualTo(value);
        }
    }

    // What is typed as the value of a term is written as a literal of the type of its field, and is read back.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "DATE     | 2024-07-01T09:30:00Z",
            "DATE     | 2024-07-01T09:30:00.250+01:00",
            "DATE     | now() - P1D",
            "DATE     | startOfDay() - 1h",
            "DAY      | 2024-02-29",
            "DURATION | 1h30m",
            "DURATION | 1d",
            "DURATION | 500ms"})
    void writtenTermValuesAreRead(final FieldType type, final String typed) throws ParseException {
        final String literal = TermLiterals.write(type, Condition.GREATER_THAN, List.of(typed));

        assertThat(evaluate(literal).type().isError())
                .as("%s, written as %s", typed, literal)
                .isFalse();
    }

    // The examples of the help of the clauses, each of which is a clause or more of a query, compiled as a search
    // compiles them, so that a form that is refused after it is parsed, as 1M and window T by 1d are, is seen.
    @Test
    void examplesOfTheHelpOfClausesCompile() {
        final Structures structures = new Structures(UiConfig::new);
        final ResultPageBuilder<QueryHelpRow> rows = new ResultPageBuilder<>(PageRequest.unlimited());
        structures.addRows(PageRequest.unlimited(), "structure.", title -> true, rows);
        final List<String> examples = new ArrayList<>();
        for (final QueryHelpRow row : rows.build().getValues()) {
            final Optional<QueryHelpDetail> detail = structures.fetchDetail(row);
            assertThat(detail).as(row.getTitle()).isPresent();
            examples.addAll(examples(detail.get().getDocumentation()));
        }

        assertThat(examples).hasSizeGreaterThan(40);
        assertThat(examples).allSatisfy(example ->
                assertThatCode(() -> compile(query(example), List.of()))
                        .as(example)
                        .doesNotThrowAnyException());
    }

    // The examples of the help of the type of a datetime field, which the tooltip of a term shows.
    @Test
    void examplesOfTheHelpOfADatetimeFieldAreRead() throws ParseException {
        final List<String> examples = new ArrayList<>();
        final Matcher matcher = TOOLTIP_EXAMPLE.matcher(FieldType.DATE.getDescription());
        while (matcher.find()) {
            examples.add(matcher.group(1));
        }

        assertThat(examples).hasSizeGreaterThan(3);
        for (final String example : examples) {
            assertThat(ExpressionParser.parseDateTerm(CONTEXT, example)).as(example).isNotNull();
            assertThat(evaluate(TermLiterals.write(FieldType.DATE, Condition.GREATER_THAN, List.of(example)))
                    .type().isError()).as(example).isFalse();
        }
    }

    // The examples that the messages of a refused value of a term give, each of which is a value that is taken
    // and is written as StroomQL that is read.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "DATE     | 2024-01-01T00:00:00Z",
            "DATE     | now() - P1D",
            "DAY      | 2024-01-01",
            "DAY      | date(now()) - P1D",
            "DURATION | 1h30m",
            "DURATION | 90s",
            "DURATION | 2d"})
    void examplesOfTheMessagesOfTermValuesAreRead(final FieldType type, final String example)
            throws ParseException {
        assertThatThrownBy(() -> TermLiterals.write(type, Condition.GREATER_THAN, List.of("not a value")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(example);

        final String literal = TermLiterals.write(type, Condition.GREATER_THAN, List.of(example));

        assertThat(evaluate(literal).type().isError())
                .as("%s, written as %s", example, literal)
                .isFalse();
    }

    // The texts that TestFloorMapQueryBuilder pins as what the floor map writes, compiled with the parameters that
    // the floor map gives them.
    @Test
    void queriesOfTheFloorMapCompile() {
        for (final String query : FLOOR_MAP_QUERIES) {
            final List<NotDue> notDue = NOT_DUE.stream()
                    .filter(entry -> query.contains(entry.text()))
                    .toList();
            if (notDue.isEmpty()) {
                assertThatCode(() -> compile(query, FLOOR_MAP_PARAMS)).as(query).doesNotThrowAnyException();
            } else {
                assertThatThrownBy(() -> compile(query, FLOOR_MAP_PARAMS))
                        .as("%s is listed as not due, for %s, but it compiles: take it off the list", query, notDue)
                        .isInstanceOf(RuntimeException.class)
                        .satisfies(e -> assertThat(notDue)
                                .as("Refused, but not for what it is listed for: %s", e.getMessage())
                                .anyMatch(entry -> e.getMessage() != null
                                                   && e.getMessage().contains(entry.refusal())));
            }
        }
    }

    // Each width of a bucket that the floor map can send is read by parseDuration() as the length that the client
    // lays its bars out by, and its histogram query compiles with it.
    @Test
    void everyBucketWidthOfTheFloorMapIsRead() throws ParseException {
        final String histogram = FLOOR_MAP_QUERIES.stream()
                .filter(query -> query.contains("param('bucketWidth')"))
                .findFirst()
                .orElseThrow();
        for (final Map.Entry<String, Long> entry : FLOOR_MAP_BUCKET_WIDTHS.entrySet()) {
            final String width = entry.getKey();
            final Val read = evaluate("parseDuration('" + width + "')");
            assertThat(read).as(width).isEqualTo(ValDuration.create(entry.getValue()));

            final List<Param> params = List.of(
                    new Param("FactStore", "Facts"),
                    new Param("EventStore", "Events"),
                    new Param("bucketWidth", width));
            assertThatCode(() -> compile(histogram, params)).as(width).doesNotThrowAnyException();
        }
    }

    // The server counts the buckets of the floor map from Monday 1970-01-05T00:00Z, as the client lays out its
    // bars, so a bucket of 30 days that the server gives is one that the client has a bar for.
    @Test
    void bucketsOfTheFloorMapAreCountedFromTheFirstMondayOf1970() throws ParseException {
        assertThat(evaluate("floor(datetime('1970-01-20T00:00:00Z'), parseDuration('30d'))").toString())
                .isEqualTo("1970-01-05T00:00:00.000Z");
        assertThat(evaluate("floor(datetime('2026-01-01T10:44:30Z'), parseDuration('30d'))").toString())
                .isEqualTo("2025-12-12T00:00:00.000Z");
    }

    // A query that is of a stage that is built is no longer waited for.
    @Test
    void noListedQueryIsOfAStageThatIsBuilt() {
        assertThat(NOT_DUE).allSatisfy(notDue -> {
            assertThat(notDue.stage()).as(notDue.text()).isGreaterThan(CaseTable.CURRENT_STAGE);
            assertThat(FLOOR_MAP_QUERIES).as(notDue.text()).anyMatch(query -> query.contains(notDue.text()));
        });
    }

    // An example as a whole query: one that starts with no from is given one, the condition of a join is given its
    // join, and one with no select is given one.
    private static String query(final String example) {
        final List<String> lines = new ArrayList<>(example.lines().toList());
        if (example.startsWith("on ")) {
            lines.addFirst("join hr");
        }
        if (!lines.getFirst().startsWith("from ")) {
            lines.addFirst("from Events");
        }
        // A function of a window needs a window.
        if (example.contains("lag(") && lines.stream().noneMatch(line -> line.startsWith("window "))) {
            lines.add(1, "window EventTime by 1h");
        }
        if (linesOutsideText(lines).stream().noneMatch(line -> line.startsWith("select "))) {
            // A show comes after the select that it shows.
            final int show = lines.indexOf(lines.stream()
                    .filter(line -> line.startsWith("show "))
                    .findFirst()
                    .orElse(null));
            lines.add(show < 0
                    ? lines.size()
                    : show, "select UserId");
        }
        return String.join("\n", lines);
    }

    @SuppressWarnings("unchecked")
    private static SearchRequest compile(final String query, final List<Param> params) {
        final SecurityContext securityContext = Mockito.mock(SecurityContext.class);
        Mockito.when(securityContext.asProcessingUserResult(Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(0)).get());
        Mockito.when(securityContext.useAsReadResult(Mockito.any()))
                .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(0)).get());
        final DataSourceResolver dataSourceResolver = Mockito.mock(DataSourceResolver.class);
        Mockito.when(dataSourceResolver.resolveDataSourceRef(Mockito.anyString()))
                .thenAnswer(invocation -> new DocRef("Index", invocation.getArgument(0), invocation.getArgument(0)));
        // The data source that the help gives a native query takes one.
        Mockito.when(dataSourceResolver.takesNativeQuery(Mockito.any()))
                .thenAnswer(invocation -> "Reporting DB".equals(invocation.<DocRef>getArgument(0).getName()));
        final SearchRequestFactory factory = new SearchRequestFactory(
                (show, parentTableSettings) -> parentTableSettings,
                dataSourceResolver,
                () -> criteria -> ResultPage.createUnboundedList(FIELDS),
                securityContext);
        final SearchRequest in = new SearchRequest(
                null,
                new QueryKey("guard"),
                Query.builder().params(params).build(),
                new ArrayList<ResultRequest>(0),
                CONTEXT.getDateTimeSettings(),
                false);
        return factory.create(query, in, CONTEXT);
    }

    private static List<String> examples(final String documentation) {
        final List<String> examples = new ArrayList<>();
        List<String> block = null;
        for (final String line : documentation.lines().map(String::strip).toList()) {
            if (block != null) {
                if (line.startsWith(FENCE)) {
                    // A block with a clause that a query has once on several lines shows several ways to write it.
                    final List<String> lines = linesOutsideText(block);
                    final boolean severalWays = SINGLE_CLAUSES.stream().anyMatch(clause ->
                            lines.stream().filter(written -> written.startsWith(clause + " ")).count() > 1);
                    if (severalWays) {
                        examples.addAll(block.stream().filter(written -> !written.isBlank()).toList());
                    } else {
                        examples.add(String.join("\n", block));
                    }
                    block = null;
                } else {
                    block.add(line);
                }
            } else if (line.equals(STROOM_QL_FENCE)) {
                block = new ArrayList<>();
            }
        }
        return examples;
    }

    // The lines of a block that are not inside text in triple quotes, as the SQL of a sql clause is, whose own
    // clauses are not those of the query.
    private static List<String> linesOutsideText(final List<String> block) {
        final List<String> lines = new ArrayList<>();
        boolean inText = false;
        for (final String line : block) {
            if (!inText) {
                lines.add(line);
            }
            if ((line.length() - line.replace(TRIPLE_QUOTE, "").length()) / TRIPLE_QUOTE.length() % 2 == 1) {
                inText = !inText;
            }
        }
        return lines;
    }

    private static Val evaluate(final String text) throws ParseException {
        final Expression expression = new ExpressionParser(new ParamFactory(Map.of()))
                .parse(CONTEXT, new FieldIndex(), text);
        final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
        expression.addValueReferences(valueReferenceIndex);
        final StoredValues storedValues = valueReferenceIndex.createStoredValues();
        return expression.createGenerator().eval(storedValues, null);
    }


    // --------------------------------------------------------------------------------


    // A query that doesn't compile yet: a piece of its text, the stage that rewrites it, and a part of the message
    // that it is refused with until then.
    private record NotDue(String text, int stage, String refusal) {

    }
}
