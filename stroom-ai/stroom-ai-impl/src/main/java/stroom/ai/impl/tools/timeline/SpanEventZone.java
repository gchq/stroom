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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.time.UserTimeZones;
import stroom.util.shared.NullSafe;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/// The zone the times of a bar's events are shown in, in the chat's table of them ([SpanEventsView]): the chart's own
/// (asked for by the user 2026-11-29: the table's times as the chart's, else UTC, saying so). A chart's title says its
/// zone as an offset (`UTC`, `GMT +11:00`, or `GMT +10:00 / +11:00` across a change of clocks), or, in an older
/// Stroom's, as a zone id (`times in Australia/Canberra`). Where it gives offsets, the user's own zone (their Stroom
/// time zone preference) is used if it has those offsets at the events' times, as the chart was most likely drawn in
/// it; else a single offset is used as it is; else (offsets across a change of clocks, of a zone that isn't known
/// here) the times are in UTC, saying why.
///
/// @param zone  The zone the times are shown in.
/// @param label The zone as the table's heading says it: as the chart says it, or `UTC`.
/// @param note  Why the times are in UTC though the chart's aren't, or it doesn't say a zone; null where they are
///              the chart's.
public record SpanEventZone(ZoneId zone, String label, String note) {

    /// What the table says where the chart doesn't say its zone.
    public static final String NO_ZONE = "The chart doesn't say its time zone, so times are in UTC.";

    private static final String UTC = "UTC";
    private static final String GMT = "GMT ";
    private static final String TIMES_IN = "times in ";

    /// @param chartZone The zone the chart's title says its times are in (e.g. `UTC`, `GMT +11:00`,
    ///                  `GMT +10:00 / +11:00`, `Australia/Canberra`), or null/blank where it doesn't say.
    /// @param preferred The user's own zone, or null where it isn't known.
    /// @param times     The times to be shown.
    /// @return The zone to show them in.
    public static SpanEventZone of(final String chartZone, final ZoneId preferred, final Collection<Instant> times) {
        String text = NullSafe.trim(chartZone);
        if (text.regionMatches(true, 0, TIMES_IN, 0, TIMES_IN.length())) {
            text = text.substring(TIMES_IN.length()).strip();
        }
        if (text.isEmpty()) {
            return new SpanEventZone(ZoneOffset.UTC, UTC, NO_ZONE);
        } else if (UTC.equalsIgnoreCase(text) || "GMT".equalsIgnoreCase(text) || "Z".equals(text)) {
            return new SpanEventZone(ZoneOffset.UTC, UTC, null);
        } else if (!text.startsWith(GMT)) {
            // A zone id or an offset, as an older Stroom's charts named it.
            final String label = text;
            return UserTimeZones.parse(text)
                    .map(zone -> new SpanEventZone(zone, label, null))
                    .orElseGet(() -> new SpanEventZone(ZoneOffset.UTC, UTC, unknown(label)));
        }
        final Optional<List<ZoneOffset>> offsets = offsets(text.substring(GMT.length()));
        if (offsets.isEmpty()) {
            return new SpanEventZone(ZoneOffset.UTC, UTC, unknown(text));
        } else if (preferred != null && fits(preferred, offsets.get(), times)) {
            return new SpanEventZone(preferred, text, null);
        } else if (offsets.get().size() == 1) {
            return new SpanEventZone(offsets.get().getFirst(), text, null);
        }
        return new SpanEventZone(ZoneOffset.UTC, UTC, "The chart's times are in " + text + ", across a change of "
                                                      + "clocks in a time zone that isn't known here, so times are "
                                                      + "in UTC.");
    }

    // The offsets a chart's zone names after its GMT, e.g. `+10:00 / +11:00`, or empty if any isn't one.
    private static Optional<List<ZoneOffset>> offsets(final String text) {
        final List<ZoneOffset> offsets = new ArrayList<>();
        for (final String part : text.split("/")) {
            try {
                offsets.add(ZoneOffset.of(part.strip()));
            } catch (final DateTimeException e) {
                return Optional.empty();
            }
        }
        return Optional.of(offsets);
    }

    // True if a zone has one of the offsets at each of the times.
    private static boolean fits(final ZoneId zone, final List<ZoneOffset> offsets, final Collection<Instant> times) {
        return times.stream().allMatch(time -> offsets.contains(zone.getRules().getOffset(time)));
    }

    private static String unknown(final String text) {
        return "The chart's time zone '" + text + "' isn't one known here, so times are in UTC.";
    }
}
