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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/// A survey_feed window of time (asked for by the user, 2026-12-01: "only the latest 48 hours", taken as a spread
/// over the feed's whole life, missed what those hours held): every stream of the feed created in it is read. Given
/// as `time_from` and `time_to`, either end left open, or as `latest_hours`, measured back from the feed's newest
/// stream, not from now (seen in eval case 142: measured from now, the latest 48 hours left out the streams at their
/// start).
///
/// @param fromMs        The window's start, in milliseconds, or null for the feed's first stream.
/// @param fromExclusive Whether a stream made at its start is outside it (the latest N hours end at the newest
///                      stream, and are N hours long).
/// @param toMs          Its end, in milliseconds, inclusive, or null for the feed's newest stream.
/// @param said          It in words, e.g. `the 48 hours to 2026-11-24T23:52:00Z`.
/// @param latestHours   The `latest_hours` it was given as, or null for `time_from` and `time_to`.
record SurveyWindow(Long fromMs, boolean fromExclusive, Long toMs, String said, Integer latestHours) {

    /// The window's start.
    static final String TIME_FROM_ARG = "time_from";
    /// The window's end.
    static final String TIME_TO_ARG = "time_to";
    /// The window as the latest hours before the feed's newest stream.
    static final String LATEST_HOURS_ARG = "latest_hours";
    /// The most of a window's streams one call reads: a call reads as many as its time allows, up to this many, and
    /// the next call reads on from there (asked for by the user, 2026-12-03: a 24-hour window of 1,000 streams was
    /// read 100 a call).
    static final int STREAMS_A_CALL = 1_000;
    /// The most of a window's streams read without asking: a window of more is put to the user first, as reading it
    /// may take several calls.
    static final int ASKED_ABOVE = 100;
    /// The most hours `latest_hours` takes: ten years.
    static final int MOST_HOURS = 24 * 366 * 10;
    // The keys of a window's kept ends ([#ends()]) and of its key ([#key()]): kept in the build's record, so not
    // the arguments' names.
    private static final String FROM = "from";
    private static final String TO = "to";
    private static final String FROM_EXCLUSIVE = "from_exclusive";
    private static final String SAID = "said";

    /// The window the arguments give, checked.
    ///
    /// @param from        `time_from`, or null.
    /// @param to          `time_to`, or null.
    /// @param latestHours `latest_hours`, or null.
    /// @param newestMs    Finds the create time of the feed's newest stream (for `latest_hours`), or null when the
    ///                    feed has none.
    /// @return The window; null when none is given.
    /// @throws ToolRefusal when `latest_hours` is given with `time_from` or `time_to`, a time isn't an ISO time,
    ///                     or `time_from` isn't before `time_to`.
    static SurveyWindow of(final String from,
                           final String to,
                           final Integer latestHours,
                           final Supplier<Long> newestMs) {
        final boolean range = NullSafe.isNonBlankString(from) || NullSafe.isNonBlankString(to);
        if (latestHours != null && range) {
            throw new ToolRefusal("Give " + LATEST_HOURS_ARG + ", or " + TIME_FROM_ARG + " and " + TIME_TO_ARG
                                  + ", not both: each is a window of time");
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
                ? ProcessorFilterWrites.isoMs(from, TIME_FROM_ARG)
                : null;
        final Long toMs = NullSafe.isNonBlankString(to)
                ? ProcessorFilterWrites.isoMs(to, TIME_TO_ARG)
                : null;
        if (fromMs != null && toMs != null && fromMs >= toMs) {
            throw new ToolRefusal(fromMs.equals(toMs)
                    ? "The window from " + from + " to " + to + " is empty: give a " + TIME_TO_ARG + " after "
                      + TIME_FROM_ARG
                    : TIME_FROM_ARG + " (" + from + ") is after " + TIME_TO_ARG + " (" + to + "): give the window's "
                      + "start as " + TIME_FROM_ARG + " and its end as " + TIME_TO_ARG);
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
        return FROM + "=" + (fromMs == null
                ? ""
                : FeedSampling.iso(fromMs)) + ";" + TO + "=" + (toMs == null
                ? ""
                : FeedSampling.iso(toMs));
    }

    /// The window with its end fixed where it was open: a window from a time (`time_from`), to the newest stream
    /// created in it now. A window the user agrees to survey over several calls is fixed so, and kept with their
    /// go-ahead ([#ends()]): its later calls read the streams they agreed to, not those arriving since.
    ///
    /// @param newestMs The create time of the newest stream created in the window now.
    /// @return The window, its end fixed; this window where its end is given (or measured, as `latest_hours`'s).
    SurveyWindow fixedTo(final long newestMs) {
        if (toMs != null) {
            return this;
        }
        return new SurveyWindow(fromMs, fromExclusive, newestMs, fromMs == null
                ? "the streams to " + FeedSampling.iso(newestMs)
                : FeedSampling.iso(fromMs) + " to " + FeedSampling.iso(newestMs), latestHours);
    }

    /// @return The window's ends and words, as kept with the user's go-ahead ([BuildRecords#rememberWindowGoAhead]):
    /// `from` and `to` (ISO times, or null for open), `from_exclusive` and `said`.
    Map<String, Object> ends() {
        final Map<String, Object> ends = new LinkedHashMap<>();
        ends.put(FROM, fromMs == null
                ? null
                : FeedSampling.iso(fromMs));
        ends.put(FROM_EXCLUSIVE, fromExclusive);
        ends.put(TO, toMs == null
                ? null
                : FeedSampling.iso(toMs));
        ends.put(SAID, said);
        return ends;
    }

    /// The window at the ends kept with the user's go-ahead: a multi-call `latest_hours` window measured from the
    /// newest stream when they agreed, not slid on to the newest now (seen in the live-data review, 2026-12-02:
    /// re-measured at each call, the oldest streams not read yet fell out of it, and it was still said covered).
    ///
    /// @param ends The ends kept ([#ends()]).
    /// @return This window at those ends; this window as it is where they don't parse.
    SurveyWindow at(final Map<String, Object> ends) {
        try {
            final Long from = ends.get(FROM) == null
                    ? null
                    : Instant.parse(String.valueOf(ends.get(FROM))).toEpochMilli();
            final Long to = ends.get(TO) == null
                    ? null
                    : Instant.parse(String.valueOf(ends.get(TO))).toEpochMilli();
            return new SurveyWindow(from, Boolean.TRUE.equals(ends.get(FROM_EXCLUSIVE)), to,
                    NullSafe.nonBlankStringElse(NullSafe.get(ends.get(SAID), String::valueOf), said), latestHours);
        } catch (final RuntimeException e) {
            return this;
        }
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
