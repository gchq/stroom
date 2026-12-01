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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.sample.FeedSampling;
import stroom.meta.shared.MetaFields;
import stroom.query.api.ExpressionOperator;
import stroom.query.api.ExpressionOperator.Op;
import stroom.query.api.ExpressionTerm.Condition;
import stroom.util.shared.NullSafe;

import java.time.Duration;
import java.util.function.Supplier;

/// A survey_feed window of time (asked for by the user, 2026-12-01: "only the latest 48 hours", taken as a spread
/// over the feed's whole life, missed what those hours held): every stream of the feed created in it is read. Given
/// as `from` and `to`, either end left open, or as `latest_hours`, measured back from the feed's newest stream, not
/// from now (seen in eval case 142: measured from now, the latest 48 hours left out the streams at their start).
///
/// @param fromMs        The window's start, in milliseconds, or null for the feed's first stream.
/// @param fromExclusive Whether a stream made at its start is outside it (the latest N hours end at the newest
///                      stream, and are N hours long).
/// @param toMs          Its end, in milliseconds, inclusive, or null for the feed's newest stream.
/// @param said          It in words, e.g. `the 48 hours to 2026-11-24T23:52:00Z`.
/// @param latestHours   The `latest_hours` it was given as, or null for `from` and `to`.
record SurveyWindow(Long fromMs, boolean fromExclusive, Long toMs, String said, Integer latestHours) {

    /// The window's start.
    static final String FROM_ARG = "from";
    /// The window's end.
    static final String TO_ARG = "to";
    /// The window as the latest hours before the feed's newest stream.
    static final String LATEST_HOURS_ARG = "latest_hours";
    /// The most of a window's streams one call reads (the most `max_streams` takes): more are read over several
    /// calls, which the user confirms first.
    static final int STREAMS_A_CALL = 100;
    /// The most streams a window may hold: more is a narrower window's.
    static final int MOST_STREAMS = 5_000;
    /// The most hours `latest_hours` takes: ten years.
    static final int MOST_HOURS = 24 * 366 * 10;

    /// The window the arguments give, checked.
    ///
    /// @param from        `from`, or null.
    /// @param to          `to`, or null.
    /// @param latestHours `latest_hours`, or null.
    /// @param newestMs    Finds the create time of the feed's newest stream (for `latest_hours`), or null when the
    ///                    feed has none.
    /// @return The window; null when none is given.
    /// @throws ToolRefusal when `latest_hours` is given with `from` or `to`, a time isn't an ISO time, or `from`
    ///                     isn't before `to`.
    static SurveyWindow of(final String from,
                           final String to,
                           final Integer latestHours,
                           final Supplier<Long> newestMs) {
        final boolean range = NullSafe.isNonBlankString(from) || NullSafe.isNonBlankString(to);
        if (latestHours != null && range) {
            throw new ToolRefusal("Give " + LATEST_HOURS_ARG + ", or " + FROM_ARG + " and " + TO_ARG + ", not both: "
                                  + "each is a window of time");
        }
        if (latestHours != null) {
            final Long newest = newestMs.get();
            if (newest == null) {
                return new SurveyWindow(null, false, null, "the latest " + latestHours + " hours", latestHours);
            }
            return new SurveyWindow(newest - Duration.ofHours(latestHours).toMillis(), true, newest,
                    "the " + latestHours + " hours to the newest stream (" + FeedSampling.iso(newest) + ")",
                    latestHours);
        }
        if (!range) {
            return null;
        }
        final Long fromMs = NullSafe.isNonBlankString(from)
                ? ProcessorFilterWrites.isoMs(from, FROM_ARG)
                : null;
        final Long toMs = NullSafe.isNonBlankString(to)
                ? ProcessorFilterWrites.isoMs(to, TO_ARG)
                : null;
        if (fromMs != null && toMs != null && fromMs >= toMs) {
            throw new ToolRefusal(fromMs.equals(toMs)
                    ? "The window from " + from + " to " + to + " is empty: give a " + TO_ARG + " after "
                      + FROM_ARG
                    : FROM_ARG + " (" + from + ") is after " + TO_ARG + " (" + to + "): give the window's start "
                      + "as " + FROM_ARG + " and its end as " + TO_ARG);
        }
        return new SurveyWindow(fromMs, false, toMs, fromMs == null
                ? "the streams to " + FeedSampling.iso(toMs)
                : toMs == null
                        ? "the streams from " + FeedSampling.iso(fromMs)
                        : FeedSampling.iso(fromMs) + " to " + FeedSampling.iso(toMs), null);
    }

    /// The window as the user was asked about it, to tell whether a later call's is the same: the latest hours
    /// (however the newest stream has moved since), or the ends given.
    ///
    /// @return E.g. `latest_hours=48`, or `from=2026-11-23T07:00:00.000Z;to=` for a window open at its end.
    String key() {
        if (latestHours != null) {
            return LATEST_HOURS_ARG + "=" + latestHours;
        }
        return FROM_ARG + "=" + (fromMs == null
                ? ""
                : FeedSampling.iso(fromMs)) + ";" + TO_ARG + "=" + (toMs == null
                ? ""
                : FeedSampling.iso(toMs));
    }

    /// @param terms The feed's streams of the type surveyed.
    /// @return Those created in the window, deleted ones left out.
    ExpressionOperator terms(final ExpressionOperator terms) {
        final ExpressionOperator.Builder builder = ExpressionOperator.builder().op(Op.AND)
                .addOperator(terms)
                .addOperator(FeedSampling.notDeleted());
        if (fromMs != null) {
            builder.addDateTerm(MetaFields.CREATE_TIME, fromExclusive
                    ? Condition.GREATER_THAN
                    : Condition.GREATER_THAN_OR_EQUAL_TO, FeedSampling.iso(fromMs));
        }
        if (toMs != null) {
            builder.addDateTerm(MetaFields.CREATE_TIME, Condition.LESS_THAN_OR_EQUAL_TO, FeedSampling.iso(toMs));
        }
        return builder.build();
    }
}
