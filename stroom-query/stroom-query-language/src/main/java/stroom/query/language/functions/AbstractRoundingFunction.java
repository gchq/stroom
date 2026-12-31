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

import stroom.query.language.functions.TimeRounder.Mode;
import stroom.query.language.functions.ref.StoredValues;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.function.Supplier;

/// The shared part of `floor`, `ceiling` and `round`, as "Rounding" in
/// `stroom-query-language/docs/types-and-comparisons.md` has it. What they do depends on their second argument.
/// With none, or a number of decimal places, they round numbers. With a size, which is a duration or a period,
/// they move a date, a datetime or a duration onto a multiple of it, which [TimeRounder] counts: a duration on the
/// timeline, and a period on the local calendar.
///
/// The origin and the time zone are each optional, and are told apart by type: a zone is text, and an origin is a
/// date, a datetime or a duration, so `floor(Time, P1D, 'UTC')` has a zone and no origin. The zone stays last.
abstract class AbstractRoundingFunction extends AbstractManyChildFunction {

    static final String ROUND_SUB_CATEGORY = "Rounding";
    /// What the help of each of the three says of a size.
    static final String TIME_HELP = "The size is a duration or a period, and is more than zero. A duration is "
                                    + "exact time, so its multiples are counted on the timeline, with no time zone, "
                                    + "from Monday 1970-01-05T00:00Z: 1h falls on the hour in UTC, 1d at midnight "
                                    + "in UTC and 1w on a Monday in UTC. A period follows the calendar, so its "
                                    + "multiples are counted on the local calendar of the time zone: P1D is the "
                                    + "local day, P1W a week from Monday, P1M a month, P3M a quarter and P1Y a "
                                    + "year. A date is rounded by a period, on its own days, and a duration by a "
                                    + "duration, from zero.";
    static final String VALUE_HELP = "The date, the datetime or the duration to move onto a multiple. Text is not "
                                     + "read.";
    static final String SIZE_HELP = "The size: a duration, e.g. 15m or 1h, or a period with months or days and not "
                                    + "both, e.g. P1D, P1W, P3M or P1Y. Read text, as in "
                                    + "parseDuration(param('by')).";
    static final String ORIGIN_HELP = "The value that multiples are counted from, which is a constant: a date or a "
                                      + "datetime for a datetime that is rounded by a period, a date for a date, a "
                                      + "datetime for a datetime that is rounded by a duration, and a duration for "
                                      + "a duration. floor(Time, P1W, date('2024-01-07')) starts weeks on a "
                                      + "Sunday.";
    static final String ZONE_HELP = "The time zone of the calendar: 'UTC', an offset such as '+01:00', or a place "
                                    + "such as 'Europe/London'. The time zone of the query if it is not given. A "
                                    + "time zone is only taken by a datetime that is rounded by a period.";
    private static final int BY_POS = 1;
    // Ten to the power of any more than this is infinite.
    private static final int MAX_PRECISION = 308;
    private static final int ORIGIN_POS = 2;
    private static final int ZONE_POS = 3;
    private static final int NO_ZONE = -1;
    private static final Duration DAY = Duration.ofDays(1);

    private final ExpressionContext expressionContext;

    AbstractRoundingFunction(final ExpressionContext expressionContext, final String name) {
        super(name, 1, 4);
        this.expressionContext = expressionContext;
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        // What has a better message than that of the types of the arguments is refused first.
        refuseWithAdvice(params);
        super.setParams(params);

        // Report what can be seen to be wrong now, rather than as an error in every row. The values of query
        // parameters aren't known until later.
        try {
            if (isForNumbers()) {
                createNumberRounder();
                return;
            }
            final int zonePos = getZonePos();
            final Param originParam = getOriginParam();
            if (originParam != null && ConstantParam.isPerRow(originParam)) {
                throw new IllegalArgumentException("The origin of '" + name + "' must be a constant: "
                                                   + originParam + " - "
                                                   + ConstantParam.whyNotConstant(originParam));
            } else if (originParam instanceof ValNull || originParam instanceof Null) {
                throw new IllegalArgumentException("There is no null to hold the place of an origin of '" + name
                                                   + "'. Leave it out: a time zone is told from an origin by its "
                                                   + "type, as in " + name + "(Time, P1D, 'UTC')");
            }
            final Type valueType = StaticTypes.valueOf(params[0]);
            final Type byType = StaticTypes.valueOf(params[BY_POS]);
            if (zonePos != NO_ZONE) {
                if (byType == Type.DURATION) {
                    throw new IllegalArgumentException(isZoneGuessed()
                            ? guessedZone()
                            : zoneWithDuration());
                }
                final String noClock = zoneWithoutClock(valueType, name);
                if (noClock != null) {
                    throw new IllegalArgumentException(isZoneGuessed()
                            ? guessedZone()
                            : noClock);
                }
                if (params[zonePos] instanceof Val) {
                    // A zone that is written is in one of the three forms of a zone.
                    final String refusal = UserTimeZoneUtil.writtenZoneRefusal(params[zonePos]);
                    if (refusal != null) {
                        throw new IllegalArgumentException(refusal);
                    }
                }
            }
            if (zonePos == NO_ZONE && byType == Type.PERIOD && valueType != Type.DATE) {
                // A datetime is rounded by a period on the calendar of the query, so a time zone of the query
                // that is not known is refused here, and not as an error in every row.
                new QueryZone(expressionContext).get();
            }
            checkTypes(valueType, byType, originParam);
            hintDaysOfUtc(valueType);
        } catch (final IllegalArgumentException | ArithmeticException e) {
            throw new ParseException(e.getMessage(), 0);
        }
    }

    // Refuses, with what to write, what the check of the types of the arguments would only name.
    private void refuseWithAdvice(final Param[] params) throws ParseException {
        if (params.length == 0 || params.length > ZONE_POS + 1) {
            return;
        }
        final Type valueType = StaticTypes.valueOf(params[0]);
        if (valueType == Type.PERIOD) {
            throw new ParseException(notRounded(StaticTypes.sample(valueType)), 0);
        }
        if (params.length == 1 && (valueType == Type.DATE || valueType == Type.DATETIME
                                   || valueType == Type.DURATION)) {
            throw new ParseException("'" + name + "' of " + Casts.lowerArticle(valueType) + " takes a size, as in "
                                     + name + "(x, " + (valueType == Type.DATE
                    ? "P1M"
                    : "1h") + ")", 0);
        }
        if (params.length > BY_POS && StaticTypes.valueOf(params[BY_POS]) == Type.STRING) {
            throw new ParseException(textSize(), 0);
        }
        // Text is not read where the size is a duration or a period, and is not cast to a number.
        if (params.length > BY_POS && valueType == Type.STRING) {
            final Type byType = StaticTypes.valueOf(params[BY_POS]);
            if (byType == Type.DURATION || byType == Type.PERIOD) {
                throw new ParseException(notRounded(StaticTypes.sample(valueType)), 0);
            }
        }
        // A fourth argument is a time zone, which rounding by a duration never reads, and which a date and a
        // duration never have.
        if (params.length == ZONE_POS + 1) {
            if (StaticTypes.valueOf(params[BY_POS]) == Type.DURATION) {
                throw new ParseException(zoneWithDuration(), 0);
            }
            final String noClock = zoneWithoutClock(valueType, name);
            if (noClock != null) {
                throw new ParseException(noClock, 0);
            }
        }
        // Text in the third place is a time zone, so the text of a date there is told how to be an origin.
        if (params.length == ORIGIN_POS + 1 && params[ORIGIN_POS] instanceof final ValString text) {
            final String stripped = text.toString().strip();
            if (!stripped.isEmpty() && Character.isDigit(stripped.charAt(0))) {
                throw new ParseException("The third argument of '" + name + "' is text, so is a time zone, which '"
                                         + stripped + "' is not. An origin is a date, a datetime or a duration, "
                                         + "as date('2024-01-07')", 0);
            }
        }
    }

    private String textSize() {
        return "The second argument of '" + name + "' is text, which is not a number of decimal places, a "
               + "duration or a period. Read it, as in " + name + "(x, parseDuration(param('by')))";
    }

    // With one argument, or a constant number as the second, numbers are rounded. A second argument that is not a
    // constant is a size, which is read for each row.
    private boolean isForNumbers() {
        if (params.length <= BY_POS) {
            return true;
        }
        final Val by = ConstantParam.getValue(params[BY_POS]);
        if (by != null) {
            return by.type().isNumber();
        }
        final Type byType = StaticTypes.valueOf(params[BY_POS]);
        if (byType != null && byType.isNumber() && ConstantParam.isPerRow(params[BY_POS])) {
            throw new IllegalArgumentException("The number of decimal places of '" + name + "' must be a "
                                               + "constant: " + params[BY_POS] + " - "
                                               + ConstantParam.whyNotConstant(params[BY_POS]));
        }
        return false;
    }

    // Works the function out for a value of each type that is known, and for each size and origin that is a
    // constant, so that what no value of a type could be used for is refused, with the message that a row would
    // have had.
    private void checkTypes(final Type valueType, final Type byType, final Param originParam) {
        final Val by = params[BY_POS] instanceof final Val constant
                ? constant
                : StaticTypes.sample(byType);
        final Val origin = originParam instanceof final Val constant
                ? constant
                : null;
        if (by == null || !by.type().isValue() || (originParam != null && origin == null)) {
            return;
        }
        if (params[BY_POS] instanceof Val) {
            checkSize(by);
        }
        final Val value = params[0] instanceof final Val constant
                ? constant
                : StaticTypes.sample(valueType);
        if (value != null && value.type().isValue()) {
            roundTime(value, by, origin, () -> ZoneOffset.UTC, false);
        }
    }

    private void checkSize(final Val by) {
        if (by instanceof final ValDuration duration) {
            TimeRounder.checkSize(duration.toDuration());
        } else if (by instanceof final ValPeriod period) {
            TimeRounder.checkSize(period.toPeriod());
        }
    }

    // A datetime that is rounded by a whole number of days or weeks of a duration gets days or weeks of UTC, which
    // is probably not what was meant where the context zone isn't UTC. The query still runs.
    private void hintDaysOfUtc(final Type valueType) {
        // A field has no type that is known here, and is far more often a datetime than a duration.
        if ((valueType != null && valueType != Type.DATETIME)
            || expressionContext == null
            || !(params[BY_POS] instanceof final ValDuration size)) {
            return;
        }
        final Duration duration = size.toDuration();
        if (duration.isZero() || duration.getNano() != 0 || duration.getSeconds() % DAY.getSeconds() != 0) {
            return;
        }
        final ZoneId zone;
        try {
            zone = UserTimeZoneUtil.getZoneId(expressionContext);
        } catch (final DateTimeException e) {
            // A zone that isn't read is refused where it is used.
            return;
        }
        if (!ZoneOffset.UTC.equals(zone.normalized())) {
            final long days = duration.toDays();
            final String period = days % 7 == 0
                    ? "P" + days / 7 + "W"
                    : "P" + days + "D";
            expressionContext.getHints().add(
                    "'" + name + "' by " + size + " gives days of 24 hours that start at midnight in UTC, and "
                    + "weeks from a Monday in UTC, whatever the time zone of the query, which is " + zone.getId()
                    + ". " + (valueType == null
                            ? "If x is a datetime, days"
                            : "Days")
                    + " and weeks of the local calendar are a period, as in " + name + "(x, " + period + ")");
        }
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        final Supplier<ZoneId> queryZone = new QueryZone(expressionContext);
        final boolean forNumbers;
        try {
            forNumbers = isForNumbers();
        } catch (final IllegalArgumentException e) {
            return new StaticValueGen(ValErr.create(e.getMessage()));
        }
        if (forNumbers) {
            Rounder rounder;
            try {
                rounder = createNumberRounder();
            } catch (final IllegalArgumentException | DateTimeException e) {
                final ValErr valErr = ValErr.create(e.getMessage());
                rounder = val -> valErr;
            }
            return new NumberGen(childGenerators[0], rounder);
        }
        // The value of a query parameter is known by now, so whether the third argument is a zone is too.
        final int zonePos = getZonePos();
        final Param originParam = getOriginParam();
        final Val origin = originParam == null
                ? null
                : ConstantParam.getValue(originParam);
        if (originParam != null && origin == null) {
            return new StaticValueGen(ValErr.create("The origin of '" + name + "' must be a constant: "
                                                    + originParam + " - "
                                                    + ConstantParam.whyNotConstant(originParam)));
        }
        if (zonePos != NO_ZONE) {
            // A time zone that is a constant, or a query parameter, is written by the query's author, so is in one
            // of the three forms of a zone. One from a field is data, and is read more widely for each row.
            final String refusal = UserTimeZoneUtil.writtenZoneRefusal(params[zonePos]);
            if (refusal != null) {
                return new StaticValueGen(ValErr.create(refusal));
            }
        }
        final Generator zone = zonePos == NO_ZONE
                ? null
                : childGenerators[zonePos];
        return new TimeGen(
                this,
                childGenerators[0],
                childGenerators[BY_POS],
                zone,
                origin,
                queryZone,
                zone != null && isZoneGuessed());
    }

    private Param getOriginParam() {
        return params.length > ORIGIN_POS && getZonePos() != ORIGIN_POS
                ? params[ORIGIN_POS]
                : null;
    }

    // The position of the time zone, which is the last argument. With three arguments the third is a zone if it is
    // text, and else an origin. An origin is a constant, so a third argument that is worked out for each row, and
    // is not known to be of a type that an origin is, is a zone too.
    private int getZonePos() {
        if (params.length > ZONE_POS) {
            return ZONE_POS;
        } else if (params.length > ORIGIN_POS) {
            final Param third = params[ORIGIN_POS];
            final Type type = StaticTypes.valueOf(third);
            if (ConstantParam.getValue(third) instanceof ValString
                || type == Type.STRING
                || (type == null && ConstantParam.isPerRow(third))) {
                return ORIGIN_POS;
            }
        }
        return NO_ZONE;
    }

    // Whether the third argument is read as a time zone only because it is worked out for each row, which an
    // origin can't be, and not because it is known to be text.
    private boolean isZoneGuessed() {
        if (params.length != ORIGIN_POS + 1) {
            return false;
        }
        final Param third = params[ORIGIN_POS];
        return StaticTypes.valueOf(third) == null
               && ConstantParam.isPerRow(third)
               && !(ConstantParam.getValue(third) instanceof ValString);
    }

    // What is said where a third argument that was read as a time zone by that guess can't be one, as its author
    // may have meant an origin and wrote no time zone.
    private String guessedZone() {
        return "The third argument of '" + name + "' is worked out for each row, so is read as a time zone. An "
               + "origin must be a constant, as date('2024-01-07')";
    }

    private String zoneWithDuration() {
        return "'" + name + "' reads no clock when it rounds by a duration, so a time zone could never apply. "
               + "Leave the time zone out, or round by a period, as P1D";
    }

    // Why a time zone can't apply to a value that is rounded: a date and a duration have none. Null if it can.
    private static String zoneWithoutClock(final Type type, final String name) {
        if (type == Type.DATE) {
            return "A date has no time zone, so '" + name + "' takes none with one. Leave the time zone out";
        } else if (type == Type.DURATION) {
            return "A duration has no time zone, so '" + name + "' takes none with one. Leave the time zone out";
        }
        return null;
    }

    /// Moves a date, a datetime or a duration onto a multiple of a size.
    ///
    /// @param value     The value, which is not null or an error.
    /// @param by        The size, which is not null or an error.
    /// @param origin    The value that multiples are counted from, or `null` for none.
    /// @param zone      Gets the time zone of the calendar.
    /// @param zoneGiven Whether the time zone was given to the function, which only a datetime that is rounded by
    ///                  a period takes.
    /// @return The multiple.
    /// @throws IllegalArgumentException If the values can't be used together, or the size is outside its limits.
    ///                                  The message is fit to show the query's author.
    private Val roundTime(final Val value,
                          final Val by,
                          final Val origin,
                          final Supplier<ZoneId> zone,
                          final boolean zoneGiven) {
        if (zoneGiven) {
            final String noClock = zoneWithoutClock(value.type(), name);
            if (noClock != null) {
                throw new IllegalArgumentException(noClock);
            } else if (by instanceof ValDuration) {
                throw new IllegalArgumentException(zoneWithDuration());
            }
        }
        return switch (by) {
            case final ValDuration size -> roundByDuration(value, size.toDuration(), origin);
            case final ValPeriod size -> roundByPeriod(value, size, origin, zone);
            case final ValString ignored -> throw new IllegalArgumentException(textSize());
            case final ValNumber ignored -> throw new IllegalArgumentException(
                    "The number of decimal places of '" + name + "' must be a constant, and a size is a duration "
                    + "or a period");
            default -> throw new IllegalArgumentException(
                    "The size of '" + name + "' is a duration or a period, and not "
                    + Casts.lowerArticle(by.type()));
        };
    }

    private Val roundByDuration(final Val value, final Duration size, final Val origin) {
        return switch (value) {
            case final ValDateTime dateTime -> {
                final Instant from = switch (origin) {
                    case null -> null;
                    case final ValDateTime originTime -> originTime.toInstant();
                    case final ValDate ignored -> throw new IllegalArgumentException(
                            "The origin of a datetime that is rounded by a duration is a datetime, and not a "
                            + "date, as a duration is counted with no time zone. Write the start of its day, as "
                            + "in startOfDay(Origin[, zone])");
                    default -> throw new IllegalArgumentException(badOrigin(origin, "a datetime"));
                };
                yield ValDateTime.create(TimeRounder.onTimeline(getMode(), dateTime.toInstant(), size, from));
            }
            case final ValDuration duration -> {
                final Duration from = switch (origin) {
                    case null -> null;
                    case final ValDuration originDuration -> originDuration.toDuration();
                    default -> throw new IllegalArgumentException(badOrigin(origin, "a duration"));
                };
                yield ValDuration.create(TimeRounder.ofDuration(getMode(), duration.toDuration(), size, from));
            }
            case final ValDate ignored -> throw new IllegalArgumentException(
                    "A date is rounded by a period, and not by a duration, as it has no time of day. Round the "
                    + "start of its day, as in " + name + "(startOfDay(Day), 6h), or round by a period, as P1M");
            default -> throw new IllegalArgumentException(notRounded(value));
        };
    }

    private Val roundByPeriod(final Val value,
                              final ValPeriod size,
                              final Val origin,
                              final Supplier<ZoneId> zone) {
        return switch (value) {
            case final ValDateTime dateTime -> {
                final ZoneId zoneId = zone.get();
                final LocalDateTime from = switch (origin) {
                    case null -> null;
                    // A date is a local midnight, as a financial year starts on 1 April wherever it is.
                    case final ValDate originDate -> originDate.getDate().atStartOfDay();
                    case final ValDateTime originTime -> LocalDateTime.ofInstant(originTime.toInstant(), zoneId);
                    default -> throw new IllegalArgumentException(badOrigin(origin, "a date or a datetime"));
                };
                yield ValDateTime.create(
                        TimeRounder.onCalendar(getMode(), dateTime.toInstant(), size.toPeriod(), from, zoneId));
            }
            case final ValDate date -> {
                final LocalDate from = switch (origin) {
                    case null -> null;
                    case final ValDate originDate -> originDate.getDate();
                    case final ValDateTime ignored -> throw new IllegalArgumentException(
                            "The origin of a date that is rounded is a date, and not a datetime, so that no time "
                            + "zone is used. Write its date, as in date(Origin[, zone])");
                    default -> throw new IllegalArgumentException(badOrigin(origin, "a date"));
                };
                yield ValDate.create(TimeRounder.onCalendar(getMode(), date.getDate(), size.toPeriod(), from));
            }
            case final ValDuration ignored -> throw new IllegalArgumentException(
                    "A duration is rounded by a duration, and not by a period, as a period has no fixed length. "
                    + "Write the size as a duration, as in " + name + "(Elapsed, 1d)");
            default -> throw new IllegalArgumentException(notRounded(value));
        };
    }

    private String badOrigin(final Val origin, final String wanted) {
        return "The origin of '" + name + "' is " + wanted + " here, and not " + Casts.lowerArticle(origin.type());
    }

    private String notRounded(final Val value) {
        if (value instanceof ValPeriod) {
            return "A period is not rounded, as it has no fixed length";
        } else if (value instanceof ValString) {
            return "'" + name + "' doesn't read text. Read it first, as in " + name + "(parseDatetime(x), 1h)";
        } else if (value.type().isNumber()) {
            return "A number is not rounded by a duration or a period, as it has no unit. Give it one, as in "
                   + name + "(x * 1ms, 1s), or make a datetime, as in fromEpoch(x * 1ms)";
        }
        return ArgTypes.notTaken(name, value, "a date, a datetime or a duration", null);
    }

    private Rounder createNumberRounder() {
        final Double decimalPlaces;
        if (params.length <= BY_POS) {
            decimalPlaces = null;
        } else {
            if (params.length > ORIGIN_POS) {
                throw new IllegalArgumentException("'" + name + "' can only have an origin and time zone if its "
                                                   + "second argument is a duration or period");
            }
            final Val by = ConstantParam.getValue(params[BY_POS]);
            final Integer precision = by.toDouble() == Math.rint(by.toDouble())
                    ? by.toInteger()
                    : null;
            if (precision == null || precision <= 0) {
                throw new IllegalArgumentException(
                        "Precision argument of '" + name + "' must be positive number if specified");
            }
            if (precision > MAX_PRECISION) {
                throw new IllegalArgumentException("Precision argument of '" + name + "' is too large");
            }
            decimalPlaces = (double) precision;
        }
        final RoundCalculator calculator = createCalculator(decimalPlaces);
        return val -> {
            // A number keeps its type, as in Kusto and SQL. A whole number is whole already.
            if (val instanceof ValLong || val instanceof ValInteger || val instanceof ValShort
                || val instanceof ValByte) {
                return ValLong.create(val.toLong());
            } else if (val instanceof final ValDecimal decimal) {
                return roundDecimal(decimal.getValue(), decimalPlaces == null
                        ? 0
                        : decimalPlaces.intValue());
            } else if (val instanceof ValDate || val instanceof ValDateTime || val instanceof ValDuration) {
                return ValErr.create("'" + name + "' of " + Casts.lowerArticle(val.type()) + " takes a size, "
                                     + "which is a duration or a period, as in " + name + "(x, "
                                     + (val instanceof ValDate
                        ? "P1M"
                        : "1h") + ")");
            } else if (val instanceof ValPeriod) {
                return ValErr.create("A period is not rounded, as it has no fixed length");
            } else if (val.type().isValue() && !val.type().isNumber()) {
                // Text is only read as a number by a cast.
                return ValErr.create(ArgTypes.notTaken(name, val, "a number, a duration or a date", "toDouble"));
            }
            return calculator.calc(val);
        };
    }

    // Rounds a decimal exactly, as a double is rounded: a number halfway between two is rounded up.
    private ValDecimal roundDecimal(final BigDecimal decimal, final int decimalPlaces) {
        final RoundingMode roundingMode = switch (getMode()) {
            case FLOOR -> RoundingMode.FLOOR;
            case CEILING -> RoundingMode.CEILING;
            default -> decimal.signum() < 0
                    ? RoundingMode.HALF_DOWN
                    : RoundingMode.HALF_UP;
        };
        return decimal.scale() <= decimalPlaces
                ? ValDecimal.create(decimal)
                : ValDecimal.create(decimal.setScale(decimalPlaces, roundingMode));
    }

    /// Rounds a number to a number of decimal places of the decimal that it is shown as, so that 4.35 to two places is
    /// itself, although no double is exactly 4.35.
    ///
    /// @param number        The number, which must be finite.
    /// @param decimalPlaces The decimal places to keep.
    /// @param roundingMode  How to round it.
    /// @return The rounded number.
    static double round(final double number, final int decimalPlaces, final RoundingMode roundingMode) {
        final BigDecimal decimal = BigDecimal.valueOf(number);
        return decimal.scale() <= decimalPlaces
                ? number
                : decimal.setScale(decimalPlaces, roundingMode).doubleValue();
    }

    protected abstract RoundCalculator createCalculator(Double decimalPlaces);

    /// Gets which multiple of a size to move a value to.
    ///
    /// @return The mode.
    abstract Mode getMode();


    // --------------------------------------------------------------------------------


    private interface Rounder {

        Val round(Val val);
    }


    // --------------------------------------------------------------------------------


    // Rounds a number.
    private static final class NumberGen extends AbstractManyChildGenerator {

        private final Rounder rounder;

        NumberGen(final Generator childGenerator, final Rounder rounder) {
            super(new Generator[]{childGenerator});
            this.rounder = rounder;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val val = childGenerators[0].eval(storedValues, childDataSupplier);
            if (!val.type().isValue()) {
                return val;
            }
            try {
                return rounder.round(val);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }


    // --------------------------------------------------------------------------------


    // Has the value to round, the size and, if there is one, the time zone. A null size gives null.
    private static final class TimeGen extends AbstractManyChildGenerator {

        private final AbstractRoundingFunction function;
        private final boolean hasZone;
        private final Val origin;
        private final Supplier<ZoneId> queryZone;
        private final boolean zoneGuessed;

        TimeGen(final AbstractRoundingFunction function,
                final Generator value,
                final Generator by,
                final Generator zone,
                final Val origin,
                final Supplier<ZoneId> queryZone,
                final boolean zoneGuessed) {
            super(zone == null
                    ? new Generator[]{value, by}
                    : new Generator[]{value, by, zone});
            this.function = function;
            this.hasZone = zone != null;
            this.origin = origin;
            this.queryZone = queryZone;
            this.zoneGuessed = zoneGuessed;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val[] vals = new Val[childGenerators.length];
            for (int i = 0; i < vals.length; i++) {
                vals[i] = childGenerators[i].eval(storedValues, childDataSupplier);
            }
            final Val notAValue = ArgTypes.notAValue(vals);
            if (notAValue != null) {
                return notAValue;
            }
            try {
                if (hasZone) {
                    // A value that an origin would be, or a date or a duration that is rounded, where the author
                    // wrote no time zone, is told that an origin must be a constant.
                    if (zoneGuessed && (!(vals[2] instanceof ValString)
                                        || vals[0] instanceof ValDate
                                        || vals[0] instanceof ValDuration
                                        || vals[1] instanceof ValDuration)) {
                        return ValErr.create(function.guessedZone());
                    }
                    // A blank zone gives null.
                    final ZoneId zoneId = UserTimeZoneUtil.dataZone(vals[2]);
                    if (zoneId == null) {
                        return ValNull.INSTANCE;
                    }
                    return function.roundTime(vals[0], vals[1], origin, () -> zoneId, true);
                }
                return function.roundTime(vals[0], vals[1], origin, queryZone, false);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
