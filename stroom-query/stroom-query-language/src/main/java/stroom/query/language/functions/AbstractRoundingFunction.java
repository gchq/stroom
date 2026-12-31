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
import stroom.query.language.functions.TimeRounder.Origin;
import stroom.query.language.functions.ref.StoredValues;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.ParseException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.util.function.Supplier;

/// The shared part of `floor`, `ceiling` and `round`. What they do depends on their second argument. With none, or
/// a number of decimal places, they round numbers. With a duration or period they round dates and durations to
/// multiples of it, counted from an optional origin in an optional time zone. The time zone is the last argument and
/// is told from an origin by its type: a zone is text, and an origin is a date or a datetime, so
/// `floor(Time, P1D, 'UTC')` has a zone and no origin.
abstract class AbstractRoundingFunction extends AbstractManyChildFunction {

    static final String ROUND_SUB_CATEGORY = "Rounding";
    private static final int BY_POS = 1;
    // Ten to the power of any more than this is infinite.
    private static final int MAX_PRECISION = 308;
    private static final int ORIGIN_POS = 2;
    private static final int ZONE_POS = 3;
    private static final int NO_ZONE = -1;

    private final ExpressionContext expressionContext;

    AbstractRoundingFunction(final ExpressionContext expressionContext, final String name) {
        super(name, 1, 4);
        this.expressionContext = expressionContext;
    }

    @Override
    public void setParams(final Param[] params) throws ParseException {
        super.setParams(params);

        // Report what can be seen to be wrong now, rather than as an error in every row. The values of query
        // parameters aren't known until later.
        try {
            if (params.length > BY_POS) {
                if (ConstantParam.isPerRow(params[BY_POS])) {
                    throw new IllegalArgumentException(
                            "Second argument of '" + name + "' is expected to be a numeric or time period precision");
                } else if (params[BY_POS] instanceof Val) {
                    final Param originParam = getOriginParam();
                    createRounder(originParam instanceof Val
                            ? originParam
                            : null);
                }
            }
            final int zonePos = getZonePos();
            if (params.length > ORIGIN_POS && zonePos != ORIGIN_POS && ConstantParam.isPerRow(params[ORIGIN_POS])) {
                throw new IllegalArgumentException("Invalid origin: " + params[ORIGIN_POS] + " - "
                                                   + ConstantParam.whyNotConstant(params[ORIGIN_POS]));
            }
            if (zonePos != NO_ZONE && params[BY_POS] instanceof ValDuration) {
                throw new IllegalArgumentException(zoneWithDuration());
            }
            if (zonePos != NO_ZONE && params[0] instanceof final Val constant) {
                // A constant date or duration beside a time zone is refused now, as it is by the calendar functions.
                final String refusal = zoneWithoutClock(constant, name);
                if (refusal != null) {
                    throw new IllegalArgumentException(refusal);
                }
            }
            if (zonePos != NO_ZONE && params[zonePos] instanceof Val) {
                // A zone that is written is in one of the three forms of a zone.
                final String refusal = zoneRefusal(zonePos);
                if (refusal != null) {
                    throw new IllegalArgumentException(refusal);
                }
            }
        } catch (final IllegalArgumentException | DateTimeException e) {
            throw new ParseException(e.getMessage(), 0);
        }
    }

    @Override
    protected Generator createGenerator(final Generator[] childGenerators) {
        Rounder rounder;
        try {
            rounder = createRounder(getOriginParam());
        } catch (final IllegalArgumentException | DateTimeException e) {
            final ValErr valErr = ValErr.create(e.getMessage());
            rounder = (val, zone) -> valErr;
        }
        final Supplier<ZoneId> queryZone = new QueryZone(expressionContext);
        // The value of a query parameter is known by now, so whether the third argument is a zone is too.
        final int zonePos = getZonePos();
        if (zonePos == NO_ZONE) {
            return new Gen(new Generator[]{childGenerators[0]}, rounder, queryZone, name);
        }
        final Val by = ConstantParam.getValue(params[BY_POS]);
        if (by instanceof ValDuration) {
            return new StaticValueGen(ValErr.create(zoneWithDuration()));
        }
        // A time zone that is a constant, or a query parameter, is written by the query's author, so is in one of the
        // three forms of a zone. One from a field is data, and is read more widely for each row.
        final String refusal = zoneRefusal(zonePos);
        if (refusal != null) {
            return new StaticValueGen(ValErr.create(refusal));
        }
        return new Gen(new Generator[]{childGenerators[0], childGenerators[zonePos]}, rounder, queryZone, name);
    }

    private Param getOriginParam() {
        return params.length > ORIGIN_POS && getZonePos() != ORIGIN_POS
                ? params[ORIGIN_POS]
                : null;
    }

    // The position of the time zone, which is the last argument. With three arguments the third is a zone if it is
    // text, and else an origin. An origin is a constant, so a third argument that is worked out for each row is a
    // zone too.
    private int getZonePos() {
        if (params.length > ZONE_POS) {
            return ZONE_POS;
        } else if (params.length > ORIGIN_POS
                   && (ConstantParam.isPerRow(params[ORIGIN_POS])
                       || ConstantParam.getValue(params[ORIGIN_POS]) instanceof ValString)) {
            return ORIGIN_POS;
        }
        return NO_ZONE;
    }

    // Why a time zone that is written is refused, or null if it is not. Text in the third place is a time zone, so
    // the text of a date there is told how to be an origin.
    private String zoneRefusal(final int zonePos) {
        final String refusal = UserTimeZoneUtil.writtenZoneRefusal(params[zonePos]);
        if (refusal != null && zonePos == ORIGIN_POS) {
            final String text = ConstantParam.getValue(params[zonePos]).toString().strip();
            if (!text.isEmpty() && Character.isDigit(text.charAt(0))) {
                return "The third argument of '" + name + "' is text, so is a time zone, which '" + text
                       + "' is not. An origin is a date or a datetime. Cast it, as in toDateTime(x)";
            }
        }
        return refusal;
    }

    private String zoneWithDuration() {
        return "'" + name + "' reads no clock when it rounds by a duration, so a time zone could never apply. "
               + "Leave the time zone out, or round by a period, as P1D";
    }

    // Why a time zone can't apply to a value that is rounded: a date and a duration have none. Null if it can.
    private static String zoneWithoutClock(final Val val, final String name) {
        if (val instanceof ValDate) {
            return "A date has no time zone, so '" + name + "' takes none with one. Leave the time zone out";
        } else if (val instanceof ValDuration) {
            return "A duration has no time zone, so '" + name + "' takes none with one. Leave the time zone out";
        }
        return null;
    }

    private Rounder createRounder(final Param originParam) {
        if (params.length <= BY_POS) {
            return createNumberRounder(null);
        }
        final Param param = params[BY_POS];
        final Val val = ConstantParam.getValue(param);
        if (val == null) {
            throw new IllegalArgumentException("Invalid second argument of '" + name + "': " + param + " - "
                                               + ConstantParam.whyNotConstant(param));
        }
        final Val by = val;
        if (by instanceof ValString) {
            throw new IllegalArgumentException("The second argument of '" + name + "' is text, which is not a number "
                                               + "of decimal places, a duration or a period. Cast it, as in "
                                               + "toDuration(x)");
        } else if (by instanceof ValDuration || by instanceof ValPeriod) {
            return createTimeRounder(by, originParam);
        }
        if (params.length > ORIGIN_POS) {
            throw new IllegalArgumentException("'" + name + "' can only have an origin and time zone if its second "
                                               + "argument is a duration or period");
        }
        if (by instanceof ValDateTime) {
            throw new IllegalArgumentException("Second argument of '" + name + "' can't be a date");
        }
        final Integer precision = by.type().isNumber() && by.toDouble() == Math.rint(by.toDouble())
                ? by.toInteger()
                : null;
        if (precision == null || precision <= 0) {
            throw new IllegalArgumentException(
                    "Precision argument of '" + name + "' must be positive number if specified");
        }
        if (precision > MAX_PRECISION) {
            throw new IllegalArgumentException("Precision argument of '" + name + "' is too large");
        }
        return createNumberRounder((double) precision);
    }

    private Rounder createTimeRounder(final Val by, final Param originParam) {
        final Origin origin = ConstantParam.getOrigin(originParam);
        final TimeRounder timeRounder = by instanceof final ValPeriod period
                ? TimeRounder.ofPeriod(getMode(), period.toPeriod(), origin)
                : TimeRounder.ofDuration(getMode(), toDuration(by), origin);
        return (val, zone) -> timeRounder.round(val, zone, zone.get());
    }

    private static Duration toDuration(final Val by) {
        return ((ValDuration) by).toDuration();
    }

    private Rounder createNumberRounder(final Double decimalPlaces) {
        final RoundCalculator calculator = createCalculator(decimalPlaces);
        // A date or duration is rounded to a whole millisecond, which it is already unless it has a part of one.
        final TimeRounder toMillis = TimeRounder.ofDuration(getMode(), Duration.ofMillis(1), null);
        return (val, zone) -> {
            if (Type.PERIOD.equals(val.type())) {
                return ValErr.create("Can't round a period");
            }
            if (val instanceof ValDateTime || val instanceof ValDuration) {
                return toMillis.round(val, zone, zone.get());
            }
            // A number keeps its type, as in Kusto and SQL. A whole number is whole already.
            if (val instanceof ValLong || val instanceof ValInteger || val instanceof ValShort
                || val instanceof ValByte) {
                return ValLong.create(val.toLong());
            } else if (val instanceof final ValDecimal decimal) {
                return roundDecimal(decimal.getValue(), decimalPlaces == null
                        ? 0
                        : decimalPlaces.intValue());
            } else if (val instanceof ValDate) {
                // A day is whole already.
                return val;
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

    /// Gets which multiple of a duration or period to round to.
    ///
    /// @return The mode.
    abstract Mode getMode();


    // --------------------------------------------------------------------------------


    private interface Rounder {

        Val round(Val val, Supplier<ZoneId> zone);
    }


    // --------------------------------------------------------------------------------


    // Has the value to round and, if there is one, the time zone.
    private static final class Gen extends AbstractManyChildGenerator {

        private final Rounder rounder;
        private final Supplier<ZoneId> queryZone;
        private final String name;

        Gen(final Generator[] childGenerators,
            final Rounder rounder,
            final Supplier<ZoneId> queryZone,
            final String name) {
            super(childGenerators);
            this.rounder = rounder;
            this.queryZone = queryZone;
            this.name = name;
        }

        @Override
        public Val eval(final StoredValues storedValues, final Supplier<ChildData> childDataSupplier) {
            final Val val = childGenerators[0].eval(storedValues, childDataSupplier);
            try {
                if (childGenerators.length > 1) {
                    final Val zone = childGenerators[1].eval(storedValues, childDataSupplier);
                    final Val notAValue = ArgTypes.notAValue(val, zone);
                    if (notAValue != null) {
                        return notAValue;
                    }
                    // A blank zone gives null, and a date has no zone.
                    final ZoneId zoneId = UserTimeZoneUtil.dataZone(zone);
                    if (zoneId == null) {
                        return ValNull.INSTANCE;
                    }
                    final String refusal = zoneWithoutClock(val, name);
                    if (refusal != null) {
                        return ValErr.create(refusal);
                    }
                    return rounder.round(val, () -> zoneId);
                }
                if (!val.type().isValue()) {
                    return val;
                }
                return rounder.round(val, queryZone);
            } catch (final RuntimeException e) {
                return ValErr.create(e.getMessage());
            }
        }
    }
}
