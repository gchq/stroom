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
import stroom.query.language.types.TextReader;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.format.DateTimeParseException;

/// The shared part of `floorTime`, `ceilingTime` and `roundTime`, which move a time onto a
/// multiple of a duration or period given as their second argument.
///
/// Multiples are counted from an origin given as their third argument, or from midnight on 1 January 1970 in
/// the query's time zone, not in UTC, so a duration of a day starts at local midnight just as `floorDay` does.
///
/// The duration is read and checked once, when the generator is created, rather than for every
/// row. A bad duration still gives an error value in every row, as it always has, because an
/// error value is how a function reports a problem with its arguments.
abstract class AbstractRoundTimeToDuration extends AbstractRoundDateTime {

    private static final String DURATION_PARAM_NAME = "duration";

    /// @param expressionContext the context, which supplies the query's time zone
    /// @param name              the name the function was called by
    AbstractRoundTimeToDuration(final ExpressionContext expressionContext, final String name) {
        super(expressionContext, name, 2, 3);
    }

    @Override
    protected DateTimeAdjuster getAdjuster() {
        try {
            final TimeRounder timeRounder = createTimeRounder();
            return timeRounder::round;
        } catch (final IllegalArgumentException e) {
            return zonedDateTime -> {
                throw e;
            };
        }
    }

    /// Gets which multiple of the duration to move a time to.
    ///
    /// @return The mode.
    abstract Mode getMode();

    private TimeRounder createTimeRounder() {
        final Param param = params[1];
        final Val val = ConstantParam.getValue(param);
        if (val == null) {
            throw new IllegalArgumentException(
                    "Invalid " + DURATION_PARAM_NAME + ": " + param + " - " + ConstantParam.whyNotConstant(param));
        }
        final Origin origin = ConstantParam.getOrigin(params.length > 2
                ? params[2]
                : null);
        if (val instanceof final ValPeriod period) {
            return TimeRounder.ofPeriod(getMode(), period.toPeriod(), origin);
        } else if (val instanceof final ValDuration duration) {
            return TimeRounder.ofDuration(getMode(), duration.toDuration(), origin);
        }
        throw new IllegalArgumentException("Invalid " + DURATION_PARAM_NAME + ": " + val + " - it must be a "
                                           + "duration or a period" + (val instanceof ValString
                ? ". Cast text, as in toDuration(x)"
                : ""));
    }
}
