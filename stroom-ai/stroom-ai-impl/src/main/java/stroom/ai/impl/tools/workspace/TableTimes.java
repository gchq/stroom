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

import stroom.ai.impl.tools.time.ToolTimeZone;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/// The times the table tool's result shows: a cell that is an instant in UTC (ISO 8601 ending `Z`, as a
/// timeline's tables and Stroom write them; a group's key, or the min or max of such cells, too) shown in the call's
/// zone (the user's by default), with its offset, the zone said once; the file keeps them as written (chat 200,
/// 2026-11-29: a timeline's first and last times were reported in UTC to a user in Australia/Sydney). Anything else,
/// a time with an offset of its own among them, is shown as it is.
final class TableTimes {

    // An instant in UTC: a date, a time to the minute at least, and Z.
    private static final Pattern UTC_INSTANT = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?Z");

    private final ToolTimeZone zone;
    private Long first;
    private Long last;

    /// @param zone The zone the result shows its times in.
    TableTimes(final ToolTimeZone zone) {
        this.zone = zone;
    }

    /// @param cells A row's cells.
    /// @return Them as the result shows them: each instant in UTC in the zone, the rest as they are.
    List<String> shown(final List<String> cells) {
        if (zone.isUtc()) {
            return cells;
        }
        final List<String> shown = new ArrayList<>(cells.size());
        for (final String cell : cells) {
            shown.add(shown(cell));
        }
        return shown;
    }

    /// @param cell A cell.
    /// @return It as the result shows it: an instant in UTC in the zone, e.g. `2026-10-01T09:45:00+10:00` for
    /// `2026-09-30T23:45:00Z` in Australia/Sydney; anything else as it is.
    String shown(final String cell) {
        if (zone.isUtc() || cell == null || !UTC_INSTANT.matcher(cell).matches()) {
            return cell;
        }
        final Instant instant;
        try {
            instant = Instant.parse(cell.length() == "yyyy-MM-ddTHH:mmZ".length()
                    ? cell.substring(0, cell.length() - 1) + ":00Z"
                    : cell);
        } catch (final DateTimeParseException e) {
            return cell;
        }
        final long ms = instant.toEpochMilli();
        first = first == null
                ? ms
                : Math.min(first, ms);
        last = last == null
                ? ms
                : Math.max(last, ms);
        return zone.format(instant);
    }

    /// @return What the result says of the times it showed in the zone, e.g. "Times (UTC in the file) are shown in
    /// Australia/Sydney (+10:00 to +11:00), the user's device's time zone."; empty where it showed none.
    String said() {
        if (first == null) {
            return "";
        }
        return "Times (UTC in the file) are shown " + zone.stated(first, last).substring("Times are ".length());
    }
}
