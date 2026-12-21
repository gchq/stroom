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

import stroom.query.api.Column;
import stroom.query.api.ColumnFilter;
import stroom.query.api.ColumnValueSelection;
import stroom.query.api.Format;
import stroom.query.api.NumberFormatSettings;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.Values;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class TestRowValueFilter {

    private static final List<Val> VALUES = List.of(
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
            "=1h|1h",
            "=60m|1h",
            "=3600000|1h",
            "=PT1H|1h",
            "=2d1h30m5s|2d1h30m5s",
            // Case matters, which a duration hasn't.
            "==1h|1h",
            "==60m|1h",
            "!==1h|2d1h30m5s;5000;1.5h 30m;-1.5h;P1D;1M;soon;1970-01-01T00:00:00.000Z;null",
            "=2h|1.5h 30m",
            "=24h|P1D",
            ">1h|2d1h30m5s;1.5h 30m;P1D",
            ">=1h|1h;2d1h30m5s;1.5h 30m;P1D",
            "<1h|5000;-1.5h",
            "<=5s|5000;-1.5h",
            "<0|-1.5h",
            // What is not a duration is text.
            "=soon|soon",
            "=so*|soon",
            "=1M|1M",
            // With no match type a duration is equal, and text that isn't one is looked in.
            "1h|1h",
            "500|",
            "5s|5000",
            "oon|soon"})
    void filterOfDurations(final String filter, final String expected) {
        final Column column = Column.builder()
                .id("c")
                .name("c")
                .format(Format.DURATION)
                .columnFilter(new ColumnFilter(filter, true))
                .build();
        assertMatches(RowValueFilter.create(List.of(column), null, new ExpressionPredicateFactory()), expected);
    }

    // A tick is of the text that the column shows, so values that are shown alike are ticked together, and a tick
    // saved before 8.0, of the text of the value with no format, still matches it.
    @Test
    void tickOfEachValueOfADurationColumn() {
        final List<Val> values = Stream.concat(VALUES.stream(), Stream.of(
                        ValString.create("60m"),
                        ValString.create("PT1H"),
                        ValString.create(" soon "),
                        ValString.create("Soon"),
                        ValString.create("*"),
                        ValString.create("so?n"),
                        ValString.create("\\*"),
                        ValString.create("a\\b")))
                .filter(val -> val.toString() != null)
                .toList();
        final Column column = Column.builder().id("c").name("c").format(Format.DURATION).build();
        final java.util.function.Function<Val, String> shown = ColumnConditions.shownText(column, null);
        for (final Val ticked : values) {
            final Predicate<Values> only = tick(Format.DURATION, shown.apply(ticked), false);
            final Predicate<Values> allBut = tick(Format.DURATION, shown.apply(ticked), true);
            for (final Val val : values) {
                final boolean same = shown.apply(val).equals(shown.apply(ticked));
                assertThat(only.test(Values.of(val))).as(ticked + " ticked, " + val).isEqualTo(same);
                assertThat(allBut.test(Values.of(val))).as(ticked + " unticked, " + val).isEqualTo(!same);
            }
            assertThat(only.test(Values.of(ValNull.INSTANCE))).isFalse();
            assertThat(allBut.test(Values.of(ValNull.INSTANCE))).isTrue();
        }
        assertThat(shown.apply(ValString.create("60m"))).isEqualTo(shown.apply(ValDuration.create(3_600_000L)));
        assertThat(tick(Format.DURATION, "60m", false).test(Values.of(ValString.create("60m")))).isTrue();
        assertThat(tick(Format.DURATION, "60m", false).test(Values.of(ValDuration.create(3_600_000L)))).isFalse();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "GENERAL|=1970-01-01T00:00:00.000Z|1970-01-01T00:00:00.000Z",
            "TEXT|=1970-01-01T00:00:00.000Z|1970-01-01T00:00:00.000Z",
            "DATE_TIME|=1970-01-01T00:00:00.000Z|1970-01-01T00:00:00.000Z",
            // A number is a number, and text is text, with no format.
            "GENERAL|>1969-01-01T00:00:00.000Z|P1D;1M;soon;1970-01-01T00:00:00.000Z",
            // Text is in the order of text, ignoring case.
            "TEXT|>1969-01-01T00:00:00.000Z|1h;2d1h30m5s;5000;P1D;1M;soon;1970-01-01T00:00:00.000Z",
            // A number is the milliseconds of a datetime, and text that isn't one has no place in the order.
            "DATE_TIME|>1969-01-01T00:00:00.000Z|5000;1970-01-01T00:00:00.000Z",
            // Not equal finds no value too.
            "GENERAL|!=1970-01-01T00:00:00.000Z|1h;2d1h30m5s;5000;1.5h 30m;-1.5h;P1D;1M;soon;null",
            "DATE_TIME|!=1970-01-01T00:00:00.000Z|1h;2d1h30m5s;5000;1.5h 30m;-1.5h;P1D;1M;soon;null"})
    void filterOfDates(final String format, final String filter, final String expected) {
        final Column column = Column.builder()
                .id("c")
                .name("c")
                .format(Format.builder().type(Format.Type.valueOf(format)).build())
                .columnFilter(new ColumnFilter(filter, true))
                .build();
        assertMatches(RowValueFilter.create(
                List.of(column), null, new ExpressionPredicateFactory()), expected);
    }

    // A tick matches the text exactly, as the list has an entry for each text.
    @Test
    void tickOfOtherFormats() {
        for (final Format format : List.of(Format.GENERAL, Format.TEXT)) {
            final Predicate<Values> predicate = tick(format, "soon", false);
            assertThat(predicate.test(Values.of(ValString.create("soon")))).isTrue();
            assertThat(predicate.test(Values.of(ValString.create("Soon")))).isFalse();
            assertThat(tick(format, "1h", false).test(Values.of(ValString.create("60m")))).isFalse();
        }
        final Format twoPlaces = Format.builder()
                .type(Format.Type.NUMBER)
                .settings(NumberFormatSettings.builder().decimalPlaces(2).build())
                .build();
        assertThat(tick(twoPlaces, "1.50", false).test(Values.of(ValDouble.create(1.5)))).isTrue();
        // As it was saved before 8.0, with no format
        assertThat(tick(twoPlaces, "1.5", false).test(Values.of(ValDouble.create(1.5)))).isTrue();
        assertThat(tick(twoPlaces, "1.500", false).test(Values.of(ValDouble.create(1.5)))).isFalse();
    }

    // No value is one of the ticks, and is ticked as the others are.
    @Test
    void tickOfNoValue() {
        final ColumnValueSelection onlyNone = new ColumnValueSelection(Set.of(), false, true);
        final ColumnValueSelection allButNone = new ColumnValueSelection(Set.of(), true, true);
        final ColumnValueSelection nothing = new ColumnValueSelection(Set.of(), false, false);
        assertThat(ticks(onlyNone).test(Values.of(ValNull.INSTANCE))).isTrue();
        assertThat(ticks(onlyNone).test(Values.of(ValString.create("a")))).isFalse();
        assertThat(ticks(allButNone).test(Values.of(ValNull.INSTANCE))).isFalse();
        assertThat(ticks(allButNone).test(Values.of(ValString.create("a")))).isTrue();
        assertThat(RowValueFilter.matches(List.of(column(onlyNone)))).isTrue();
        assertThat(RowValueFilter.matches(List.of(column(nothing)))).isFalse();
    }

    // A filter with a mistake is told of, by the id of its column, and shows no rows, while the other columns'
    // filters are read.
    @Test
    void mistakeInAFilterIsToldOfByItsColumn() {
        final Column bad = Column.builder()
                .id("bad")
                .name("n")
                .format(Format.NUMBER)
                .columnFilter(new ColumnFilter(">abc", true))
                .build();
        final Column unclosed = Column.builder()
                .id("unclosed")
                .name("u")
                .columnFilter(new ColumnFilter("\"a", true))
                .build();
        final Column good = Column.builder()
                .id("good")
                .name("g")
                .columnFilter(new ColumnFilter("x", true))
                .build();
        final java.util.Map<String, String> mistakes = new java.util.HashMap<>();
        final Predicate<Values> predicate = RowValueFilter.create(
                List.of(bad, unclosed, good),
                null,
                new ExpressionPredicateFactory(),
                (id, mistake) -> mistakes.put(id, mistake.getMessage())).orElseThrow();
        assertThat(mistakes).containsOnlyKeys("bad", "unclosed");
        assertThat(mistakes.get("bad")).contains("'abc' can't be read as the format of the column, Number");
        assertThat(predicate.test(Values.of(ValLong.create(1), ValString.create("a"), ValString.create("x"))))
                .isFalse();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> RowValueFilter.create(
                        List.of(bad), null, new ExpressionPredicateFactory()))
                .isInstanceOf(stroom.query.api.token.TokenException.class);
    }

    // With no match type, text has what is typed in it and a number is equal to it, and `*` is itself.
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            // Text that the format can't read is looked in.
            "NUMBER|5|5;a5",
            "NUMBER|1|",
            "TEXT|5|5;15;a5",
            "GENERAL|5|5;a5",
            "GENERAL|*|a*",
            "GENERAL|=a*|a5;a*",
            "GENERAL|=a\\*|a*"})
    void plainTerm(final String format, final String filter, final String expected) {
        final List<Val> values = List.of(
                ValLong.create(5), ValLong.create(15), ValString.create("a5"), ValString.create("a*"));
        final Column column = Column.builder()
                .id("c")
                .name("c")
                .format(Format.builder().type(Format.Type.valueOf(format)).build())
                .columnFilter(new ColumnFilter(filter, true))
                .build();
        final Predicate<Values> predicate = RowValueFilter.create(
                List.of(column), null, new ExpressionPredicateFactory()).orElseThrow();
        assertThat(values.stream()
                .filter(val -> predicate.test(Values.of(val)))
                .map(String::valueOf)
                .collect(Collectors.joining(";")))
                .isEqualTo(expected == null
                        ? ""
                        : expected);
    }

    private static Column column(final ColumnValueSelection selection) {
        return Column.builder().id("c").name("c").columnValueSelection(selection).build();
    }

    private static Predicate<Values> ticks(final ColumnValueSelection selection) {
        return RowValueFilter.create(List.of(column(selection)), null, new ExpressionPredicateFactory())
                .orElseThrow();
    }

    // Each value of a list has a tick of its own, and a row shows where any of its values is ticked; an empty list,
    // or one of nothing but nulls, is no value.
    @Test
    void tickOfEachValueOfAList() {
        final Values adminOps = Values.of(ValList.create(Type.STRING,
                List.of(ValString.create("admin"), ValString.create("ops"))));
        final Values dev = Values.of(ValList.create(Type.STRING, List.of(ValString.create("dev"))));
        final Values empty = Values.of(ValList.create(Type.STRING, List.of()));
        final Values nulls = Values.of(ValList.ofAny(Arrays.asList(ValNull.INSTANCE, ValNull.INSTANCE)));

        final Predicate<Values> admin = tick(Format.TEXT, "admin", false);
        assertThat(admin.test(adminOps)).isTrue();
        assertThat(admin.test(dev)).isFalse();
        assertThat(admin.test(empty)).isFalse();

        // With admin alone unticked, a row that has another value still shows
        final Predicate<Values> allButAdmin = tick(Format.TEXT, "admin", true);
        assertThat(allButAdmin.test(adminOps)).isTrue();
        assertThat(allButAdmin.test(Values.of(ValList.create(Type.STRING, List.of(ValString.create("admin"))))))
                .isFalse();
        assertThat(allButAdmin.test(dev)).isTrue();

        final Column noValue = Column.builder()
                .id("c")
                .name("c")
                .format(Format.TEXT)
                .columnValueSelection(new ColumnValueSelection(Set.of(), false, true))
                .build();
        final Predicate<Values> onlyNoValue = RowValueFilter.create(
                List.of(noValue), null, new ExpressionPredicateFactory()).orElseThrow();
        assertThat(onlyNoValue.test(empty)).isTrue();
        assertThat(onlyNoValue.test(nulls)).isTrue();
        assertThat(onlyNoValue.test(adminOps)).isFalse();

        assertThat(ColumnConditions.tickValuesOf(adminOps.getValue(0)))
                .containsExactly(ValString.create("admin"), ValString.create("ops"));
        assertThat(ColumnConditions.tickValuesOf(empty.getValue(0))).containsExactly((Val) null);
        assertThat(ColumnConditions.tickValuesOf(ValString.create("x"))).containsExactly(ValString.create("x"));
    }

    private static Predicate<Values> tick(final Format format, final String value, final boolean invert) {
        final Column column = Column.builder()
                .id("c")
                .name("c")
                .format(format)
                .columnValueSelection(new ColumnValueSelection(Set.of(value), invert))
                .build();
        return RowValueFilter.create(List.of(column), null, new ExpressionPredicateFactory()).orElseThrow();
    }

    private static void assertMatches(final Optional<Predicate<Values>> predicate, final String expected) {
        assertThat(VALUES.stream()
                .filter(val -> predicate.orElseThrow().test(Values.of(val)))
                .map(String::valueOf)
                .collect(Collectors.joining(";")))
                .isEqualTo(expected == null
                        ? ""
                        : expected);
    }
}
