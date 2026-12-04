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

package stroom.ai.impl.tools.workspace;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.List;

/// The note a chart's title ends with: the range of time it shows and the zone its times are in, as an offset
/// (asked for by the user 2026-11-29, in place of "times in <zone>"), e.g. `2026-10-23 00:00 – 2026-10-31 00:00
/// (UTC)`, `2026-11-02 09:00 – 2026-11-02 17:30 (GMT +11:00)`; a range over a change of offset (daylight saving)
/// names each, `(GMT +10:00 / +11:00)`.
public final class ChartTimeRange {

    /// Between the range's start and its end.
    public static final String DASH = " – ";

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String GMT = "GMT ";
    private static final String UTC = "UTC";

    private ChartTimeRange() {
        // Static only.
    }

    /// @param fromMs Its start, in epoch milliseconds.
    /// @param toMs   Its end.
    /// @param zone   The zone its times are in.
    /// @return The range, its dates always and its times to the minute, in the zone, then the zone: `(UTC)` for UTC
    /// itself, else its offset at the start, and at each change within the range, e.g. `(GMT +10:00 / +11:00)`.
    public static String text(final long fromMs, final long toMs, final ZoneId zone) {
        final long to = Math.max(fromMs, toMs);
        return TIME.format(Instant.ofEpochMilli(fromMs).atZone(zone)) + DASH
               + TIME.format(Instant.ofEpochMilli(to).atZone(zone)) + " (" + zoneText(fromMs, to, zone) + ")";
    }

    /// @param fromMs A range's start.
    /// @param toMs   Its end.
    /// @param zone   A zone.
    /// @return `UTC` for UTC itself (`UTC`, `Z`, a zone of no offset ever), else `GMT` and its offsets over the
    /// range, e.g. `GMT +11:00`, `GMT -05:00 / -04:00`.
    static String zoneText(final long fromMs, final long toMs, final ZoneId zone) {
        final ZoneId normalised = zone.normalized();
        if (normalised instanceof final ZoneOffset offset && offset.getTotalSeconds() == 0) {
            return UTC;
        }
        final ZoneRules rules = zone.getRules();
        final List<String> offsets = new ArrayList<>();
        offsets.add(offset(rules.getOffset(Instant.ofEpochMilli(fromMs))));
        ZoneOffsetTransition next = rules.nextTransition(Instant.ofEpochMilli(fromMs));
        while (next != null && next.getInstant().toEpochMilli() <= toMs) {
            final String after = offset(next.getOffsetAfter());
            if (!offsets.getLast().equals(after)) {
                offsets.add(after);
            }
            next = rules.nextTransition(next.getInstant());
        }
        return GMT + String.join(" / ", offsets);
    }

    // An offset as +HH:MM, UTC's too.
    private static String offset(final ZoneOffset offset) {
        return offset.getTotalSeconds() == 0
                ? "+00:00"
                : offset.getId();
    }
}
