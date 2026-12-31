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

package stroom.query.language.functions;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.api.token.TokenException;
import stroom.query.language.functions.ref.StoredValues;
import stroom.query.language.functions.ref.ValueReferenceIndex;
import stroom.query.language.types.TextReader;
import stroom.query.language.types.ZoneReader;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.text.ParseException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Gives every argument of the functions of dates, durations and periods every kind of value, in every way that it can
/// be given, and checks that they all follow the same rules.
class TestDateFunctionInputs {

    private static final String DATE_TEXT = "2024-07-03T09:00:00Z";
    private static final String DATE = "datetime('" + DATE_TEXT + "')";
    private static final String LATER_DATE = "datetime('2024-08-05T10:00:00Z')";
    private static final String NO_VALUE = "null";
    private static final String ERROR = "error";

    private static final ExpressionContext LONDON = createContext("Europe/London");
    private static final ExpressionContext UNKNOWN_ZONE = createContext("Mars/Base");

    private static final List<Input> DATES = List.of(
            literal(DATE, ValDateTime.create(Instant.parse(DATE_TEXT).toEpochMilli())),
            text(DATE_TEXT),
            text("2024-07-03T09:00:00"),
            text("2024-07-03"),
            text("2024-07-03T09:00:00.123+02:00"),
            text(" 2024-07-03T09:00:00Z "));
    // Text that is read in UTC, or in a time zone that a function is given.
    private static final List<Input> NO_OFFSET = List.of(DATES.get(2), DATES.get(3));
    private static final List<Input> NUMBERS = List.of(
            literal("1719997200000", ValLong.create(1719997200000L)),
            literal("2", ValLong.create(2)),
            literal("1.5", ValDouble.create(1.5)),
            text("1719997200000"),
            text("2"),
            text(" 2 "),
            text("1.5"),
            text("1E3"),
            text("-5"));
    private static final List<Input> DURATIONS = List.of(
            literal("2h", ValDuration.create(7_200_000)),
            text("2h"),
            text("PT2H"),
            text("1h30m"),
            text(" 2h "),
            text("2 h"),
            text("1.5h"),
            text("-2h"),
            text("-1.5h"));
    private static final List<Input> PERIODS = List.of(
            literal("P1D", ValPeriod.create(0, 0, 1)),
            literal("P1M", ValPeriod.create(0, 1, 0)),
            text("1d"),
            text("1 d"),
            text("P1D"),
            text("P1M"),
            text("1 M"),
            text("P1M"),
            text("P1Y"));
    private static final List<Input> NULLS = List.of(
            literal("null()", ValNull.INSTANCE),
            text(""),
            text(" "));
    private static final List<Input> ERRORS = List.of(
            literal("true()", ValBoolean.TRUE),
            text("true"),
            text("soon"),
            text("P1M 2h"),
            text("NaN"),
            text("Infinity"),
            field("NaN", ValDouble.create(Double.NaN)),
            field("infinity", ValDouble.create(Double.POSITIVE_INFINITY)),
            field("NaN float", ValFloat.create(Float.NaN)),
            field("huge number", ValDouble.create(1e300)));
    private static final List<Input> TOO_LARGE = List.of(
            text("99999999999999999999"),
            text("-99999999999999999999"),
            text("+99999999999999999999"),
            text(" 99999999999999999999 "),
            text("1e30"),
            text("+999999999-01-01T00:00:00Z"),
            text("+999999999-01-01T00:00:00"),
            text("+999999999-01-01"),
            text("-999999999-01-01"));
    private static final List<Input> NAMES = List.of(
            text("Europe/London"),
            text("UTC"),
            text(" UTC "),
            text("+02"),
            text("BST"),
            text("Mars/Base"),
            text("year"),
            text("Year"),
            text("day"),
            text("s"),
            text("HH"));
    private static final Input ERROR_FIELD = field("error", ValErr.create("bad"));
    private static final List<Input> ALL = Stream.of(DATES, NUMBERS, DURATIONS, PERIODS, NULLS, ERRORS, NAMES)
            .flatMap(List::stream)
            .toList();

    private static final List<Argument> DATE_ARGUMENTS = Stream.concat(
                    Stream.of("getYear", "getQuarter", "getMonth", "getDayOfMonth", "getDayOfWeek", "getDayOfYear",
                                    "getWeekOfYear", "getWeekBasedYear", "getHour", "getMinute", "getSecond",
                                    "getMillisecond", "timeOfDay", "formatDate")
                            .map(name -> name + "({})"),
                    Stream.of("formatDate({}, 'yyyy HH')",
                            "formatDate({}, 'yyyy HH', 'Europe/London')",
                            "formatDate({}, \"yyyy HH'Z'\")",
                            "datePart({}, 'year')",
                            "dateDiff('day', {}, " + LATER_DATE + ")",
                            "dateDiff('hour', " + LATER_DATE + ", {})",
                            "periodBetween({}, " + LATER_DATE + ")",
                            "periodBetween(" + LATER_DATE + ", {})",
                            "toEpoch({}, 's')"))
            .map(Argument::new)
            .toList();
    // These gave a null for text that is not a date, but now don't read text, as the others don't.
    private static final List<Argument> OLDER_DATE_ARGUMENTS = Stream.concat(
                    Stream.of("isWeekend", "floorDay", "floorHour", "floorMinute", "floorSecond", "floorWeek",
                                    "floorMonth", "floorYear", "ceilingDay", "ceilingHour", "ceilingMinute",
                                    "ceilingSecond", "ceilingWeek", "ceilingMonth", "ceilingYear", "roundDay",
                                    "roundHour", "roundMinute", "roundSecond", "roundWeek", "roundMonth", "roundYear")
                            .map(name -> name + "({})"),
                    Stream.of("floorTime({}, 1h)",
                            "ceilingTime({}, P1M)",
                            "roundTime({}, 1d)"))
            .map(Argument::new)
            .toList();
    // This reads text, which must be in the pattern if there is one, and not numbers.
    private static final List<Argument> PARSE_DATE_ARGUMENTS =
            Stream.of("parseDate({})", "parseDate({}, 'yyyy-MM-dd')")
                    .map(Argument::new)
                    .toList();
    // These round a date or a duration.
    private static final List<Argument> DATE_OR_DURATION_ARGUMENTS =
            Stream.of("floor({}, 1d)", "ceiling({}, P1M)", "round({}, 1h)")
                    .map(Argument::new)
                    .toList();
    private static final List<Argument> OTHER_ARGUMENTS = Stream.of(
                    "ago({})",
                    "parsePeriod({})",
                    "formatPeriod({})",
                    "date({}, 7, 1)",
                    "date(2024, {}, 1)",
                    "duration({})",
                    "duration(1, {}, 0)",
                    "period({}, 0, 0)",
                    "period(0, 0, {})",
                    "fromEpoch({}, 'ms')",
                    // Units.
                    "datePart(" + DATE + ", {})",
                    "dateDiff({}, " + DATE + ", " + LATER_DATE + ")",
                    "dateTimeDiff({}, " + DATE + ", " + LATER_DATE + ")",
                    "fromEpoch(1, {})",
                    "toEpoch(" + DATE + ", {})")
            .map(Argument::new)
            .toList();
    // Time zones, which are read by where they come from: one that is written is in one of three forms, and one
    // from a field is data, which is read more widely.
    private static final List<Argument> ZONE_ARGUMENTS = Stream.of(
                    "getYear(" + DATE + ", {})",
                    "timeOfDay(" + DATE + ", {})",
                    "datePart(" + DATE + ", 'hour', {})",
                    "dateDiff('day', " + DATE + ", " + LATER_DATE + ", {})",
                    "periodBetween(" + DATE + ", " + LATER_DATE + ", {})",
                    "dateTimeDiff('day', " + DATE + ", " + LATER_DATE + ", {})",
                    "floor(" + DATE + ", P1D, null(), {})",
                    "floor(" + DATE + ", P1D, {})",
                    "formatDate(" + DATE + ", 'HH', {})",
                    "parseDate('2024-07-03 09', 'yyyy-MM-dd HH', {})")
            .map(Argument::new)
            .toList();
    // These round a number.
    private static final List<Argument> NUMBER_ARGUMENTS = Stream.of(
                    "floor({})", "ceiling({})", "round({})", "floor({}, 2)", "ceiling({}, 1)", "round({}, 1)")
            .map(Argument::new)
            .toList();
    // These can't be a field.
    private static final List<Argument> CONSTANT_ARGUMENTS = Stream.of(
                    "floor(" + DATE + ", {})",
                    "floor(100m, {})",
                    "floorTime(" + DATE + ", {})",
                    "ceilingTime(" + DATE + ", {})",
                    "roundTime(" + DATE + ", {})",
                    "floor(" + DATE + ", 1d, {})",
                    "floor(" + DATE + ", P1M, {}, 'America/New_York')",
                    "ceilingTime(" + DATE + ", 1h, {})")
            .map(Argument::new)
            .toList();
    // These give an error in every row for a mistake in a constant, as they always have.
    private static final List<Argument> DURATION_ARGUMENTS = Stream.of(
                    "formatDuration({})",
                    "formatDuration({}, 'd.hh:mm:ss')",
                    "formatISODuration({})")
            .map(Argument::new)
            .toList();
    // These read text, which must be in the pattern if there is one.
    private static final List<Argument> PATTERN_ARGUMENTS = Stream.of(
                    "parseDuration({})",
                    "parseDuration({}, 'h:mm')",
                    "parseDuration({}, 's')")
            .map(Argument::new)
            .toList();
    // These must be text, or don't treat fields and constants the same.
    private static final List<Argument> VARIED_ARGUMENTS = Stream.of(
                    "formatDate(" + DATE + ", {})",
                    "parseDate('2024', {})",
                    "parseISODuration({})",
                    "parseDuration('1:30', {})")
            .map(Argument::new)
            .toList();
    // There is no origin if it is written as null(), but a named one could be a query parameter with no value.
    private static final Input WRITTEN_NULL = NULLS.getFirst();

    static Stream<Argument> allArguments() {
        return Stream.of(DATE_ARGUMENTS, OLDER_DATE_ARGUMENTS, PARSE_DATE_ARGUMENTS, DATE_OR_DURATION_ARGUMENTS,
                        OTHER_ARGUMENTS, DURATION_ARGUMENTS, PATTERN_ARGUMENTS, CONSTANT_ARGUMENTS, VARIED_ARGUMENTS,
                        NUMBER_ARGUMENTS, ZONE_ARGUMENTS)
                .flatMap(List::stream);
    }

    static Stream<Argument> numberArguments() {
        return NUMBER_ARGUMENTS.stream();
    }

    static Stream<Argument> dateArguments() {
        return Stream.of(DATE_ARGUMENTS, OLDER_DATE_ARGUMENTS).flatMap(List::stream);
    }

    static Stream<Argument> durationArguments() {
        return DURATION_ARGUMENTS.stream();
    }

    static Stream<Argument> dateOrDurationArguments() {
        return DATE_OR_DURATION_ARGUMENTS.stream();
    }

    static Stream<Argument> fieldArguments() {
        return Stream.of(DATE_ARGUMENTS, OLDER_DATE_ARGUMENTS, PARSE_DATE_ARGUMENTS, DATE_OR_DURATION_ARGUMENTS,
                        OTHER_ARGUMENTS, DURATION_ARGUMENTS, PATTERN_ARGUMENTS)
                .flatMap(List::stream);
    }

    static Stream<Argument> zoneArguments() {
        return ZONE_ARGUMENTS.stream();
    }

    static Stream<Argument> constantArguments() {
        return CONSTANT_ARGUMENTS.stream();
    }

    static Stream<Argument> argumentsCheckedWhenParsed() {
        return Stream.of(DATE_ARGUMENTS, PARSE_DATE_ARGUMENTS, OTHER_ARGUMENTS, ZONE_ARGUMENTS)
                .flatMap(List::stream);
    }

    // Anything else would not be shown to the query's author as it should be, or would fail the whole search.
    @ParameterizedTest
    @MethodSource("allArguments")
    void mistakesAreReportedProperly(final Argument argument) {
        final List<String> problems = new ArrayList<>();
        for (final Input input : ALL) {
            for (final ExpressionContext context : List.of(LONDON, UNKNOWN_ZONE)) {
                for (final Result result : argument.evalEveryWay(context, input)) {
                    if (result.thrown != null && !result.isReportedWhenParsed()) {
                        problems.add(input + " gives " + result.thrown);
                    }
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("fieldArguments")
    void resultIsTheSameHoweverTheValueIsGiven(final Argument argument) {
        final List<String> problems = new ArrayList<>();
        for (final Input input : ALL) {
            // Text with no offset that is written in the expression is in the time zone of the query, and in a field
            // is data, which is in UTC, unless the function is given a time zone.
            final boolean noOffset = NO_OFFSET.contains(input) && !argument.template.contains("'Europe/London'");
            // The text with UTC's offset can only be compared where there is no pattern that it wouldn't fit.
            final boolean hasPattern = argument.template.contains("'yyyy");
            final List<String> results = (noOffset
                    ? argument.evalConstantEveryWay(LONDON, input)
                    : argument.evalEveryWay(LONDON, input)).stream()
                    .map(Result::getSummary)
                    .distinct()
                    .toList();
            if (results.size() > 1) {
                problems.add(input + " gives " + results);
            }
            if (noOffset && !hasPattern) {
                final String inUtc = argument.evalField(LONDON, text(input.text().contains("T")
                        ? input.text() + "Z"
                        : input.text() + "T00:00:00Z")).getSummary();
                final String field = argument.evalField(LONDON, input).getSummary();
                if (!field.equals(inUtc)) {
                    problems.add(input + " in a field gives " + field + " not " + inUtc);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("constantArguments")
    void resultIsTheSameHoweverTheConstantIsGiven(final Argument argument) {
        final List<String> problems = new ArrayList<>();
        for (final Input input : ALL) {
            final List<String> results = argument.evalConstantEveryWay(LONDON, input).stream()
                    .map(Result::getSummary)
                    .distinct()
                    .toList();
            if (results.size() > 1 && input != WRITTEN_NULL) {
                problems.add(input + " gives " + results);
            }
        }
        assertThat(problems).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("fieldArguments")
    void errorIsKept(final Argument argument) {
        assertThat(argument.evalField(LONDON, ERROR_FIELD).val).isEqualTo(ERROR_FIELD.val);
    }

    @ParameterizedTest
    @MethodSource("zoneArguments")
    void errorOfAZoneIsKept(final Argument argument) {
        assertThat(argument.evalField(LONDON, ERROR_FIELD).val).isEqualTo(ERROR_FIELD.val);
    }

    // A zone that is written, as a constant, a named constant or a query parameter, is `UTC`, an offset as `+01:00`
    // or a place, spelled exactly, and blank text is refused. A zone from a field is data: any id of the tz
    // database, `Z` or an offset in any form, with a blank one giving null.
    @ParameterizedTest
    @MethodSource("zoneArguments")
    void aZoneIsReadByWhereItComesFrom(final Argument argument) {
        final List<String> problems = new ArrayList<>();
        for (final Input input : ALL) {
            if (!isText(input)) {
                continue;
            }
            final String text = input.text();
            final boolean written = ZoneReader.isWritten(text);
            for (final Result result : argument.evalConstantEveryWay(LONDON, input)) {
                final String summary = result.getSummary();
                if (written == (summary.equals(ERROR) || summary.equals(NO_VALUE))) {
                    problems.add(input + " that is written gives " + summary);
                }
            }
            final String expected = text.isBlank()
                    ? NO_VALUE
                    : TextReader.dataZone(text.strip()) == null
                            ? ERROR
                            : null;
            final String field = argument.evalField(LONDON, input).getSummary();
            if (expected == null
                    ? field.equals(ERROR) || field.equals(NO_VALUE)
                    : !field.equals(expected)) {
                problems.add(input + " in a field gives " + field);
            }
        }
        assertThat(problems).isEmpty();
    }

    // A null zone gives null however it is given.
    @ParameterizedTest
    @MethodSource("zoneArguments")
    void aNullZoneGivesNull(final Argument argument) {
        // In the third place of rounding a null that is written is no origin, as it has been, until stage 15.
        if (!argument.template().equals("floor(" + DATE + ", P1D, {})")) {
            assertThat(argument.evalSource(LONDON, WRITTEN_NULL).getSummary()).isEqualTo(NO_VALUE);
        }
        assertThat(argument.evalField(LONDON, WRITTEN_NULL).getSummary()).isEqualTo(NO_VALUE);
    }

    @ParameterizedTest
    @MethodSource("argumentsCheckedWhenParsed")
    void mistakeInAConstantIsReportedWhenParsed(final Argument argument) {
        final List<String> problems = new ArrayList<>();
        for (final Input input : ALL) {
            // A function is not known to be constant when the expression is parsed.
            if (input.source != null && !input.source.endsWith("()")) {
                final Result result = argument.evalSource(LONDON, input);
                if (result.val != null && result.val.type().isError()) {
                    problems.add(input + " gives " + result.val);
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    // Text is only read as a number by a cast, such as toDouble(x).
    @ParameterizedTest
    @MethodSource("numberArguments")
    void onlyANumberIsRounded(final Argument argument) {
        final List<String> problems = new ArrayList<>();
        for (final Input input : NUMBERS) {
            final Val val = argument.evalField(LONDON, input).val;
            if (isText(input)) {
                if (!val.type().isError()) {
                    problems.add(input + " gives " + val + " not an error");
                }
            } else if (input.val instanceof ValLong) {
                // A long keeps its type, and is whole already.
                if (!val.equals(input.val)) {
                    problems.add(input + " gives " + val + " not " + input.val);
                }
            } else if (!(val instanceof ValDouble)) {
                problems.add(input + " gives " + val + " not a double");
            }
        }
        assertThat(problems).isEmpty();
    }

    // Text is only read as a date by a cast, such as toDateTime(x), and a number by a function that says its unit.
    @ParameterizedTest
    @MethodSource("dateArguments")
    void onlyADateIsADate(final Argument argument) {
        assertOnly(argument, DATES.getFirst());
    }

    @ParameterizedTest
    @MethodSource("dateOrDurationArguments")
    void onlyADateOrADurationIsRoundedAsOne(final Argument argument) {
        // A duration can't be rounded to a multiple of months.
        if (argument.template().contains("P1M")) {
            assertOnly(argument, DATES.getFirst());
        } else {
            assertOnly(argument, DATES.getFirst(), DURATIONS.getFirst());
        }
    }

    // Text is only read as a duration by a cast, such as toDuration(x), and a period of days is not a duration.
    @ParameterizedTest
    @MethodSource("durationArguments")
    void onlyADurationIsADuration(final Argument argument) {
        assertOnly(argument, DURATIONS.getFirst());
    }

    // What parses text reads text, and nothing else.
    @ParameterizedTest
    @ValueSource(strings = {"parseDuration({})", "parseISODuration({})"})
    void durationsAreParsedFromText(final String template) {
        final Argument argument = new Argument(template);
        final List<String> problems = new ArrayList<>();
        for (final Input input : ALL) {
            final Val val = argument.evalField(LONDON, input).val;
            if (isText(input)) {
                final Val expected = template.startsWith("parseISO")
                        ? ValDurationUtil.parseISODuration(input.val)
                        : ValDurationUtil.toDuration(input.val);
                if (!val.equals(expected)) {
                    problems.add(input + " gives " + val + " not " + expected);
                }
            } else if (input.val.type().isValue() && !val.type().isError()) {
                problems.add(input + " gives " + val + " not an error");
            }
        }
        assertThat(problems).isEmpty();
    }

    private static boolean isText(final Input input) {
        return input.val instanceof ValString;
    }

    // Each of the values given is taken, and anything else that isn't null, text included, is an error.
    private static void assertOnly(final Argument argument, final Input... taken) {
        final List<String> problems = new ArrayList<>();
        final List<Input> takenInputs = List.of(taken);
        for (final Input input : Stream.concat(ALL.stream(), TOO_LARGE.stream()).toList()) {
            final String actual = argument.evalField(LONDON, input).getSummary();
            final String expected;
            if (takenInputs.contains(input)) {
                expected = argument.evalField(LONDON, field("value", input.val)).getSummary();
                if (expected.equals(ERROR)) {
                    problems.add(input + " is an error");
                }
            } else {
                expected = input.val.type().isNull()
                        ? NO_VALUE
                        : ERROR;
            }
            if (!actual.equals(expected)) {
                problems.add(input + " gives " + actual + " not " + expected);
            }
        }
        assertThat(problems).isEmpty();
    }

    private static ExpressionContext createContext(final String zone) {
        return ExpressionContext.builder()
                .dateTimeSettings(DateTimeSettings.builder()
                        .referenceTime(Instant.parse("2024-07-10T12:00:00Z").toEpochMilli())
                        .timeZone(UserTimeZone.fromId(zone))
                        .build())
                .build();
    }

    private static Input literal(final String source, final Val val) {
        return new Input(source, source, null, val);
    }

    private static Input text(final String text) {
        return new Input("'" + text + "'", "'" + text + "'", text, ValString.create(text));
    }

    private static Input field(final String name, final Val val) {
        return new Input(name, null, null, val);
    }

    private static Result eval(final ExpressionContext context,
                               final String input,
                               final String named,
                               final String param,
                               final Val field) {
        final FieldIndex fieldIndex = new FieldIndex();
        fieldIndex.create("field");
        final Expression expression;
        try {
            final Map<String, Expression> names = named == null
                    ? Map.of()
                    : Map.of("named", new ExpressionParser(new ParamFactory(Map.of()))
                            .parse(context, fieldIndex, named));
            expression = new ExpressionParser(new ParamFactory(names)).parse(context, fieldIndex, input);
        } catch (final ParseException | RuntimeException e) {
            return new Result(null, e);
        }
        try {
            expression.setStaticMappedValues(param == null
                    ? Map.of()
                    : Map.of("param", param));
            final ValueReferenceIndex valueReferenceIndex = new ValueReferenceIndex();
            expression.addValueReferences(valueReferenceIndex);
            final StoredValues storedValues = valueReferenceIndex.createStoredValues();
            final Generator generator = expression.createGenerator();
            generator.set(new Val[]{field}, storedValues);
            return new Result(generator.eval(storedValues, null), null);
        } catch (final RuntimeException e) {
            // Wrapped so that it can't be taken for one from the parser.
            return new Result(null, new IllegalStateException(e));
        }
    }


    // --------------------------------------------------------------------------------


    // A value to give a function. Only text can be a query parameter, and some values can only come from a field.
    private record Input(String name, String source, String text, Val val) {

        @Override
        public String toString() {
            return name;
        }
    }


    // --------------------------------------------------------------------------------


    // An argument of a function, which is where the braces are.
    record Argument(String template) {

        private String with(final String source) {
            return template.replace("{}", source);
        }

        private Result evalField(final ExpressionContext context, final Input input) {
            return eval(context, with("${field}"), null, null, input.val);
        }

        private Result evalSource(final ExpressionContext context, final Input input) {
            return eval(context, with(input.source), null, null, ValNull.INSTANCE);
        }

        private List<Result> evalConstantEveryWay(final ExpressionContext context, final Input input) {
            final List<Result> results = new ArrayList<>();
            if (input.source != null) {
                results.add(evalSource(context, input));
                results.add(eval(context, with("named"), input.source, null, ValNull.INSTANCE));
            }
            if (input.text != null) {
                results.add(eval(context, with("param('param')"), null, input.text, ValNull.INSTANCE));
            }
            return results;
        }

        private List<Result> evalEveryWay(final ExpressionContext context, final Input input) {
            final List<Result> results = evalConstantEveryWay(context, input);
            results.add(evalField(context, input));
            return results;
        }

        @Override
        public String toString() {
            return template;
        }
    }


    // --------------------------------------------------------------------------------


    private record Result(Val val, Exception thrown) {

        private boolean isReportedWhenParsed() {
            return thrown instanceof TokenException;
        }

        // The same for any error, as the wording and when it is reported can differ.
        private String getSummary() {
            if (thrown != null || val.type().isError()) {
                return ERROR;
            }
            return val.type().isNull()
                    ? NO_VALUE
                    : val.type().getName() + " " + val;
        }
    }
}
