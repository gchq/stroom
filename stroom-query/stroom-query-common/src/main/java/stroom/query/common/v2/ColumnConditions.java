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
import stroom.query.api.DateTimeSettings;
import stroom.query.api.ExpressionItem;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.query.api.Format;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactories;
import stroom.query.common.v2.ExpressionPredicateFactory.ValueFunctionFactory;
import stroom.query.common.v2.format.DateTimeFormatter;
import stroom.query.common.v2.format.Formatter;
import stroom.query.common.v2.format.FormatterFactory;
import stroom.query.common.v2.format.ListFormatter;
import stroom.query.language.functions.Millis;
import stroom.query.language.functions.Type;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValBoolean;
import stroom.query.language.functions.ValDate;
import stroom.query.language.functions.ValDateTime;
import stroom.query.language.functions.ValDecimal;
import stroom.query.language.functions.ValDouble;
import stroom.query.language.functions.ValDuration;
import stroom.query.language.functions.ValErr;
import stroom.query.language.functions.ValFloat;
import stroom.query.language.functions.ValList;
import stroom.query.language.functions.ValLong;
import stroom.query.language.functions.ValNull;
import stroom.query.language.functions.ValNumber;
import stroom.query.language.functions.ValPeriod;
import stroom.query.language.functions.ValString;
import stroom.query.language.functions.ValXml;
import stroom.query.language.functions.Values;
import stroom.query.language.types.TextReader;
import stroom.util.shared.NullSafe;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/// Works out the condition of a conditional formatting rule for the rows of a table, as a column filter matches,
/// as `types-and-comparisons.md` gives it: a term compares a column's values as the column's format reads them,
/// what is typed is read by the format too, case is ignored unless the term says, `*` and `?` are wildcards of `=`,
/// `!=` finds a row with no value, and a value that can't be read as the format is compared, by `=`, with the text
/// that the column shows. A typed term and an untyped one match alike, as their values are what a person typed. A
/// term of a condition that a column filter hasn't, such as `in dictionary` or `has`, and a condition item, are
/// worked out as an expression is.
public final class ColumnConditions {

    private final Map<String, ColumnReader> columns = new HashMap<>();
    private final ValueFunctionFactories<Values> fieldIndex;
    private final DateTimeSettings dateTimeSettings;
    private final ExpressionPredicateFactory expressionPredicateFactory;
    private final boolean columnFilter;

    // A column filter names its column by id, and a rule by name.
    private ColumnConditions(final List<Column> columns,
                             final DateTimeSettings dateTimeSettings,
                             final ExpressionPredicateFactory expressionPredicateFactory,
                             final boolean columnFilter) {
        final FormatterFactory formatterFactory = new FormatterFactory(dateTimeSettings);
        final ZoneId zone = UserTimeZoneUtil.getZoneId(dateTimeSettings);
        final Map<String, ValueFunctionFactory<Values>> byId = new HashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            final Column column = columns.get(i);
            final String key = columnFilter
                    ? column.getId()
                    : column.getName();
            this.columns.put(key, new ColumnReader(i, column, formatterFactory.create(column), zone));
            byId.put(column.getId(), new ValuesFunctionFactory(column, i));
        }
        this.fieldIndex = columnFilter
                ? byId::get
                : RowUtil.createColumnNameValExtractor(columns);
        this.dateTimeSettings = dateTimeSettings;
        this.expressionPredicateFactory = expressionPredicateFactory;
        this.columnFilter = columnFilter;
    }

    /// Builds the test of a rule's condition.
    ///
    /// @param expression                 The condition, which may be null.
    /// @param columns                    The columns of the table, as the rows have their values.
    /// @param dateTimeSettings           The time zone of the table and the time that `now()` is.
    /// @param expressionPredicateFactory Works out what a column filter has no match type for.
    /// @return The test, which is true of every row if the condition has nothing enabled.
    /// @throws IllegalArgumentException If a term can't be worked out, as one of a column that the table hasn't, or
    ///                                  whose value can't be read where it must be, as for `>`.
    public static Predicate<Values> create(final ExpressionOperator expression,
                                           final List<Column> columns,
                                           final DateTimeSettings dateTimeSettings,
                                           final ExpressionPredicateFactory expressionPredicateFactory) {
        final ColumnConditions conditions = new ColumnConditions(columns, dateTimeSettings,
                expressionPredicateFactory, false);
        return expression == null
                ? values -> true
                : conditions.item(expression).orElse(values -> true);
    }

    /// Builds the test of the filter of a column, as it is read from the box below the column's heading, whose terms
    /// name the column by its id. A term with no match type, which is read as contains, is contains on a value that
    /// is compared as text, and equal on any other, so `5` finds 5 in a column of numbers and not 15.
    ///
    /// @param expression                 The filter, as it is read.
    /// @param columns                    The columns of the table, as the rows have their values.
    /// @param dateTimeSettings           The time zone of the table and the time that `now()` is.
    /// @param expressionPredicateFactory Works out what a column filter has no match type for.
    /// @return The test, which is true of every row if the filter has nothing enabled.
    /// @throws IllegalArgumentException If a term can't be worked out, as one whose value can't be read as the
    ///                                  column's format where it must be, as for `>`.
    public static Predicate<Values> createColumnFilter(final ExpressionOperator expression,
                                                       final List<Column> columns,
                                                       final DateTimeSettings dateTimeSettings,
                                                       final ExpressionPredicateFactory expressionPredicateFactory) {
        final ColumnConditions conditions = new ColumnConditions(columns, dateTimeSettings,
                expressionPredicateFactory, true);
        return expression == null
                ? values -> true
                : conditions.item(expression).orElse(values -> true);
    }

    /// Gives the values of a cell that each have a tick in the list of a column's values: each value of a list, an
    /// empty list being no value, or else the cell's value itself.
    ///
    /// @param value The value of a cell, or null.
    /// @return The values, of which a null is no value.
    public static List<Val> tickValuesOf(final Val value) {
        if (value instanceof final ValList list) {
            return list.getValues().isEmpty()
                    ? Collections.singletonList(null)
                    : list.getValues();
        }
        return Collections.singletonList(value);
    }

    /// Gives what a sort of a column puts in order for each of its values: the value as the column's format reads
    /// it, as its filters do, a number in a column of numbers, a datetime in one of datetimes, a duration in one of
    /// durations and the text shown in one of text, or null where the format can't read it, so it is with the
    /// nulls. With no format a value is as it is. An error is always itself, and a list is of its values, each read.
    ///
    /// @param column           The column.
    /// @param dateTimeSettings The time zone of the table.
    /// @return Gives the value a sort compares.
    public static Function<Val, Val> sortValue(final Column column, final DateTimeSettings dateTimeSettings) {
        final ColumnReader reader = new ColumnReader(0, column,
                new FormatterFactory(dateTimeSettings).create(column), sortZone(dateTimeSettings));
        return reader::sortValue;
    }

    /// Gives the time zone of a table's sort: that of the table, or UTC if it can't be used, so that a sort of any
    /// column always has an order.
    ///
    /// @param dateTimeSettings The time zone of the table, or null for UTC.
    /// @return The time zone.
    static ZoneId sortZone(final DateTimeSettings dateTimeSettings) {
        try {
            return UserTimeZoneUtil.getZoneId(dateTimeSettings);
        } catch (final DateTimeException e) {
            return ZoneOffset.UTC;
        }
    }

    /// Gives the text that a column shows of a value, by its format, which a tick of the column's values matches.
    ///
    /// @param column           The column.
    /// @param dateTimeSettings The time zone of the table.
    /// @return Gives the text of a value, or null for one that has none, which is no value.
    public static Function<Val, String> shownText(final Column column, final DateTimeSettings dateTimeSettings) {
        final ColumnReader reader = new ColumnReader(0, column,
                new FormatterFactory(dateTimeSettings).create(column), UserTimeZoneUtil.getZoneId(dateTimeSettings));
        return reader::shown;
    }

    // The test of an item, or empty if it is disabled or has nothing enabled.
    private Optional<Predicate<Values>> item(final ExpressionItem item) {
        if (!item.enabled()) {
            return Optional.empty();
        }
        return switch (item) {
            case final ExpressionOperator operator -> operator(operator);
            case final ExpressionTerm term -> Optional.of(term(term));
            default -> delegate(item);
        };
    }

    private Optional<Predicate<Values>> operator(final ExpressionOperator operator) {
        final List<Predicate<Values>> children = new ArrayList<>();
        for (final ExpressionItem child : NullSafe.list(operator.getChildren())) {
            item(child).ifPresent(children::add);
        }
        if (children.isEmpty()) {
            return Optional.empty();
        }
        final Op op = Objects.requireNonNullElse(operator.op(), Op.AND);
        return Optional.of(switch (op) {
            case AND -> values -> children.stream().allMatch(child -> child.test(values));
            case OR -> values -> children.stream().anyMatch(child -> child.test(values));
            // A not of several children is that none of them is true.
            case NOT -> values -> children.stream().noneMatch(child -> child.test(values));
        });
    }

    // An item that a column filter has no match type for, worked out as an expression is.
    private Optional<Predicate<Values>> delegate(final ExpressionItem item) {
        return expressionPredicateFactory.createOptional(
                ExpressionOperator.builder().addItem(item).build(),
                fieldIndex,
                dateTimeSettings);
    }

    private Predicate<Values> term(final ExpressionTerm term) {
        final Condition condition = term.getCondition();
        if (!isColumnFilterCondition(condition)) {
            return delegate(term).orElse(values -> true);
        }
        final ColumnReader column = columns.get(term.getField());
        if (column == null) {
            throw new IllegalArgumentException("The term '" + term + "' names no column of the table");
        }
        if (condition == Condition.IS_NULL) {
            return values -> column.hasNoValue(column.value(values));
        } else if (condition == Condition.IS_NOT_NULL) {
            return values -> !column.hasNoValue(column.value(values));
        }
        // Plain text is one value, commas and all, other than the values of in and between.
        final List<String> texts = term.hasLiteral() || condition == Condition.IN || condition == Condition.BETWEEN
                ? term.getValues()
                : Collections.singletonList(term.getValue());
        if (texts.isEmpty() || texts.stream().allMatch(text -> text == null || text.isEmpty())) {
            throw new IllegalArgumentException("The term '" + term + "' has no value");
        }
        final boolean caseSensitive = isCaseSensitive(condition);
        if (columnFilter && condition == Condition.CONTAINS) {
            return column.anyValue(plain(column, texts.getFirst()));
        }
        // A list passes where any of its values does, and != only where none is equal, as a where on a field with
        // many values does.
        return switch (condition) {
            case EQUALS, EQUALS_CASE_SENSITIVE -> column.anyValue(equal(column, texts.getFirst(), caseSensitive));
            case NOT_EQUALS, NOT_EQUALS_CASE_SENSITIVE -> {
                yield column.anyValue(equal(column, texts.getFirst(), caseSensitive)).negate();
            }
            case IN -> {
                final List<Predicate<Val>> any = texts.stream()
                        .filter(text -> !text.isEmpty())
                        .map(text -> equal(column, text, false))
                        .toList();
                yield column.anyValue(value -> any.stream().anyMatch(one -> one.test(value)));
            }
            case GREATER_THAN -> column.anyValue(order(column, term, texts.getFirst(), cmp -> cmp > 0));
            case GREATER_THAN_OR_EQUAL_TO -> column.anyValue(order(column, term, texts.getFirst(), cmp -> cmp >= 0));
            case LESS_THAN -> column.anyValue(order(column, term, texts.getFirst(), cmp -> cmp < 0));
            case LESS_THAN_OR_EQUAL_TO -> column.anyValue(order(column, term, texts.getFirst(), cmp -> cmp <= 0));
            case BETWEEN -> {
                if (texts.size() != 2) {
                    throw new IllegalArgumentException("The term '" + term + "' needs two values for between");
                }
                // One value must be in the range, not one above its start and another below its end
                final Predicate<Val> from = order(column, term, texts.get(0), cmp -> cmp >= 0);
                final Predicate<Val> to = order(column, term, texts.get(1), cmp -> cmp <= 0);
                yield column.anyValue(from.and(to));
            }
            case CONTAINS, CONTAINS_CASE_SENSITIVE -> {
                yield column.anyValue(text(column, texts.getFirst(), caseSensitive, String::contains));
            }
            case STARTS_WITH, STARTS_WITH_CASE_SENSITIVE -> {
                yield column.anyValue(text(column, texts.getFirst(), caseSensitive, String::startsWith));
            }
            case ENDS_WITH, ENDS_WITH_CASE_SENSITIVE -> {
                yield column.anyValue(text(column, texts.getFirst(), caseSensitive, String::endsWith));
            }
            case MATCHES_REGEX, MATCHES_REGEX_CASE_SENSITIVE -> {
                yield column.anyValue(regex(column, term, texts.getFirst(), caseSensitive));
            }
            default -> delegate(term).orElse(values -> true);
        };
    }

    // Equal, as a column filter's = is: by the column's format, or as text if what is typed can't be read as it, or
    // has a wildcard.
    private Predicate<Val> equal(final ColumnReader column, final String typed, final boolean caseSensitive) {
        if (Wildcards.has(typed)) {
            final Pattern pattern = Wildcards.pattern(typed, caseSensitive);
            return value -> {
                final String shown = column.shown(value);
                return shown != null && pattern.matcher(shown).matches();
            };
        }
        final String text = Wildcards.unescape(typed);
        final Operand operand = column.operand(text, dateTimeSettings);
        return value -> {
            final Integer cmp = operand == null
                    ? null
                    : column.compare(value, operand);
            if (cmp != null) {
                return cmp == 0;
            } else if (operand != null && !column.comparesAsText(value)) {
                // A value that can be compared but can't be read as the format has none.
                return false;
            }
            final String shown = column.shown(value);
            return shown != null && (caseSensitive
                    ? shown.equals(text)
                    : lower(shown).equals(lower(text)));
        };
    }

    // A term of a column filter with no match type: contains of a value that is compared as text, or is text that
    // the format can't read, and equal of any other, where `*` and `?` are themselves, as they are in contains.
    private Predicate<Val> plain(final ColumnReader column, final String typed) {
        final Predicate<Val> contains = text(column, typed, false, String::contains);
        final Predicate<Val> equal = equal(column, Wildcards.escape(typed), false);
        return value -> column.comparesAsText(value) || column.isUnreadable(value)
                ? contains.test(value)
                : equal.test(value);
    }

    // An order, which what is typed must be read for, as the column's format, or as text in a column of text.
    private Predicate<Val> order(final ColumnReader column,
                                    final ExpressionTerm term,
                                    final String typed,
                                    final Predicate<Integer> test) {
        final String text = Wildcards.unescape(typed);
        final Operand operand = column.operand(text, dateTimeSettings);
        if (operand == null && column.kind != Kind.TEXT && column.kind != Kind.GENERAL) {
            throw new IllegalArgumentException("'" + text + "' can't be read as the format of the column, "
                                               + column.kind.name + ", so can't be put in order with its values.");
        }
        return value -> {
            final Integer cmp = operand == null
                    ? null
                    : column.compare(value, operand);
            if (cmp != null) {
                return test.test(cmp);
            } else if (operand != null && !column.comparesAsText(value)) {
                return false;
            }
            // Text is in the order of text, ignoring case.
            final String shown = column.shown(value);
            return shown != null && test.test(Integer.signum(lower(shown).compareTo(lower(text))));
        };
    }

    private static Predicate<Val> text(final ColumnReader column,
                                          final String typed,
                                          final boolean caseSensitive,
                                          final TextTest test) {
        final String text = caseSensitive
                ? typed
                : lower(typed);
        return value -> {
            final String shown = column.shown(value);
            return shown != null && test.test(caseSensitive
                    ? shown
                    : lower(shown), text);
        };
    }

    private static Predicate<Val> regex(final ColumnReader column,
                                           final ExpressionTerm term,
                                           final String typed,
                                           final boolean caseSensitive) {
        final Pattern pattern;
        try {
            pattern = caseSensitive
                    ? Pattern.compile(typed)
                    : Pattern.compile(typed, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        } catch (final PatternSyntaxException e) {
            throw new IllegalArgumentException("The term '" + term + "' has a regular expression that can't be read: "
                                               + e.getDescription(), e);
        }
        return value -> {
            final String shown = column.shown(value);
            return shown != null && pattern.matcher(shown).find();
        };
    }

    private static boolean isColumnFilterCondition(final Condition condition) {
        return switch (condition) {
            case EQUALS, NOT_EQUALS, EQUALS_CASE_SENSITIVE, NOT_EQUALS_CASE_SENSITIVE, IN, GREATER_THAN,
                 GREATER_THAN_OR_EQUAL_TO, LESS_THAN, LESS_THAN_OR_EQUAL_TO, BETWEEN, CONTAINS,
                 CONTAINS_CASE_SENSITIVE, STARTS_WITH, STARTS_WITH_CASE_SENSITIVE, ENDS_WITH,
                 ENDS_WITH_CASE_SENSITIVE, MATCHES_REGEX, MATCHES_REGEX_CASE_SENSITIVE, IS_NULL, IS_NOT_NULL -> true;
            case null, default -> false;
        };
    }

    private static boolean isCaseSensitive(final Condition condition) {
        return switch (condition) {
            case EQUALS_CASE_SENSITIVE, NOT_EQUALS_CASE_SENSITIVE, CONTAINS_CASE_SENSITIVE, STARTS_WITH_CASE_SENSITIVE,
                 ENDS_WITH_CASE_SENSITIVE, MATCHES_REGEX_CASE_SENSITIVE -> true;
            default -> false;
        };
    }

    private static String lower(final String text) {
        return text.toLowerCase(Locale.ROOT);
    }


    // --------------------------------------------------------------------------------


    // How a column's format reads its values.
    private enum Kind {
        GENERAL("General"),
        TEXT("Text"),
        NUMBER("Number"),
        DATE_TIME("Date Time"),
        DURATION("Duration");

        private final String name;

        Kind(final String name) {
            this.name = name;
        }

        static Kind of(final Column column) {
            final Format.Type type = NullSafe.get(column, Column::getFormat, Format::getType);
            return switch (type) {
                case TEXT -> TEXT;
                case NUMBER -> NUMBER;
                case DATE_TIME -> DATE_TIME;
                case DURATION -> DURATION;
                case null, default -> GENERAL;
            };
        }
    }

    // What is typed, read as a number, a datetime or a duration, any of which is null if it can't be.
    private record Operand(BigDecimal number, Double doubleNumber, Instant dateTime, Duration duration) {

        boolean isEmpty() {
            return number == null && doubleNumber == null && dateTime == null && duration == null;
        }
    }

    private interface TextTest {

        boolean test(String shown, String typed);
    }

    // A column, with its format, which reads its values and what is typed, and the text that it shows.
    private static final class ColumnReader {

        private final int index;
        private final Kind kind;
        private final Formatter formatter;
        private final ZoneId zone;

        // The zone is the format's, for a column of datetimes, and else the table's.
        ColumnReader(final int index, final Column column, final Formatter formatter, final ZoneId tableZone) {
            this.index = index;
            this.kind = Kind.of(column);
            // A list's values are read one at a time, so by the format of one
            this.formatter = ListFormatter.single(formatter);
            this.zone = this.formatter instanceof final DateTimeFormatter dateTimeFormatter
                    ? dateTimeFormatter.getZone()
                    : tableZone;
        }

        Val value(final Values values) {
            return values.getValue(index);
        }

        /// Makes a test of a row from a test of one value, which is true where the test of the column's value is,
        /// or of any value of a list.
        ///
        /// @param test The test of one value.
        /// @return The test of a row.
        Predicate<Values> anyValue(final Predicate<Val> test) {
            return values -> {
                final Val value = value(values);
                if (value instanceof final ValList list) {
                    for (final Val each : list.getValues()) {
                        if (test.test(each)) {
                            return true;
                        }
                    }
                    return false;
                }
                return test.test(value);
            };
        }

        /// Says whether a value is no value: null, or one the format can't read, as text in a column of numbers. A
        /// list has none where none of its values has one, as an empty list.
        ///
        /// @param value The value.
        /// @return True if it has no value.
        boolean hasNoValue(final Val value) {
            if (value instanceof final ValList list) {
                return list.getValues().stream().allMatch(this::hasNoValue);
            } else if (isNull(value)) {
                return true;
            } else if (isAlwaysText(value)) {
                return false;
            }
            return switch (kind) {
                case NUMBER -> number(value) == null;
                case DATE_TIME -> dateTime(value) == null;
                case DURATION -> duration(value) == null;
                default -> false;
            };
        }

        /// Says whether a value isn't null but can't be read by the format, as text in a column of numbers.
        ///
        /// @param value The value.
        /// @return True if it can't be read.
        boolean isUnreadable(final Val value) {
            return !isNull(value) && hasNoValue(value);
        }

        // A duration as typed, or a whole number of milliseconds, as a number in the column is read.
        private static Duration typedDuration(final String text) {
            final Duration duration = TextReader.readDuration(text);
            if (duration != null) {
                return duration;
            }
            final BigDecimal number = TextReader.readDecimal(text);
            if (number == null) {
                return null;
            }
            try {
                return Duration.ofMillis(number.longValueExact());
            } catch (final ArithmeticException e) {
                return null;
            }
        }

        // The text that the column shows of a value, or null if it has none. A value that the format can't show,
        // as text in a column of numbers, is its own text.
        String shown(final Val value) {
            if (isNull(value)) {
                return null;
            }
            final String shown = formatter.format(value);
            return shown == null || shown.isEmpty()
                    ? value.toString()
                    : shown;
        }

        // What is typed, as the column's format reads it, or null if it can't be read, or the column is of text.
        Operand operand(final String text, final DateTimeSettings dateTimeSettings) {
            final Operand operand = switch (kind) {
                case TEXT -> null;
                case NUMBER -> new Operand(TextReader.readDecimal(text.trim()), TextReader.readDouble(text.trim()),
                        null, null);
                case DATE_TIME -> new Operand(null, null, typedDateTime(text, dateTimeSettings), null);
                case DURATION -> new Operand(null, null, null, typedDuration(text.trim()));
                // A value of a column with no format is read as the type of each value.
                case GENERAL -> new Operand(TextReader.readDecimal(text.trim()), TextReader.readDouble(text.trim()),
                        typedDateTime(text, dateTimeSettings), TextReader.readDuration(text.trim()));
            };
            return operand == null || operand.isEmpty()
                    ? null
                    : operand;
        }

        /// Gives the value that a sort compares, as [#sortValue(Column, DateTimeSettings)] says.
        ///
        /// @param value A value of the column, or null.
        /// @return The value as the format reads it, or null.
        Val sortValue(final Val value) {
            if (isNull(value)) {
                return ValNull.INSTANCE;
            } else if (value instanceof ValErr || kind == Kind.GENERAL) {
                return value;
            } else if (value instanceof final ValList list) {
                final List<Val> values = new ArrayList<>(list.size());
                for (final Val each : list.getValues()) {
                    values.add(sortValue(each));
                }
                return ValList.ofAny(values);
            }
            return switch (kind) {
                case NUMBER -> {
                    if (value instanceof ValNumber) {
                        yield value;
                    } else if (value instanceof ValDateTime || value instanceof ValDuration
                               || value instanceof ValPeriod) {
                        // As a column of numbers shows them, as their milliseconds, a period of days or none
                        final Long millis = Millis.cutOff(value);
                        yield millis == null
                                ? ValNull.INSTANCE
                                : ValLong.create(millis);
                    } else if (value instanceof ValBoolean) {
                        // As a column of numbers shows it, 1 or 0
                        yield ValLong.create(value.toBoolean()
                                ? 1
                                : 0);
                    }
                    final BigDecimal number = number(value);
                    yield number == null
                            ? ValNull.INSTANCE
                            : ValDecimal.create(number);
                }
                case DATE_TIME -> {
                    final Instant instant = dateTime(value);
                    yield instant == null
                            ? ValNull.INSTANCE
                            : ValDateTime.create(instant);
                }
                case DURATION -> {
                    final Duration duration = duration(value);
                    yield duration == null
                            ? ValNull.INSTANCE
                            : ValDuration.create(duration);
                }
                case TEXT -> {
                    final String shown = shown(value);
                    yield shown == null
                            ? ValNull.INSTANCE
                            : ValString.create(shown);
                }
                case GENERAL -> value;
            };
        }

        // Whether a value is compared as text: in a column of text, text in a column with no format, and an error or
        // XML whatever the format.
        boolean comparesAsText(final Val value) {
            if (kind == Kind.TEXT || isAlwaysText(value)) {
                return true;
            } else if (kind != Kind.GENERAL || isNull(value)) {
                return false;
            }
            return !(value instanceof ValNumber
                     || value instanceof ValDateTime
                     || value instanceof ValDate
                     || value instanceof ValDuration);
        }

        // A value compared with what is typed: negative, zero or positive, or null if it can't be, as when it has
        // no value, or none that the format can read, or the format reads it as another type.
        Integer compare(final Val value, final Operand operand) {
            if (isNull(value) || isAlwaysText(value)) {
                return null;
            }
            return switch (kind) {
                case TEXT -> null;
                case NUMBER -> compareNumbers(value, number(value), operand);
                case DATE_TIME -> compare(dateTime(value), operand.dateTime());
                case DURATION -> compare(duration(value), operand.duration());
                case GENERAL -> switch (value) {
                    case final ValNumber ignored -> compareNumbers(value, number(value), operand);
                    case final ValDateTime ignored -> compare(dateTime(value), operand.dateTime());
                    case final ValDate ignored -> compare(dateTime(value), operand.dateTime());
                    case final ValDuration ignored -> compare(duration(value), operand.duration());
                    default -> null;
                };
            };
        }

        // A number typed is read as a double when it is compared with a double, and otherwise as a decimal.
        private static Integer compareNumbers(final Val value, final BigDecimal number, final Operand operand) {
            if (number == null) {
                return null;
            } else if (value instanceof ValDouble || value instanceof ValFloat) {
                return operand.doubleNumber() == null
                        ? null
                        : Integer.signum(Double.compare(value.toDouble(), operand.doubleNumber()));
            }
            return operand.number() == null
                    ? null
                    : Integer.signum(number.compareTo(operand.number()));
        }

        private static <T extends Comparable<T>> Integer compare(final T value, final T operand) {
            return value == null || operand == null
                    ? null
                    : Integer.signum(value.compareTo(operand));
        }

        // A value as a number, or null if it can't be read as one: text as a decimal.
        private static BigDecimal number(final Val value) {
            return switch (value) {
                case final ValDecimal decimal -> decimal.getValue();
                case final ValDouble ignored -> Double.isFinite(value.toDouble())
                        ? new BigDecimal(Double.toString(value.toDouble()))
                        : null;
                case final ValFloat ignored -> Double.isFinite(value.toDouble())
                        ? new BigDecimal(Float.toString(value.toDouble().floatValue()))
                        : null;
                case final ValNumber ignored -> BigDecimal.valueOf(value.toLong());
                case final ValString text -> TextReader.readDecimal(text.toString().trim());
                default -> null;
            };
        }

        // A value as a datetime, or null: a date at its midnight, a number as milliseconds, as a column of them has
        // always been shown, and text by the format's pattern, or else as a datetime is written.
        private Instant dateTime(final Val value) {
            return switch (value) {
                case final ValDateTime dateTime -> dateTime.toInstant();
                case final ValDate date -> date.getDate().atStartOfDay(zone).toInstant();
                case final ValNumber ignored -> kind == Kind.DATE_TIME
                        ? Instant.ofEpochMilli(value.toLong())
                        : null;
                case final ValString text -> {
                    final Instant byPattern = formatter instanceof final DateTimeFormatter dateTimeFormatter
                            ? dateTimeFormatter.parseInstant(text.toString())
                            : null;
                    if (byPattern != null) {
                        yield byPattern;
                    }
                    final Instant written = TextReader.readDateTime(text.toString().trim(), zone);
                    // A column of datetimes shows whole-number text as milliseconds, as it does a number
                    yield written == null && kind == Kind.DATE_TIME
                            ? millisOf(text.toString().trim())
                            : written;
                }
                default -> null;
            };
        }

        // Whole-number text as a datetime of its milliseconds, or null.
        private static Instant millisOf(final String text) {
            try {
                return Instant.ofEpochMilli(Long.parseLong(text));
            } catch (final NumberFormatException e) {
                return null;
            }
        }

        // A value as a duration, or null: a period of days as 24 hours each, a number as milliseconds, as a column
        // of them has always been shown, and text as a duration is written, or as a clock.
        private Duration duration(final Val value) {
            return switch (value) {
                case final ValDuration duration -> duration.toDuration();
                case final ValPeriod period -> period.hasOnlyDays()
                        ? Duration.ofDays(period.getDays())
                        : null;
                case final ValNumber ignored -> kind == Kind.DURATION
                        ? Duration.ofMillis(value.toLong())
                        : null;
                case final ValString text -> TextReader.readDuration(text.toString().trim());
                default -> null;
            };
        }

        // What is typed, as a datetime: by the format's pattern first, as a person types what they see, and then
        // as a date term is read, in the time zone of the table, so that `day() - P1W` can be typed.
        private Instant typedDateTime(final String text, final DateTimeSettings dateTimeSettings) {
            if (formatter instanceof final DateTimeFormatter dateTimeFormatter) {
                final Instant byPattern = dateTimeFormatter.parseInstant(text);
                if (byPattern != null) {
                    return byPattern;
                }
            }
            try {
                return DateExpressionParser.parse(text.trim(), dateTimeSettings)
                        .map(ZonedDateTime::toInstant)
                        .orElse(null);
            } catch (final RuntimeException e) {
                return null;
            }
        }

        private static boolean isNull(final Val value) {
            return value == null || value.type() == Type.NULL;
        }

        // A value that is compared as its text whatever the column's format: an error, and XML.
        private static boolean isAlwaysText(final Val value) {
            return value instanceof ValErr || value instanceof ValXml;
        }
    }

    // The wildcards of a column filter's =: `*` for any characters and `?` for one, with `\*`, `\?` and `\\` the
    // characters.
    private static final class Wildcards {

        static boolean has(final String typed) {
            for (int i = 0; i < typed.length(); i++) {
                final char c = typed.charAt(i);
                if (c == '\\' && i + 1 < typed.length() && isEscaped(typed.charAt(i + 1))) {
                    i++;
                } else if (isWildcard(c)) {
                    return true;
                }
            }
            return false;
        }

        static Pattern pattern(final String typed, final boolean caseSensitive) {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < typed.length(); i++) {
                final char c = typed.charAt(i);
                if (c == '\\' && i + 1 < typed.length() && isEscaped(typed.charAt(i + 1))) {
                    i++;
                    sb.append(Pattern.quote(String.valueOf(typed.charAt(i))));
                } else if (c == '*') {
                    sb.append(".*");
                } else if (c == '?') {
                    sb.append('.');
                } else {
                    sb.append(Pattern.quote(String.valueOf(c)));
                }
            }
            return caseSensitive
                    ? Pattern.compile(sb.toString(), Pattern.DOTALL)
                    : Pattern.compile(sb.toString(), Pattern.DOTALL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        }

        static String unescape(final String typed) {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < typed.length(); i++) {
                final char c = typed.charAt(i);
                if (c == '\\' && i + 1 < typed.length() && isEscaped(typed.charAt(i + 1))) {
                    i++;
                    sb.append(typed.charAt(i));
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        // Text in which `*`, `?` and `\` are themselves, as the value of =.
        static String escape(final String text) {
            final StringBuilder sb = new StringBuilder();
            for (int i = 0; i < text.length(); i++) {
                final char c = text.charAt(i);
                if (isEscaped(c)) {
                    sb.append('\\');
                }
                sb.append(c);
            }
            return sb.toString();
        }

        private static boolean isWildcard(final char c) {
            return c == '*' || c == '?';
        }

        private static boolean isEscaped(final char c) {
            return c == '*' || c == '?' || c == '\\';
        }
    }
}
