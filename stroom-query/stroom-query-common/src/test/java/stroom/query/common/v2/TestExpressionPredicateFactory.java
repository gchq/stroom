/*
 * Copyright 2020 Crown Copyright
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

import stroom.dictionary.api.WordListProvider;
import stroom.docref.DocRef;
import stroom.query.api.Column;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionCondition;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format;
import stroom.query.api.UserTimeZone;
import stroom.query.api.UserTimeZone.Use;
import stroom.query.api.datasource.FieldType;
import stroom.query.api.datasource.QueryField;
import stroom.query.api.token.TokenException;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactories;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactory;
import stroom.query.language.cases.SourceCases;
import stroom.query.language.cases.SourceCases.SourceCase;
import stroom.query.language.cases.SourceCases.SourceRow;
import stroom.query.language.filter.FieldProviderImpl;
import stroom.query.language.filter.SimpleStringExpressionParser.FieldProvider;
import stroom.query.language.filter.SingleFieldProvider;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.Values;
import stroom.util.date.DateUtil;

import org.assertj.core.api.Assumptions;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestExpressionPredicateFactory {

    private static final String NAME = "Name";
    private static final String COUNT_FIELD = "Count";

    private static final Logger LOGGER = LoggerFactory.getLogger(TestExpressionPredicateFactory.class);

    private static final ValueFunctionFactories<String> TEXT_VALUE_FUNCTION_FACTORIES = fieldName ->
            new StringValueFunctionFactory(QueryField.builder().fldName("test").fldType(FieldType.TEXT).build());

    private static final ValueFunctionFactories<String> DATE_VALUE_FUNCTION_FACTORIES = fieldName ->
            new StringValueFunctionFactory(QueryField.builder().fldName("test").fldType(FieldType.DATE).build());


    // --------------------------------------------------------------------------------
    // ExpressionPredicateFactory swallows a bad filter and matches nothing. That is the right
    // result on a debounced filter, but it means the four in-memory quick filter surfaces -
    // global properties, tasks, the explorer tree and activities - cannot see the reason unless
    // they ask for it. These cover the opt-in that lets them.

    private static final QueryField TEST_FIELD = QueryField.createUiText("name");
    private static final FieldProvider TEST_PROVIDER =
            new FieldProviderImpl(List.of(TEST_FIELD), List.of(TEST_FIELD));
    private static final ValueFunctionFactories<String> TEST_VFF =
            StringValueFunctionFactory.create(TEST_FIELD);

    // --------------------------------------------------------------------------------
    // A column that has the Duration format.

    private static final List<Val> DURATIONS = List.of(
            ValDuration.create(3_600_000L),
            ValDuration.create(178_205_000L),
            ValLong.create(5_000L),
            ValString.create("1.5h 30m"),
            ValString.create("-1.5h"),
            ValPeriod.create(0, 0, 1),
            ValString.create("1M"),
            ValString.create("soon"),
            ValDateTime.create(0),
            ValNull.INSTANCE);

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "EQUALS|1h|1h",
            "NOT_EQUALS|1h|2d1h30m5s;5000;1.5h 30m;-1.5h;P1D;1M;soon;1970-01-01T00:00:00.000Z;null",
            "BETWEEN|1h, 1d|1h;1.5h 30m;P1D",
            "IN|1h, 1h 60m, soon, so|1h;1.5h 30m;soon",
            "IN|1h 60m|1.5h 30m",
            "IN|nothing|",
            // As in a text column, words are exact, and blanks are left out.
            "IN|*|",
            "IN|so?n|",
            "IN|Soon|",
            "IN|1h,,2h, |1h;1.5h 30m",
            "IN|,|",
            "IN|''|",
            // As in a text column, these can have wildcards, and ignore case.
            "EQUALS|So*|soon",
            "EQUALS_CASE_SENSITIVE|soon|soon",
            "EQUALS_CASE_SENSITIVE|Soon|",
            "CONTAINS|h|1h;2d1h30m5s;1.5h 30m;-1.5h",
            "STARTS_WITH|s|soon"})
    void durationConditions(final Condition condition, final String value, final String expected) {
        assertDurations(durationTerm(condition, value), expected);
    }

    @Test
    void durationInDictionary() {
        final DocRef docRef = new DocRef("Dictionary", "uuid");
        final WordListProvider wordListProvider = Mockito.mock(WordListProvider.class);
        Mockito.when(wordListProvider.findByUuid("uuid")).thenReturn(Optional.of(docRef));
        Mockito.when(wordListProvider.getWords(docRef)).thenReturn(new String[]{"60m", "", "soon"});
        final ExpressionTerm byName = ExpressionTerm.builder()
                .field("c").condition(Condition.IN_DICTIONARY).value("uuid").build();
        final ExpressionTerm byDocRef = ExpressionTerm.builder()
                .field("c").condition(Condition.IN_DICTIONARY).docRef(docRef).build();

        assertDurations(durationFilter(wordListProvider, byName), "1h;soon");
        assertDurations(durationFilter(wordListProvider, byDocRef), "1h;soon");
        Mockito.when(wordListProvider.getWords(docRef)).thenReturn(new String[]{});
        assertDurations(durationFilter(wordListProvider, byDocRef), null);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GREATER_THAN|1H|Expected a duration for field \"c\" but was given string \"1H\": Unknown unit 'H'",
            "LESS_THAN|soon|Expected a duration for field \"c\" but was given string \"soon\"",
            "GREATER_THAN|''|Expected a duration for field \"c\" but was given string \"\"",
            "BETWEEN|1h|2 durations needed for between query",
            "BETWEEN|2h, 1h|From duration must be lower than to duration",
            "BETWEEN|1h, soon|Expected a duration for field"})
    void durationMistakes(final Condition condition, final String value, final String message) {
        assertThatThrownBy(() -> durationTerm(condition, value)).hasMessageContaining(message);
    }

    @Test
    void durationNullTerm() {
        assertThat(durationTerm(Condition.EQUALS, null)).isEmpty();
        assertThat(durationTerm(Condition.NOT_EQUALS, null)).isEmpty();
        assertThat(durationTerm(Condition.GREATER_THAN, null)).isEmpty();
        assertThat(durationTerm(Condition.BETWEEN, null)).isEmpty();
        assertThat(durationTerm(Condition.IN, null)).isEmpty();
        assertThat(durationFilter(null, ExpressionTerm.builder()
                .field("c")
                .condition(Condition.EQUALS)
                .docRef(new DocRef("Dictionary", "uuid"))
                .build())).isEmpty();
    }

    // They are as they were.
    @Test
    void durationsInOtherFormats() {
        for (final Format format : List.of(Format.GENERAL, Format.TEXT)) {
            assertDurations(durationFilter(format, null, ExpressionTerm.builder()
                    .field("c").condition(Condition.EQUALS).value("1h").build()), "1h");
        }
        assertThatThrownBy(() -> durationFilter(Format.NUMBER, null, ExpressionTerm.builder()
                .field("c").condition(Condition.EQUALS).value("1h").build()))
                .hasMessageContaining("Expected a numeric value");
    }

    // What is not a duration is compared as it is in a text column.
    @Test
    void textInADurationColumn() {
        final List<Val> values = List.of(
                ValString.create("soon"),
                ValString.create("Soon"),
                ValString.create(" soon "),
                ValString.create("so on"),
                ValString.create(""),
                ValString.create(" "),
                ValString.create("*"),
                ValString.create("n?a"),
                ValString.create("nba"),
                ValNull.INSTANCE);
        for (final Condition condition : List.of(
                Condition.EQUALS, Condition.NOT_EQUALS, Condition.EQUALS_CASE_SENSITIVE,
                Condition.NOT_EQUALS_CASE_SENSITIVE, Condition.CONTAINS, Condition.STARTS_WITH, Condition.ENDS_WITH,
                Condition.IN, Condition.IN_DICTIONARY)) {
            for (final String text : List.of(
                    "soon", "Soon", " soon ", "*", "n?a", "\\*", "", " ", "soon,nba", "soon, ,nba", "none")) {
                if (condition == Condition.IN_DICTIONARY && text.isBlank()) {
                    // A text column can't be filtered by a dictionary that is blank.
                    continue;
                }
                final ExpressionTerm term = ExpressionTerm.builder()
                        .field("c").condition(condition).value(text).build();
                final WordListProvider words = Mockito.mock(WordListProvider.class);
                final DocRef docRef = new DocRef("Dictionary", text);
                Mockito.when(words.findByUuid(text)).thenReturn(Optional.of(docRef));
                Mockito.when(words.getWords(docRef)).thenReturn(text.split(","));
                final Optional<Predicate<Values>> expected = durationFilter(Format.TEXT, words, term);
                final Optional<Predicate<Values>> actual = durationFilter(Format.DURATION, words, term);
                assertThat(actual.isPresent()).isEqualTo(expected.isPresent());
                for (final Val val : values) {
                    assertThat(actual.map(predicate -> predicate.test(Values.of(val))))
                            .as(term + " of '" + val + "'")
                            .isEqualTo(expected.map(predicate -> predicate.test(Values.of(val))));
                }
            }
        }
    }

    // Reading text as a duration is slow, so it mustn't be done for each word.
    @Test
    void durationIsReadOnceForAllWords() {
        final AtomicInteger reads = new AtomicInteger();
        final ValueFunctionFactory<Val> factory = new ValFunctionFactory(
                Column.builder().format(Format.DURATION).build()) {
            @Override
            public Optional<Function<Val, Long>> createDurationExtractor() {
                return super.createDurationExtractor().map(extractor -> val -> {
                    reads.incrementAndGet();
                    return extractor.apply(val);
                });
            }
        };
        final Predicate<Val> predicate = new ExpressionPredicateFactory().createOptional(
                ExpressionOperator.builder().addTerm(ExpressionTerm.builder()
                        .field("c").condition(Condition.IN).value("1h,2h,3h,soon,later").build()).build(),
                name -> factory,
                DateTimeSettings.builder().build()).orElseThrow();
        assertThat(predicate.test(ValString.create("N/A"))).isFalse();
        assertThat(reads.get()).isEqualTo(1);
    }

    private static Optional<Predicate<Values>> durationTerm(final Condition condition, final String value) {
        return durationFilter(null, ExpressionTerm.builder().field("c").condition(condition).value(value).build());
    }

    private static Optional<Predicate<Values>> durationFilter(final WordListProvider wordListProvider,
                                                      final ExpressionTerm term) {
        return durationFilter(Format.DURATION, wordListProvider, term);
    }

    private static Optional<Predicate<Values>> durationFilter(final Format format,
                                                      final WordListProvider wordListProvider,
                                                      final ExpressionTerm term) {
        final Column column = Column.builder().id("c").name("c").format(format).build();
        return new ExpressionPredicateFactory(wordListProvider).createOptional(
                ExpressionOperator.builder().addTerm(term).build(),
                RowUtil.createColumnNameValExtractor(List.of(column)),
                DateTimeSettings.builder().build());
    }

    private static void assertDurations(final Optional<Predicate<Values>> predicate, final String expected) {
        assertThat(DURATIONS.stream()
                .filter(val -> predicate.orElseThrow().test(Values.of(val)))
                .map(String::valueOf)
                .collect(Collectors.joining(";")))
                .isEqualTo(expected == null
                        ? ""
                        : expected);
    }

    @Test
    void testErrorConsumer_isNotifiedAndStillMatchesNothing() {
        final AtomicReference<TokenException> captured = new AtomicReference<>();

        final List<String> result = new ExpressionPredicateFactory().filterAndSortStream(
                        Stream.of("alpha", "beta"),
                        // A trailing operator - the transient state of typing "alpha and beta".
                        "alpha and",
                        TEST_PROVIDER,
                        TEST_VFF,
                        DateTimeSettings.builder().build(),
                        Optional.empty(),
                        captured::set)
                .toList();

        assertThat(result).isEmpty();
        assertThat(captured.get()).isNotNull();
        assertThat(captured.get().getToken()).isNotNull();
    }

    @Test
    void testErrorConsumer_notNotifiedWhenTheFilterIsFine() {
        final AtomicReference<TokenException> captured = new AtomicReference<>();

        final List<String> result = new ExpressionPredicateFactory().filterAndSortStream(
                        Stream.of("alpha", "beta"),
                        "alpha",
                        TEST_PROVIDER,
                        TEST_VFF,
                        DateTimeSettings.builder().build(),
                        Optional.empty(),
                        captured::set)
                .toList();

        assertThat(result).containsExactly("alpha");
        assertThat(captured.get()).isNull();
    }

    @Test
    void testErrorConsumer_omittingItKeepsTheHistoricBehaviour() {
        // Every other caller passes no consumer and must keep matching nothing without throwing.
        assertThatCode(() -> {
            final List<String> result = new ExpressionPredicateFactory().filterAndSortStream(
                            Stream.of("alpha", "beta"),
                            "alpha and",
                            TEST_PROVIDER,
                            TEST_VFF,
                            DateTimeSettings.builder().build(),
                            Optional.empty())
                    .toList();
            assertThat(result).isEmpty();
        }).doesNotThrowAnyException();
    }

    @TestFactory
    List<DynamicTest> textMatcherTestFactory() {

        // Each test is run in normal ("foorbar") and negated form ("!foorbar")
        return new ArrayList<>(List.of(
                makeStringMatchTest("Contains",
                        "map",
                        List.of("map",
                                "a map",
                                "mapping"),
                        List.of("maap")),

                // A quick filter's contains reads `*` and `?` as themselves, as the database does.
                makeStringMatchTest("Contains a star",
                        "a*b",
                        List.of("a*b",
                                "xa*bx"),
                        List.of("ab",
                                "axxb")),
                makeStringMatchTest("Contains a question mark",
                        "a?b",
                        List.of("a?b"),
                        List.of("axb")),
                // A quick filter's regular expression ignores the case of any letter, as the database does.
                makeStringMatchTest("Regular expression ignores the case of any letter",
                        "/^é",
                        List.of("é",
                                "Éa"),
                        List.of("e",
                                "aé")),

                // A quick filter's equals has `*` and `?` as wildcards, and `\` before one of them or another `\`
                // makes it itself, as the database has it.
                makeStringMatchTest("Equals with wildcards",
                        "=a*c?",
                        List.of("abcd",
                                "ACD",
                                "a\nbcd"),
                        List.of("abc",
                                "xabcd")),
                makeStringMatchTest("Equals with an escaped star",
                        "=a\\*",
                        List.of("a*",
                                "A*"),
                        List.of("ab",
                                "a\\*")),
                makeStringMatchTest("Equals with an escaped backslash",
                        "=a\\\\b",
                        List.of("a\\b"),
                        List.of("a\\\\b",
                                "ab")),
                makeStringMatchTest("Equals with an escaped backslash and a wildcard",
                        "=a\\\\*",
                        List.of("a\\",
                                "a\\bc"),
                        List.of("a",
                                "ab")),

                // `+` is no match type, so is part of the value.
                makeStringMatchTest("Contains a plus",
                        "+map",
                        List.of("+map",
                                "a +map"),
                        List.of("map",
                                "mapping")),

                makeStringMatchTest("Contains with operator (case sensitive)",
                        "=+map",
                        List.of("map",
                                "a map",
                                "mapping"),
                        List.of("MAP",
                                "A MAP",
                                "MAAP")),

                makeStringMatchTest("Starts with",
                        "^this_",
                        List.of("THIS_IS_MY_FEED",
                                "this_is_my_feed",
                                "THIS_IS_MY_FEED_TOO",
                                "this_is_my_feed_too"),
                        List.of("NOT_THIS_IS_MY_FEED")),

                makeStringMatchTest("Starts with (case sensitive)",
                        "=^this_",
                        List.of("this_is_my_feed",
                                "this_is_my_feed_too"),
                        List.of("THIS_IS_MY_FEED",
                                "THIS_IS_MY_FEED_TOO")),

                makeStringMatchTest("Starts with (caret)",
                        "^^this_",
                        List.of("^THIS_IS_MY_FEED",
                                "^this_is_my_feed",
                                "^THIS_IS_MY_FEED_TOO",
                                "^this_is_my_feed_too"),
                        List.of("NOT_THIS_IS_MY_FEED")),

                makeStringMatchTest("Ends with",
                        "$feed",
                        List.of("THIS_IS_MY_FEED",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED",
                                "so_is_this_is_my_feed"),
                        List.of("THIS_IS_MY_FEED_NOT")),

                makeStringMatchTest("Ends with (case sensitive)",
                        "=$feed",
                        List.of("this_is_my_feed",
                                "so_is_this_is_my_feed"),
                        List.of("THIS_IS_MY_FEED",
                                "SO_IS_THIS_IS_MY_FEED")),

                makeStringMatchTest("Ends with (dollar)",
                        "$feed$",
                        List.of("THIS_IS_MY_FEED$",
                                "this_is_my_feed$",
                                "SO_IS_THIS_IS_MY_FEED$",
                                "so_is_this_is_my_feed$"),
                        List.of("THIS_IS_MY_FEED_NOT")),

                makeStringMatchTest("Exact match",
                        "=this_is_my_feed",
                        List.of("THIS_IS_MY_FEED",
                                "this_is_my_feed"),
                        List.of("NOT_THIS_IS_MY_FEED", "NOT_THIS_IS_MY_FEED_NOT", "THIS_IS_MY_FEED_NOT")),

                makeStringMatchTest("Greater than",
                        ">DD",
                        List.of("EE",
                                "FF"),
                        List.of("CC", "DD")),

                makeStringMatchTest("Greater than or equals",
                        ">=DD",
                        List.of("DD",
                                "EE",
                                "FF"),
                        List.of("CC")),

                makeStringMatchTest("Less than",
                        "<DD",
                        List.of("BB",
                                "CC"),
                        List.of("DD", "EE")),

                makeStringMatchTest("Less than or equals",
                        "<=DD",
                        List.of("BB",
                                "DD",
                                "DD"),
                        List.of("EE")),

                makeStringMatchTest("Exact match (case sensitive)",
                        "==this_is_my_feed",
                        List.of("this_is_my_feed"),
                        List.of("THIS_IS_MY_FEED")),

                makeStringMatchTest("Chars anywhere 1",
                        "~timf",
                        List.of("THIS_IS_MY_FEED",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED",
                                "timf",
                                "TIMF",
                                "th  i   s i  s m  y feed"),
                        List.of("NOT_THIS_IS_MY_XEED", "fmit", "FMIT")),

                makeStringMatchTest("Chars anywhere 1 (upper case)",
                        "~TIMF",
                        List.of("THIS_IS_MY_FEED",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED",
                                "timf",
                                "TIMF",
                                "th  i   s i  s m  y feed"),
                        List.of("NOT_THIS_IS_MY_XEED", "fmit", "FMIT")),

                makeStringMatchTest("Chars anywhere 2",
                        "~t_i_m_f",
                        List.of("THIS_IS_MY_FEED",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED"),
                        List.of("NOT_THIS_IS_MY_XEED", "timf")),

                makeStringMatchTest("Chars anywhere 2 (upper case)",
                        "~T_I_M_F",
                        List.of("THIS_IS_MY_FEED",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED"),
                        List.of("NOT_THIS_IS_MY_XEED", "timf")),

                makeStringMatchTest("Chars anywhere (numbers)",
                        "~99",
                        List.of("THIS_IS_FEED_99",
                                "99_THIS_IS_FEED",
                                "THIS_IS_99_FEED"),
                        List.of("NOT_THIS_IS_MY_FEED")),

                makeStringMatchTest("Chars anywhere (special chars)",
                        "~(xml)",
                        List.of("Events (XML)",
                                "Events (XML) too",
                                "(XML) Events"),
                        List.of("Events XML")),

                makeStringMatchTest("Word boundary match 1",
                        "?TIMF",
                        List.of("THIS_IS_MY_FEED",
                                "THIS__IS__MY__FEED",
                                "THIS-IS-MY-FEED",
                                "THIS  IS  MY  FEED",
                                "this.is.my.feed",
                                "THIS IS MY FEED",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED",
                                "SO_IS_THIS_IS_MY_FEED_TOO"),
                        List.of("timf", "TIMF")),

                makeStringMatchTest("Word boundary match 2",
                        "?ThIsMF",
                        List.of("THIS_IS_MY_FEED",
                                "THIS-IS-MY-FEED",
                                "THIS IS MY FEED",
                                "this.is.my.feed",
                                "this_is_my_feed",
                                "SO_IS_THIS_IS_MY_FEED"),
                        List.of("TXHIS_IS_MY_FEED", "timf", "TIMF")),

                makeStringMatchTest("Word boundary match 3",
                        "?OTheiMa",
                        List.of("the cat sat on their mat",
                                "on their mat",
                                "Of their magic"),
                        List.of("the cat sat on the mat", "sat on there mat", "ON THE MIX")),

                makeStringMatchTest("Word boundary match 4",
                        "?OTheiMa",
                        List.of("theCatSatOnTheirMat",
                                "TheCatSatOnTheirMat",
                                "OfTheirMagic"),
                        List.of("theCatSatOnTheMat", "satOnThereMat", "OnTheMix", "on their moat")),

                makeStringMatchTest("Word boundary match 5",
                        "?CPSP",
                        List.of("CountPipelineSQLPipe",
                                "CountPipelineSwimPipe",
                                "CountPipelineSoQueueLongPipe"),
                        List.of("CountPipelineSoQueueLong")),

                makeStringMatchTest("Word boundary match 6 (camel + delimited) ",
                        "?JDCN",
                        List.of("stroom.job.db.connection.jdbcDriverClassName"),
                        List.of("stroom.job.db.connection.jdbcDriverPassword")),

                makeStringMatchTest("Word boundary match 7 (camel + delimited) ",
                        "?SJDCJDCN",
                        List.of("stroom.job.db.connection.jdbcDriverClassName"),
                        List.of("stroom.job.db.connection.jdbcDriverPassword")),

                makeStringMatchTest("Word boundary match 8",
                        "?MFN",
                        List.of("MY_FEED NAME"),
                        List.of("MY FEEDNAME")),

                makeStringMatchTest("Word boundary match 9 (one word)",
                        "?A",
                        List.of("alpha",
                                "alpha bravo",
                                "bravo alpha"),
                        List.of("bravo")),

                makeStringMatchTest("Word boundary (brackets)",
                        "?Xml",
                        List.of("Events (XML)",
                                "Events (XML) too",
                                "Events [XML] too",
                                "Events XML",
                                "(XML) Events",
                                "(XML)"),
                        List.of("XXML")),

                makeStringMatchTest("Word boundary match (numbers)",
                        "?A99",
                        List.of("THIS_IS_MY_FEED_a99",
                                "a99_this_is_my_feed",
                                "IS_THIS_IS_a99_FEED"),
                        List.of("TXHIS_IS_MY_FEED", "timf", "TIMF")),

                makeStringMatchTest("Word boundary match (numbers) 2",
                        "?TIM",
                        List.of("THIS_IS_MY_FEED_a99",
                                "a99_this_is_my_feed",
                                "TXHIS_IS_MY_FEED",
                                "IS_THIS_IS_a99_MY_FEED"),
                        List.of("IS_THIS_IS_a99_A_FEED", "timf", "TIMF")),

                makeStringMatchTest("Single letter (lower case)",
                        "b",
                        List.of("B", "BCD", "ABC", "b", "bcd", "abc"),
                        List.of("A", "C")),

                makeStringMatchTest("Single letter (upper case)",
                        "B",
                        List.of("B", "BCD", "XX_BCD", "ABC"),
                        List.of("A", "C")),

                makeStringMatchTest("Regex partial match",
                        "/(wo)?man$",
                        List.of("a Man",
                                "MAN",
                                "A Woman",
                                "human"),
                        List.of("A MAN WALKED BY",
                                "WOMAN ",
                                "Manly")),

                makeStringMatchTest("Regex full match",
                        "/^(wo)?man$",
                        List.of("Man",
                                "MAN",
                                "Woman"),
                        List.of("A MAN WALKED BY",
                                "WOMAN ",
                                "human",
                                "Manly")),

//                makeFuzzyMatchTest("Invalid Regex, nothing will match",
//                        "/(wo?man$",
//                        List.of(),
//                        List.of("MAN",
//                                "A MAN",
//                                "A MAN WALKED BY",
//                                "WOMAN")),

                makeStringMatchTest("Regex with null values",
                        "/^man",
                        List.of("MAN"),
                        Arrays.asList(null,
                                "A MAN",
                                "WOMAN")),

                makeStringMatchTest("No user input",
                        "",
                        List.of("B", "BCD", "XX_BCD"),
                        Collections.emptyList()),

                makeStringMatchTest("Null/empty items",
                        "a",
                        List.of("A", "ABCD", "abcd", "dcba"),
                        Arrays.asList("", null))
        ));
    }

    @TestFactory
    List<DynamicTest> dateMatcherTestFactory() {

        // Each test is run in normal ("foorbar") and negated form ("!foorbar")
        return new ArrayList<>(List.of(

                makeDateMatchTest("Date equals",
                        "=\"2000-01-01T00:00:00.000Z\"",
                        List.of("2000-01-01T00:00:00.000Z"),
                        List.of("2001-01-01T00:00:00.000Z")),

                makeDateMatchTest("Date equals date expression",
                        "=week()",
                        List.of("1999-12-27T00:00:00.000Z"),
                        List.of("2001-01-01T00:00:00.000Z")),

                makeDateMatchTest("Date greater than",
                        ">\"2000-01-01T00:00:00.000Z\"",
                        List.of("2001-01-01T00:00:00.000Z"),
                        List.of("1999-01-01T00:00:00.000Z")),

                makeDateMatchTest("Date greater than or equal to",
                        ">=week()",
                        List.of("1999-12-27T00:00:00.000Z",
                                "2001-01-01T00:00:00.000Z"),
                        List.of("1999-01-01T00:00:00.000Z")),

                makeDateMatchTest("Date less than",
                        "<\"2000-01-01T00:00:00.000Z\"",
                        List.of("1999-01-01T00:00:00.000Z"),
                        List.of("2001-01-01T00:00:00.000Z")),

                makeDateMatchTest("Date less than or equal to",
                        "<=week()",
                        List.of("1999-12-27T00:00:00.000Z",
                                "1999-01-01T00:00:00.000Z"),
                        List.of("2001-01-01T00:00:00.000Z"))
        ));
    }

    @TestFactory
    List<DynamicTest> comparatorTestFactory() {
        return new ArrayList<>(List.of(
                makeComparatorTest("1",
                        "catmat",
                        List.of(
                                "catmat",
                                "the catmat",
                                "cat mat",
                                "the cat mat",
                                "the cat the mat",
                                "the cat on the mat",
                                "the cat sat on the mat"
                        ))
        ));
    }

    @Test
    void testWildcardReplacement() {
        testWildcardReplacement("this*", "this.*");
        testWildcardReplacement("this?", "this.");
        testWildcardReplacement("this\\*", "this*");
        testWildcardReplacement("this\\?", "this?");
        testWildcardReplacement("this\\", "this\\");
        testWildcardReplacement("th*is", "th.*is");
        testWildcardReplacement("th?is", "th.is");
        testWildcardReplacement("th\\*is", "th*is");
        testWildcardReplacement("th\\?is", "th?is");
        testWildcardReplacement("th\\is", "th\\is");
        testWildcardReplacement("*user1 (xxx) yyy*", ".*user1\\Q \\E\\Q(\\Exxx\\Q)\\E\\Q \\Eyyy.*");
    }

    // A field of days is matched by its days, as a Lucene index matches it, so a day is the same day whatever the
    // zone of the query, and a term's value that isn't a date is a date term whose day in that zone is taken.
    @Test
    void dayFieldIsMatchedByItsDays() {
        final QueryField day = QueryField.createDay("Day");
        final DateTimeSettings plusFive = DateTimeSettings.builder()
                .timeZone(UserTimeZone.builder().use(Use.OFFSET).offsetHours(5).build())
                .referenceTime(Instant.parse("2024-02-29T20:00:00Z").toEpochMilli())
                .build();

        assertThat(matches(day, Condition.EQUALS, "2024-02-29", plusFive, "2024-02-29")).isTrue();
        assertThat(matches(day, Condition.EQUALS, "2024-02-29", plusFive, "2024-03-01")).isFalse();
        assertThat(matches(day, Condition.GREATER_THAN, "2024-02-29", plusFive, "2024-03-01")).isTrue();
        assertThat(matches(day, Condition.LESS_THAN, "2024-02-29", plusFive, "2024-02-28")).isTrue();
        assertThat(matches(day, Condition.BETWEEN, "2024-02-01,2024-02-29", plusFive, "2024-02-29")).isTrue();
        assertThat(matches(day, Condition.IN, "2024-02-01, 2024-02-29", plusFive, "2024-02-29")).isTrue();
        // A datetime is compared with each day's midnight in UTC, as a column of datetimes held a day before it
        // had days. day() is midnight on the 1st of March at +5, 19:00 on the 29th of February in UTC.
        assertThat(matches(day, Condition.GREATER_THAN, "day()", plusFive, "2024-03-01")).isTrue();
        assertThat(matches(day, Condition.LESS_THAN, "day()", plusFive, "2024-02-29")).isTrue();
        assertThat(matches(day, Condition.EQUALS, "day()", plusFive, "2024-03-01")).isFalse();
        // So a time range that ends at now takes in today.
        assertThat(matches(day, Condition.LESS_THAN, "now()", plusFive, "2024-02-29")).isTrue();
        assertThat(matches(day, Condition.GREATER_THAN_OR_EQUAL_TO, "now() - 1d", plusFive, "2024-02-29")).isTrue();
        assertThat(matches(day, Condition.GREATER_THAN_OR_EQUAL_TO, "now() - 1d", plusFive, "2024-02-28"))
                .isFalse();
        // A row whose value isn't a day has none.
        assertThat(matches(day, Condition.EQUALS, "2024-02-29", plusFive, "soon")).isFalse();
        assertThat(matches(day, Condition.NOT_EQUALS, "2024-02-29", plusFive, "soon")).isTrue();
    }

    @Test
    void ipAddressFieldIsMatchedByItsAddress() {
        final QueryField ip = QueryField.createIpV4Address("Ip");
        final DateTimeSettings utc = DateTimeSettings.builder().build();

        assertThat(matches(ip, Condition.EQUALS, "10.0.0.1", utc, "10.0.0.1")).isTrue();
        assertThat(matches(ip, Condition.EQUALS, "::ffff:10.0.0.1", utc, "10.0.0.1")).isTrue();
        assertThat(matches(ip, Condition.EQUALS, "2001:DB8::1", utc, "2001:db8:0::1")).isTrue();
        assertThat(matches(ip, Condition.NOT_EQUALS, "10.0.0.1", utc, "10.0.0.2")).isTrue();
        assertThat(matches(ip, Condition.GREATER_THAN, "10.0.0.9", utc, "10.0.0.10")).isTrue();
        assertThat(matches(ip, Condition.LESS_THAN, "10.0.0.9", utc, "10.0.0.10")).isFalse();
        assertThat(matches(ip, Condition.BETWEEN, "10.0.0.0,10.255.255.255", utc, "10.1.2.3")).isTrue();
        assertThat(matches(ip, Condition.BETWEEN, "10.0.0.0,10.255.255.255", utc, "11.0.0.0")).isFalse();
        assertThat(matches(ip, Condition.IN, "10.0.0.1, 10.0.0.2", utc, "10.0.0.2")).isTrue();
        // A network in CIDR notation is the range of its addresses.
        assertThat(matches(ip, Condition.EQUALS, "192.168.1.0/24", utc, "192.168.1.77")).isTrue();
        assertThat(matches(ip, Condition.EQUALS, "192.168.1.0/24", utc, "192.168.2.1")).isFalse();
        assertThat(matches(ip, Condition.NOT_EQUALS, "192.168.1.0/24", utc, "192.168.2.1")).isTrue();
        assertThat(matches(ip, Condition.IN, "10.0.0.0/8, 192.168.1.1", utc, "10.9.9.9")).isTrue();
        assertThat(matches(ip, Condition.EQUALS, "2001:db8::/32", utc, "2001:db8:1::5")).isTrue();
    }

    @Test
    void typedValueThatCantBeReadIsRefused() {
        assertThatThrownBy(() -> matches(QueryField.createIpV4Address("Ip"), Condition.EQUALS, "10.0.0.256",
                DateTimeSettings.builder().build(), "10.0.0.1"))
                .hasMessageContaining("'10.0.0.256' can't be read as an IP address");
    }

    // A field of durations is matched by its milliseconds, as a column shown as durations is.
    @Test
    void durationFieldIsMatchedByItsMilliseconds() {
        final QueryField duration = QueryField.createDuration("Duration");
        final DateTimeSettings utc = DateTimeSettings.builder().build();

        assertThat(matches(duration, Condition.EQUALS, "1h", utc, "60m")).isTrue();
        assertThat(matches(duration, Condition.GREATER_THAN, "30m", utc, "1h")).isTrue();
        assertThat(matches(duration, Condition.GREATER_THAN, "30m", utc, "10m")).isFalse();
        assertThat(matches(duration, Condition.GREATER_THAN, "30m", utc, "later")).isFalse();
        // A whole number is milliseconds, as before the field had durations.
        assertThat(matches(duration, Condition.EQUALS, "3600000", utc, "1h")).isTrue();
        // Exactly, as a Lucene index finds it, so a part of a millisecond counts.
        assertThat(matches(duration, Condition.EQUALS, "1ms", utc, "1500us")).isFalse();
        assertThat(matches(duration, Condition.GREATER_THAN, "1ms", utc, "1500us")).isTrue();
        // A duration can have spaces, so in splits only at commas.
        assertThat(matches(duration, Condition.IN, "1h 30m, 2h", utc, "90m")).isTrue();
        assertThat(matches(duration, Condition.IN, "1h 30m, 2h", utc, "30m")).isFalse();
    }

    // A condition of text, as contains, matches the text of a value, as before the field had its type.
    @Test
    void conditionOfTextMatchesTheText() {
        final DateTimeSettings utc = DateTimeSettings.builder().build();

        assertThat(matches(QueryField.createIpV4Address("Ip"), Condition.CONTAINS, "10.1.", utc, "10.1.2.3"))
                .isTrue();
        assertThat(matches(QueryField.createIpV4Address("Ip"), Condition.CONTAINS, "10.1.", utc, "10.2.2.3"))
                .isFalse();
        assertThat(matches(QueryField.createDay("Day"), Condition.CONTAINS, "-02-", utc, "2024-02-29"))
                .isTrue();
    }

    // The values of a day's between are split as date terms are, keeping an expression together.
    @Test
    void dayBetweenWithAnExpression() {
        final DateTimeSettings utc = DateTimeSettings.builder().build();

        assertThat(matches(QueryField.createDay("Day"), Condition.BETWEEN,
                "2024-02-01, 2024-02-28T00:00:00Z + 1d", utc, "2024-02-29")).isTrue();
        assertThat(matches(QueryField.createDay("Day"), Condition.BETWEEN,
                "2024-02-01, 2024-02-28T00:00:00Z + 1d", utc, "2024-03-01")).isFalse();
    }

    @Test
    void dayExpressionThatCantBeReadIsRefused() {
        assertThatThrownBy(() -> matches(QueryField.createDay("Day"), Condition.EQUALS, "day() +",
                DateTimeSettings.builder().build(), "2024-02-29"))
                .hasMessageContaining("Field \"Day\"")
                .hasMessageContaining("'day() +' can't be read as a day");
    }

    // Has without a literal, as a parameter gives, finds the words of the text of any field.
    @Test
    void untypedHasFindsWords() {
        final DateTimeSettings utc = DateTimeSettings.builder().build();

        assertThat(matches(QueryField.createText("Name"), Condition.HAS, "LOGIN failed", utc, "Failed login"))
                .isTrue();
        assertThat(matches(QueryField.createText("Name"), Condition.HAS, "log", utc, "Failed login")).isFalse();
        assertThat(matches(QueryField.createText("Name"), Condition.HAS_CASE_SENSITIVE, "failed", utc,
                "Failed login")).isFalse();
        assertThat(matches(QueryField.createIpV4Address("Ip"), Condition.HAS, "\"1 2\"", utc, "10.1.2.3")).isTrue();
        assertThatThrownBy(() -> matches(QueryField.createText("Name"), Condition.HAS, "!", utc, "a"))
                .hasMessageContaining("The pattern of has has no word");
    }

    // The options of has are the source's own search, which Stroom can't do, typed or not.
    // A source's own test of has, as an index's analyser is, decides a term of has, and similar() is refused, as
    // only a source with a field of vectors can search it.
    @Test
    void hasIsASourcesOwnTestWhereItHasOneAndSimilarIsRefused() {
        final QueryField field = QueryField.createText("Name");
        final DateTimeSettings utc = DateTimeSettings.builder().build();
        final ExpressionOperator has = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder().field("Name").condition(Condition.HAS).literal("'apple'").build())
                .build();
        final Predicate<String> predicate = new ExpressionPredicateFactory()
                .withHasTests(term -> value -> value.startsWith("["))
                .createOptional(has, StringValueFunctionFactory.create(field), utc)
                .orElseThrow();

        assertThat(predicate.test("[pear]")).isTrue();
        assertThat(predicate.test("apple")).isFalse();

        final ExpressionOperator similar = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("Name")
                        .condition(Condition.EQUALS)
                        .value("apple")
                        .options(Map.of(TypedTerms.SIMILAR_OPTION, "true"))
                        .build())
                .build();
        assertThatThrownBy(() -> new ExpressionPredicateFactory().createOptional(
                similar, StringValueFunctionFactory.create(field), utc))
                .hasMessageContaining("field \"Name\" isn't of vectors");
    }

    @Test
    void hasWithOptionsIsRefused() {
        final QueryField field = QueryField.createText("Name");
        for (final ExpressionTerm.Builder term : List.of(
                ExpressionTerm.builder().literal("'a'"),
                ExpressionTerm.builder().value("a"))) {
            final ExpressionOperator where = ExpressionOperator.builder()
                    .addTerm(term.field("Name")
                            .condition(Condition.HAS)
                            .options(Map.of("fuzziness", "AUTO"))
                            .build())
                    .build();
            assertThatThrownBy(() -> new ExpressionPredicateFactory(null).createOptional(
                    where, StringValueFunctionFactory.create(field), DateTimeSettings.builder().build()))
                    .hasMessageContaining("options of the source's own search");
        }
    }

    private static boolean matches(final QueryField field,
                                   final Condition condition,
                                   final String value,
                                   final DateTimeSettings dateTimeSettings,
                                   final String row) {
        return new ExpressionPredicateFactory(null).createOptional(
                        ExpressionOperator.builder()
                                .addTerm(field.getFldName(), condition, value)
                                .build(),
                        StringValueFunctionFactory.create(field),
                        dateTimeSettings)
                .orElseThrow()
                .test(row);
    }

    @Test
    void testNullExpression() {
        final QueryField field = QueryField.createText("myField");
        final ValueFunctionFactories<String> valueFunctionFactories = StringValueFunctionFactory.create(field);

        final ExpressionOperator expressionOperator = null;

        final Predicate<String> stringPredicate = new ExpressionPredicateFactory().create(
                expressionOperator,
                valueFunctionFactories);

        assertThat(stringPredicate.test("foo"))
                .isTrue();
        assertThat(stringPredicate.test("bar"))
                .isTrue();
    }

    @Test
    void testNullOperator() {
        final QueryField field = QueryField.createText("myField");
        final ValueFunctionFactories<String> valueFunctionFactories = StringValueFunctionFactory.create(field);

        final ExpressionOperator expressionOperator = ExpressionOperator.builder()
                .op(null)
                .build();

        final Predicate<String> stringPredicate = new ExpressionPredicateFactory().create(
                expressionOperator,
                valueFunctionFactories);

        assertThat(stringPredicate.test("foo"))
                .isTrue();
        assertThat(stringPredicate.test("bar"))
                .isTrue();
    }

    @Test
    void testEmptyOperator_and() {
        final QueryField field = QueryField.createText("myField");
        final ValueFunctionFactories<String> valueFunctionFactories = StringValueFunctionFactory.create(field);

        final ExpressionOperator expressionOperator = ExpressionOperator.builder()
                .op(Op.AND)
                .build();

        final Predicate<String> stringPredicate = new ExpressionPredicateFactory().create(expressionOperator,
                valueFunctionFactories);

        assertThat(stringPredicate.test("foo"))
                .isTrue();
        assertThat(stringPredicate.test("bar"))
                .isTrue();
    }

    @Test
    void testEmptyOperator_or() {
        final QueryField field = QueryField.createText("myField");
        final ValueFunctionFactories<String> valueFunctionFactories = StringValueFunctionFactory.create(field);

        final ExpressionOperator expressionOperator = ExpressionOperator.builder()
                .op(Op.OR)
                .build();

        final Predicate<String> stringPredicate = new ExpressionPredicateFactory().create(expressionOperator,
                valueFunctionFactories);

        assertThat(stringPredicate.test("foo"))
                .isTrue();
        assertThat(stringPredicate.test("bar"))
                .isTrue();
    }

    @Test
    void testCreate() {
        final QueryField field = QueryField.createText("myField");
        final ValueFunctionFactories<String> valueFunctionFactories = StringValueFunctionFactory.create(field);

        final ExpressionOperator expressionOperator = ExpressionOperator.builder()
                .op(Op.AND)
                .addTerm(ExpressionTerm.equals(field.getFldName(), "foo"))
                .build();

        final Predicate<String> stringPredicate = new ExpressionPredicateFactory().create(expressionOperator,
                valueFunctionFactories);

        assertThat(stringPredicate.test("foo"))
                .isTrue();
        assertThat(stringPredicate.test("bar"))
                .isFalse();
    }

    private void testWildcardReplacement(final String in, final String expected) {
        final String out;
        if (ExpressionPredicateFactory.containsWildcard(in)) {
            out = ExpressionPredicateFactory.replaceWildcards(in);
        } else {
            out = ExpressionPredicateFactory.unescape(in);
        }
        assertThat(out).isEqualTo(expected);
    }

    private void doStringMatchTest(final String userInput,
                                   final List<String> expectedMatches,
                                   final List<String> expectedNonMatches) {

        LOGGER.info("Testing input [{}]", userInput);
        final List<String> actualMatches = filterAndSortStrings(
                userInput,
                Stream.concat(expectedMatches.stream(), expectedNonMatches.stream()))
                .toList();

        assertThat(actualMatches)
                .containsExactlyInAnyOrderElementsOf(expectedMatches);

        final String negatedInput = StringPredicateFactory.NOT_OPERATOR_STR + userInput;

        LOGGER.info("Testing negated input [{}]", negatedInput);
        final List<String> actualNegatedMatches = filterAndSortStrings(
                negatedInput,
                Stream.concat(expectedMatches.stream(), expectedNonMatches.stream()))
                .toList();

        assertThat(actualNegatedMatches)
                .containsExactlyInAnyOrderElementsOf(expectedNonMatches);
    }

    private Stream<String> filterAndSortStrings(final String userInput, final Stream<String> stream) {
        return new ExpressionPredicateFactory()
                .filterAndSortStream(stream, userInput, Optional.of(Comparator.nullsFirst(Comparator.naturalOrder())));
    }

    private DynamicTest makeDateMatchTest(final String testName,
                                          final String userInput,
                                          final List<String> expectedMatches,
                                          final List<String> expectedNonMatches) {
        return DynamicTest.dynamicTest(testName, () ->
                doDateMatchTest(userInput, expectedMatches, expectedNonMatches));
    }


    private void doDateMatchTest(final String userInput,
                                 final List<String> expectedMatches,
                                 final List<String> expectedNonMatches) {

        LOGGER.info("Testing input [{}]", userInput);
        final List<String> actualMatches = filterAndSortDates(
                userInput,
                Stream.concat(expectedMatches.stream(), expectedNonMatches.stream()))
                .toList();

        assertThat(actualMatches)
                .containsExactlyInAnyOrderElementsOf(expectedMatches);

        final String negatedInput = StringPredicateFactory.NOT_OPERATOR_STR + userInput;

        LOGGER.info("Testing negated input [{}]", negatedInput);
        final List<String> actualNegatedMatches = filterAndSortDates(
                negatedInput,
                Stream.concat(expectedMatches.stream(), expectedNonMatches.stream()))
                .toList();

        assertThat(actualNegatedMatches)
                .containsExactlyInAnyOrderElementsOf(expectedNonMatches);
    }

    private Stream<String> filterAndSortDates(final String userInput, final Stream<String> stream) {
        final DateTimeSettings dateTimeSettings = DateTimeSettings
                .builder()
                .referenceTime(DateUtil.parseNormalDateTimeString("2000-01-01T00:00:00.000Z"))
                .timeZone(UserTimeZone.utc())
                .build();
        return new ExpressionPredicateFactory().filterAndSortStream(
                stream,
                userInput,
                new SingleFieldProvider(QueryField.createUiText("test")),
                DATE_VALUE_FUNCTION_FACTORIES,
                dateTimeSettings,
                Optional.of(Comparator.naturalOrder()));
    }

    private void doComparatorTest(final String userInput,
                                  final List<String> expectedOrderedValues) {

        LOGGER.info("Testing input [{}]", userInput);

        final Comparator<String> comparator = StringPredicateFactory.createMatchComparator(userInput);
        final List<String> actualOrderedValues = expectedOrderedValues.stream()
                .sorted(comparator)
                .collect(Collectors.toList());

        assertThat(actualOrderedValues)
                .isEqualTo(expectedOrderedValues);
    }

    private DynamicTest makeStringMatchTest(final String testName,
                                            final String userInput,
                                            final List<String> expectedMatches,
                                            final List<String> expectedNonMatches) {
        return DynamicTest.dynamicTest(testName, () ->
                doStringMatchTest(userInput, expectedMatches, expectedNonMatches));
    }

    private DynamicTest makeComparatorTest(final String testName,
                                           final String userInput,
                                           final List<String> expectedOrderedValues) {
        return DynamicTest.dynamicTest(testName, () ->
                doComparatorTest(userInput, expectedOrderedValues));
    }

    // A quick filter compares a field of text as text, so what looks like a date or a number is put in the order of
    // text, and a value that isn't one isn't a mistake
    @Test
    void quickFilterOrdersTextAsText() {
        final QueryField name = QueryField.createUiText("name");
        final FieldProvider fields = new FieldProviderImpl(List.of(name), List.of(name));
        final ValueFunctionFactoriesImpl<String> values = new ValueFunctionFactoriesImpl<String>()
                .putText("name", text -> text);
        final List<String> texts = List.of("red", "2023-12-31", "2024-06-01", "10", "9");
        final ExpressionPredicateFactory factory = new ExpressionPredicateFactory();

        final Map<String, List<String>> expected = new LinkedHashMap<>();
        expected.put(">2024-01-01", List.of("red", "2024-06-01", "9"));
        expected.put("<5", List.of("2023-12-31", "2024-06-01", "10"));
        expected.put("name:>=9", List.of("red", "9"));
        expected.forEach((filter, matches) -> {
            final Predicate<String> predicate = factory.create(
                    filter, fields, values, DateTimeSettings.builder().build());
            assertThat(texts.stream().filter(predicate).toList())
                    .describedAs(filter)
                    .isEqualTo(matches);
        });
    }

    // A field of several values, as the tags of a document, matches a term where any one of them does, so equals,
    // starts with and ends with look at each, and contains doesn't find text across two of them
    @Test
    void severalValuesMatchWhereAnyDoes() {
        final QueryField name = QueryField.createUiText("name");
        final QueryField tag = QueryField.createUiText("tag");
        final FieldProvider fields = new FieldProviderImpl(List.of(name), List.of(name, tag));
        final ValueFunctionFactoriesImpl<List<String>> values = new ValueFunctionFactoriesImpl<List<String>>()
                .putText("name", tags -> "doc")
                .putTexts("tag", tags -> tags);
        final ExpressionPredicateFactory factory = new ExpressionPredicateFactory();
        final List<String> two = List.of("foo", "bar");
        final List<String> none = List.of();

        final Map<String, List<Boolean>> expected = new LinkedHashMap<>();
        expected.put("tag:=foo", List.of(true, false));
        expected.put("tag:=bar", List.of(true, false));
        expected.put("tag:^ba", List.of(true, false));
        expected.put("tag:$oo", List.of(true, false));
        expected.put("tag:\"o b\"", List.of(false, false));
        expected.put("tag:=FOO", List.of(true, false));
        expected.put("tag:!=foo", List.of(false, true));
        expected.put("tag:=foo tag:=bar", List.of(true, false));
        expected.forEach((filter, matches) -> {
            final Predicate<List<String>> predicate = factory.create(
                    filter, fields, values, DateTimeSettings.builder().build());
            assertThat(List.of(predicate.test(two), predicate.test(none)))
                    .describedAs(filter)
                    .isEqualTo(matches);
        });
    }

    @Test
    void textInMatchesEveryValueHowEverTheyAreSeparated() {
        // StroomQL holds 'in (a, b)' as 'a, b'; other forms come from elsewhere.
        for (final String values : List.of("a, b", "a,b", "a b", " a ,, b ")) {
            final ExpressionOperator expression = ExpressionOperator.builder()
                    .addTerm(ExpressionTerm.builder()
                            .field("test")
                            .condition(ExpressionTerm.Condition.IN)
                            .value(values)
                            .build())
                    .build();
            final Predicate<String> predicate = new ExpressionPredicateFactory()
                    .createOptional(expression, TEXT_VALUE_FUNCTION_FACTORIES, DateTimeSettings.builder().build())
                    .orElseThrow();

            assertThat(predicate).as(values).accepts("a", "b").rejects("c", "a,", "a, b", "");
        }
    }

    // Values are compared in milliseconds, so a term with a part of one is refused rather than cut.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GREATER_THAN|1500us",
            "EQUALS|1500us",
            "BETWEEN|1ms,1500us",
            "IN|1ms,1500us"})
    void durationTermWithAPartOfAMillisecond(final Condition condition, final String value) {
        assertThatThrownBy(() -> durationTerm(condition, value))
                .hasMessageContaining("has a part of a millisecond");
    }

    @Test
    void dateTermWithAPartOfAMillisecond() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm("test", Condition.GREATER_THAN, "2024-01-01T00:00:00.000000500Z")
                .build();
        assertThatThrownBy(() -> new ExpressionPredicateFactory()
                .createOptional(expression, DATE_VALUE_FUNCTION_FACTORIES, DateTimeSettings.builder().build()))
                .hasMessageContaining("It has a part of a millisecond, which can't be compared");
    }

    @Test
    void badDateTermNamesItsField() {
        for (final String value : List.of("now()-99999999999999999999d", "yesterday",
                "now()+9223372036854775807w")) {
            final ExpressionOperator expression = ExpressionOperator.builder()
                    .addTerm(ExpressionTerm.builder()
                            .field("test")
                            .condition(ExpressionTerm.Condition.GREATER_THAN)
                            .value(value)
                            .build())
                    .build();

            assertThatThrownBy(() -> new ExpressionPredicateFactory()
                    .createOptional(expression, DATE_VALUE_FUNCTION_FACTORIES, DateTimeSettings.builder().build()))
                    .as(value)
                    .hasMessageStartingWith("Unable to parse a date/time from value for field \"test\" but was given "
                                            + "string \"" + value + "\": ");
        }
    }

    @Test
    void textInMatchesValuesWithSlashes() {
        final ExpressionOperator expression = ExpressionOperator.builder()
                .addTerm(ExpressionTerm.builder()
                        .field("test")
                        .condition(ExpressionTerm.Condition.IN)
                        .value("http://a.com, http://b.com")
                        .build())
                .build();
        final Predicate<String> predicate = new ExpressionPredicateFactory()
                .createOptional(expression, TEXT_VALUE_FUNCTION_FACTORIES, DateTimeSettings.builder().build())
                .orElseThrow();

        assertThat(predicate).accepts("http://a.com", "http://b.com").rejects("http://c.com");
    }

//    public static void main(String[] args) {
//
//        List<String> classNames;
//        try (ScanResult result = new ClassGraph()
//                .enableClasspath()
//                .enableNonSystemModules()
//                .acceptPackages("stroom")
//                .enableClassInfo()
//                .ignoreClassVisibility()
//                .scan()) {
//
//            classNames = result.getAllClasses().stream()
//                    .map(ClassInfo::getName)
//                    .collect(Collectors.toList());
//        }
//
//        final Scanner scanner = new Scanner(System.in);
//        do {
//            System.out.println("Enter your search term:");
//            final String userInput = scanner.nextLine();
//            final Predicate<String> fuzzyMatchPredicate = StringPredicateFactory.createFuzzyMatchPredicate(userInput);
//            final Comparator<String> comparator = StringPredicateFactory.createMatchComparator(userInput);
//
//            final List<String> fullList = classNames.stream()
//                    .filter(fuzzyMatchPredicate)
//                    .sorted(comparator)
//                    .collect(Collectors.toList());
//
//            final String outputStr = fullList.stream()
//                    .limit(20)
//                    .collect(Collectors.joining("\n"));
//
//            System.out.println("Results [" + fullList.size() + "]:\n" + outputStr);
//        } while (scanner.hasNext());
//    }


    @Test
    void conditionIsWorkedOutForEachRow() {
        final Column c = Column.builder().id("c").name("c").build();
        final Column d = Column.builder().id("d").name("d").format(Format.NUMBER).build();
        final Predicate<Values> predicate = new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder()
                                .expression("lowerCase(c) = 'a' and d > 1")
                                .fields(List.of("c", "d"))
                                .build())
                        .build(),
                RowUtil.createColumnNameValExtractor(List.of(c, d)),
                DateTimeSettings.builder().build()).orElseThrow();

        assertThat(predicate.test(Values.of(ValString.create("A"), ValLong.create(2)))).isTrue();
        assertThat(predicate.test(Values.of(ValString.create("B"), ValLong.create(2)))).isFalse();
        assertThat(predicate.test(Values.of(ValString.create("A"), ValLong.create(1)))).isFalse();
        // A condition that is null for a row doesn't match it.
        assertThat(predicate.test(Values.of(ValNull.INSTANCE, ValLong.create(2)))).isFalse();
    }

    // Not written in a condition is worked out by the rules of the expressions of StroomQL, as filter works it out,
    // and not as the opposite of a condition that isn't true.
    @Test
    void notInAConditionDoesNotMatchANull() {
        final Column c = Column.builder().id("c").name("c").build();
        final Predicate<Values> predicate = new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder()
                                .expression("not lowerCase(c) = 'a'")
                                .fields(List.of("c"))
                                .build())
                        .build(),
                RowUtil.createColumnNameValExtractor(List.of(c)),
                DateTimeSettings.builder().build()).orElseThrow();

        assertThat(predicate.test(Values.of(ValString.create("B")))).isTrue();
        assertThat(predicate.test(Values.of(ValString.create("A")))).isFalse();
    }

    @Test
    void notOperatorOverAConditionIsItsOpposite() {
        final Column c = Column.builder().id("c").name("c").build();
        final Predicate<Values> predicate = new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .op(Op.NOT)
                        .addItem(ExpressionCondition.builder()
                                .expression("lowerCase(c) = 'a'")
                                .fields(List.of("c"))
                                .build())
                        .build(),
                RowUtil.createColumnNameValExtractor(List.of(c)),
                DateTimeSettings.builder().build()).orElseThrow();

        assertThat(predicate.test(Values.of(ValString.create("B")))).isTrue();
        assertThat(predicate.test(Values.of(ValString.create("A")))).isFalse();
    }

    @Test
    void conditionOfAFieldThatIsNotThereIsRefused() {
        final Column c = Column.builder().id("c").name("c").build();
        assertThatThrownBy(() -> new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder()
                                .expression("lowerCase(other) = 'a'")
                                .fields(List.of("other"))
                                .build())
                        .build(),
                RowUtil.createColumnNameValExtractor(List.of(c)),
                DateTimeSettings.builder().build()))
                .hasMessageContaining("Field not found: other");
    }

    @Test
    void conditionWithAnAggregateIsRefused() {
        final Column c = Column.builder().id("c").name("c").build();
        assertThatThrownBy(() -> new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder().expression("count() > 1").build())
                        .build(),
                RowUtil.createColumnNameValExtractor(List.of(c)),
                DateTimeSettings.builder().build()))
                .hasMessageContaining("so it can't have an aggregate");
    }

    @Test
    void literalIsMatchedByItsValues() {
        final Column column = Column.builder().id("c").name("c").format(Format.TEXT).build();
        final Predicate<Values> predicate = new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .addTerm(ExpressionTerm.builder()
                                .field("c")
                                .condition(Condition.EQUALS)
                                .literal("'it\\'s'")
                                .build())
                        .build(),
                RowUtil.createColumnNameValExtractor(List.of(column)),
                DateTimeSettings.builder().build()).orElseThrow();

        assertThat(predicate.test(Values.of(ValString.create("it's")))).isTrue();
        assertThat(predicate.test(Values.of(ValString.create("its")))).isFalse();
    }

    @Test
    void conditionReadsAnAddressAsItsText() {
        final ValueFunctionFactory<String> ip = new ValueFunctionFactory<>() {
            @Override
            public Function<String, Boolean> createNullCheck() {
                return text -> text == null;
            }

            @Override
            public Function<String, String> createStringExtractor() {
                return text -> text;
            }

            @Override
            public Function<String, Long> createDateExtractor() {
                return text -> null;
            }

            @Override
            public Function<String, Double> createNumberExtractor() {
                return text -> 167772161D;
            }

            @Override
            public FieldType getFieldType() {
                return FieldType.IPV4_ADDRESS;
            }
        };
        final Predicate<String> predicate = new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder()
                                .expression("substring(SrcIp, 0, 3) = '10.'")
                                .fields(List.of("SrcIp"))
                                .build())
                        .build(),
                (ValueFunctionFactories<String>) fieldName -> ip,
                DateTimeSettings.builder().build()).orElseThrow();

        assertThat(predicate.test("10.0.0.1")).isTrue();
        assertThat(predicate.test("11.0.0.1")).isFalse();
    }

    @Test
    void conditionHasBooleanTextThatCanNotBeReadAsNull() {
        final ValueFunctionFactory<String> flag = new ValueFunctionFactory<>() {
            @Override
            public Function<String, Boolean> createNullCheck() {
                return text -> text == null;
            }

            @Override
            public Function<String, String> createStringExtractor() {
                return text -> text;
            }

            @Override
            public Function<String, Long> createDateExtractor() {
                return text -> null;
            }

            @Override
            public Function<String, Double> createNumberExtractor() {
                return text -> null;
            }

            @Override
            public FieldType getFieldType() {
                return FieldType.BOOLEAN;
            }
        };
        final Predicate<String> predicate = new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder()
                                .expression("Flag is null")
                                .fields(List.of("Flag"))
                                .build())
                        .build(),
                (ValueFunctionFactories<String>) fieldName -> flag,
                DateTimeSettings.builder().build()).orElseThrow();

        assertThat(predicate.test("yes")).isTrue();
        assertThat(predicate.test("false")).isFalse();
    }

    @Test
    void conditionReadsAFieldWithNoTypeAsText() {
        final ValueFunctionFactory<String> untyped = new ValueFunctionFactory<>() {
            @Override
            public Function<String, Boolean> createNullCheck() {
                return text -> text == null;
            }

            @Override
            public Function<String, String> createStringExtractor() {
                return text -> text;
            }

            @Override
            public Function<String, Long> createDateExtractor() {
                return text -> null;
            }

            @Override
            public Function<String, Double> createNumberExtractor() {
                return text -> null;
            }

            @Override
            public FieldType getFieldType() {
                return null;
            }
        };
        final Predicate<String> predicate = new ExpressionPredicateFactory(null).createOptional(
                ExpressionOperator.builder()
                        .addItem(ExpressionCondition.builder()
                                .expression("lowerCase(Name) = 'a'")
                                .fields(List.of("Name"))
                                .build())
                        .build(),
                (ValueFunctionFactories<String>) fieldName -> untyped,
                DateTimeSettings.builder().build()).orElseThrow();

        assertThat(predicate.test("A")).isTrue();
        assertThat(predicate.test("B")).isFalse();
    }

    /// Runs the table of cases of data sources, `sources.md`, against the rows that Stroom works out a condition for
    /// itself, as for `filter` and the sources that test each row, which must find just the rows of each case.
    ///
    /// Each case finds just its rows.
    ///
    /// @return A test for each case.
    // A term with a literal is worked out by the rules of expressions, so = is exact, and a term without one keeps
    // its old meaning, so ignores case.
    @Test
    void aTypedTermIsExactAndAnUntypedOneKeepsItsMeaning() {
        final List<Values> rows = List.of(row("apple", 1L), row("Apple", 2L));

        assertThat(typedRows(typed(NAME, Condition.EQUALS, "'apple'"), rows)).containsExactly(1L);
        assertThat(typedRows(ExpressionTerm.builder().field(NAME).condition(Condition.EQUALS).value("apple").build(),
                rows)).containsExactly(1L, 2L);
    }

    // A comparison with no value is null, and so is not of it, so neither keeps the row.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "!=   | 5      | 2",
            ">    | 5      | ''",
            "<=   | 5      | 2",
            "in   | (5, 7) | ''"})
    void aNullKeepsNoRowEvenUnderNot(final String operator, final String literal, final String expected) {
        final Condition condition = switch (operator) {
            case "!=" -> Condition.NOT_EQUALS;
            case ">" -> Condition.GREATER_THAN;
            case "<=" -> Condition.LESS_THAN_OR_EQUAL_TO;
            default -> Condition.IN;
        };
        final List<Values> rows = List.of(row("a", null), row("b", 2L));
        final ExpressionTerm term = typed(COUNT_FIELD, condition, literal);

        final List<Long> found = typedRows(term, rows);
        final List<Long> foundUnderNot = typedRows(not(term), rows);

        assertThat(found).containsExactlyElementsOf(expected.isEmpty()
                ? List.of()
                : List.of(Long.valueOf(expected)));
        // The row with no count is found by neither.
        assertThat(found).doesNotContainNull();
        assertThat(foundUnderNot).doesNotContainNull();
    }

    // Null and false is false, and null or true is true, as in SQL.
    @Test
    void nullsInAndAndOr() {
        final List<Values> rows = List.of(row("a", null));
        final ExpressionTerm isNull = typed(COUNT_FIELD, Condition.EQUALS, "5");
        final ExpressionTerm isTrue = typed(NAME, Condition.EQUALS, "'a'");
        final ExpressionTerm isFalse = typed(NAME, Condition.EQUALS, "'b'");

        assertThat(typedRows(or(isNull, isTrue), rows)).hasSize(1);
        assertThat(typedRows(not(and(isNull, isFalse)), rows)).hasSize(1);
        assertThat(typedRows(not(or(isNull, isFalse)), rows)).isEmpty();
    }

    // A value of another kind than the literal's, as text that came where a count was declared, is an error for the
    // row: it keeps no row, under not too, even where another part decides the result, and is reported.
    @Test
    void anErrorKeepsNoRowAndIsReported() {
        final Values bad = Values.of(ValString.create("x"), ValString.create("five"));
        final List<String> errors = new ArrayList<>();
        final ExpressionTerm compare = typed(COUNT_FIELD, Condition.EQUALS, "5");
        final ExpressionTerm isTrue = typed(NAME, Condition.EQUALS, "'x'");
        final ExpressionTerm isFalse = typed(NAME, Condition.EQUALS, "'y'");

        for (final ExpressionItem item : List.of(compare, not(compare), or(isTrue, compare), and(isFalse, compare))) {
            final Predicate<Values> predicate = new ExpressionPredicateFactory()
                    .createOptional(operator(item), typedFactories(), DateTimeSettings.builder().build(),
                            errors::add)
                    .orElseThrow();
            assertThat(predicate.test(bad)).as("%s", item).isFalse();
        }
        assertThat(errors).hasSize(4);
        assertThat(errors.getFirst()).contains("text");
    }

    // An untyped term can't be null or an error, so the tree is as it was.
    @Test
    void anUntypedTreeReportsNoError() {
        final List<String> errors = new ArrayList<>();
        final Predicate<Values> predicate = new ExpressionPredicateFactory()
                .createOptional(operator(ExpressionTerm.builder()
                                .field(COUNT_FIELD)
                                .condition(Condition.NOT_EQUALS)
                                .value("5")
                                .build()),
                        typedFactories(), DateTimeSettings.builder().build(), errors::add)
                .orElseThrow();

        assertThat(predicate.test(row("a", null))).isTrue();
        assertThat(errors).isEmpty();
    }

    // Once an or is decided, an untyped part, which can't be an error, isn't worked out, as before; a typed part
    // still is, so that its error is reported.
    @Test
    void aDecidedTreeWorksOutOnlyWhatCanBeAnError() {
        final List<String> errors = new ArrayList<>();
        final ExpressionTerm nameIsA = ExpressionTerm.builder()
                .field(NAME)
                .condition(Condition.EQUALS)
                .value("a")
                .build();
        final ExpressionTerm countIsFive = ExpressionTerm.builder()
                .field(COUNT_FIELD)
                .condition(Condition.EQUALS)
                .value("5")
                .build();
        final Predicate<Values> untyped = new ExpressionPredicateFactory()
                .createOptional(ExpressionOperator.builder().op(Op.OR).addTerm(nameIsA).addTerm(countIsFive).build(),
                        typedFactories(), DateTimeSettings.builder().build(), errors::add)
                .orElseThrow();
        final Predicate<Values> withTyped = new ExpressionPredicateFactory()
                .createOptional(ExpressionOperator.builder()
                                .op(Op.OR)
                                .addTerm(nameIsA)
                                .addTerm(typed(COUNT_FIELD, Condition.EQUALS, "'5'"))
                                .build(),
                        typedFactories(), DateTimeSettings.builder().build(), errors::add)
                .orElseThrow();
        final List<Integer> read = new ArrayList<>();
        final Values row = new Values() {
            @Override
            public Val getValue(final int index) {
                read.add(index);
                return index == 0
                        ? ValString.create("a")
                        : ValLong.create(5);
            }

            @Override
            public int size() {
                return 2;
            }

            @Override
            public Val[] toArray() {
                return new Val[]{getValue(0), getValue(1)};
            }
        };

        assertThat(untyped.test(row)).isTrue();
        assertThat(read).containsOnly(0);
        assertThat(errors).isEmpty();

        assertThat(withTyped.test(row)).isFalse();
        assertThat(read).contains(1);
        assertThat(errors).hasSize(1);
    }

    // A typed term is written as StroomQL, so its field must have a name that StroomQL can write.
    @Test
    void aTypedTermOfANameThatCantBeWrittenIsRefused() {
        final ExpressionTerm term = typed("a}b", Condition.EQUALS, "1");

        assertThatThrownBy(() -> new ExpressionPredicateFactory()
                .createOptional(operator(term), name -> typedFactories().get(COUNT_FIELD),
                        DateTimeSettings.builder().build()))
                .hasMessageContaining("can't be written");
    }

    private static Values row(final String name, final Long count) {
        return Values.of(ValString.create(name), count == null
                ? ValNull.INSTANCE
                : ValLong.create(count));
    }

    private static ExpressionTerm typed(final String field, final Condition condition, final String literal) {
        return ExpressionTerm.builder().field(field).condition(condition).literal(literal).build();
    }

    private static ExpressionOperator not(final ExpressionItem item) {
        return ExpressionOperator.builder().op(Op.NOT).addItem(item).build();
    }

    private static ExpressionOperator and(final ExpressionItem... items) {
        return ExpressionOperator.builder().op(Op.AND).add(List.of(items)).build();
    }

    private static ExpressionOperator or(final ExpressionItem... items) {
        return ExpressionOperator.builder().op(Op.OR).add(List.of(items)).build();
    }

    private static ExpressionOperator operator(final ExpressionItem item) {
        return item instanceof final ExpressionOperator operator
                ? operator
                : ExpressionOperator.builder().addItem(item).build();
    }

    // The counts of the rows that a tree keeps, with a row of no count as null.
    private static List<Long> typedRows(final ExpressionItem item, final List<Values> rows) {
        final Predicate<Values> predicate = new ExpressionPredicateFactory()
                .createOptional(operator(item), typedFactories(), DateTimeSettings.builder().build(),
                        message -> {
                        })
                .orElseThrow();
        final List<Long> found = new ArrayList<>();
        for (final Values row : rows) {
            if (predicate.test(row)) {
                final Val count = row.getValue(1);
                found.add(count.type().isValue()
                        ? count.toLong()
                        : null);
            }
        }
        return found;
    }

    private static Column numberColumn(final String name) {
        return Column.builder().name(name).format(Format.NUMBER).build();
    }

    private static ValueFunctionFactories<Values> typedFactories() {
        return fieldName -> switch (fieldName) {
            case NAME -> new ValuesFunctionFactory(Column.builder().name(NAME).format(Format.TEXT).build(), 0);
            case COUNT_FIELD -> new ValuesFunctionFactory(numberColumn(COUNT_FIELD), 1);
            default -> null;
        };
    }

    @TestFactory
    Stream<DynamicTest> sourceCases() {
        final List<SourceRow> rows = SourceCases.rows();
        return SourceCases.cases()
                .stream()
                .map(sourceCase -> DynamicTest.dynamicTest(sourceCase.name(), () -> testCase(sourceCase, rows)));
    }

    private static void testCase(final SourceCase sourceCase, final List<SourceRow> rows) {
        Assumptions.assumeThat(sourceCase.isDue()).as("Holds from stage %s", sourceCase.c().stage()).isTrue();
        final Predicate<Values> predicate = new ExpressionPredicateFactory()
                .createOptional(sourceCase.expression(), valueFunctionFactories(), SourceCases.dateTimeSettings())
                .orElse(values -> true);
        SourceCases.assertFindsExactly(sourceCase,
                SourceCases.matching(rows, row -> predicate.test(values(row))));
    }

    private static Values values(final SourceRow row) {
        return Values.of(SourceCases.FIELDS.stream()
                .map(field -> row.get(field.getFldName()))
                .toArray(Val[]::new));
    }

    // The values of each field, as a table's columns are formatted by the type of their field.
    private static ValueFunctionFactories<Values> valueFunctionFactories() {
        return fieldName -> {
            for (int i = 0; i < SourceCases.FIELDS.size(); i++) {
                final QueryField field = SourceCases.FIELDS.get(i);
                if (field.getFldName().equals(fieldName)) {
                    final Format format = switch (field.getFldType()) {
                        case LONG, DOUBLE -> Format.NUMBER;
                        case DATE -> Format.DATE_TIME;
                        default -> Format.TEXT;
                    };
                    return new ValuesFunctionFactory(Column.builder().name(fieldName).format(format).build(), i);
                }
            }
            throw new IllegalArgumentException("No field " + fieldName);
        };
    }
}
