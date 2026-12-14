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

package stroom.ai.impl.tools.time;

import stroom.query.api.DateTimeSettings;
import stroom.query.api.TimeRange;
import stroom.query.api.UserTimeZone;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/// The time zone a tool call's times are in ([UserTimeZones] resolves it): what `day()` and a time without an
/// offset mean in a query, and the zone its result's times are shown in. Every result that has times says which
/// zone they are in ([#stated()]), so the agent and the user can notice a mismatch.
///
/// @param zone   The zone.
/// @param source Where it came from.
/// @param note   Why it isn't the zone asked for (e.g. the user's device's zone isn't known over MCP), or null.
public record ToolTimeZone(ZoneId zone, Source source, String note) {

    /// UTC, as given by the caller.
    public static final ToolTimeZone UTC = new ToolTimeZone(ZoneOffset.UTC, Source.GIVEN, null);

    /// How a query's results give their times: ISO 8601 with the zone's offset (`Z` in UTC), as Stroom writes them
    /// in UTC. Not the user's own date pattern, which may not be one the agent and the table tool can read.
    public static final String DATE_TIME_PATTERN = "yyyy-MM-dd'T'HH:mm:ss.SSSXXX";

    // The most changes of clocks followed in a period: past them its offsets are each said once anyway.
    private static final int MAX_OFFSETS_SAID = 8;
    private static final DateTimeFormatter ISO_SECONDS = DateTimeFormatter.ISO_OFFSET_DATE_TIME;
    private static final DateTimeFormatter IN_ZONE = DateTimeFormatter.ofPattern(DATE_TIME_PATTERN, Locale.ROOT);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);
    // A time as Stroom writes a date field's value in UTC, e.g. 2026-11-20T14:00:00.000Z.
    private static final Pattern STROOM_UTC_TIME = Pattern.compile(
            "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z");

    /// @param zone   The zone.
    /// @param source Where it came from.
    /// @param note   Why it isn't the zone asked for, or null.
    public ToolTimeZone {
        Objects.requireNonNull(zone, "zone");
        Objects.requireNonNull(source, "source");
        zone = zone.normalized() instanceof final ZoneOffset offset && offset.getTotalSeconds() == 0
                ? ZoneOffset.UTC
                : zone;
    }

    /// @return True if the zone is UTC.
    public boolean isUtc() {
        return ZoneOffset.UTC.equals(zone);
    }

    /// @return The zone's id: `UTC`, a region (e.g. `Australia/Canberra`) or an offset (e.g. `+11:00`).
    public String id() {
        return isUtc()
                ? "UTC"
                : zone.getId();
    }

    /// @return The zone's offset from UTC now, e.g. `+11:00`.
    public String offsetNow() {
        return offsetId(zone.getRules().getOffset(Instant.now()));
    }

    /// The zone as shown where the times it is said of aren't known: a region's offset is the one it has now, which
    /// may not be the times' own (e.g. a September time in Sydney is +10:00 while November's is +11:00).
    ///
    /// @return `UTC`, an offset, or a region with its offset now, e.g. `Australia/Canberra (+11:00 now)`.
    public String label() {
        if (isUtc()) {
            return "UTC";
        }
        return zone instanceof ZoneOffset
                ? zone.getId()
                : zone.getId() + " (" + offsetNow() + " now)";
    }

    /// The zone as shown for times of a period, e.g. a result's times or a query's window.
    ///
    /// @param fromMs The period's start, in epoch milliseconds.
    /// @param toMs   Its end, in epoch milliseconds (before the start reads as the start).
    /// @return `UTC`, an offset, or a region with its offset in the period, e.g. `Australia/Canberra (+10:00)`, or
    /// its offsets across a change of clocks, e.g. `Australia/Canberra (+10:00 to +11:00)`.
    public String label(final long fromMs, final long toMs) {
        if (isUtc()) {
            return "UTC";
        }
        return zone instanceof ZoneOffset
                ? zone.getId()
                : zone.getId() + " (" + offsets(fromMs, toMs) + ")";
    }

    /// @param fromMs The period's start, in epoch milliseconds.
    /// @param toMs   Its end, in epoch milliseconds (before the start reads as the start).
    /// @return The zone's offsets in the period, in the order they apply: one (`+10:00`), two across one change of
    /// clocks (`+10:00 to +11:00`), or each offset once across more changes (`+10:00 and +11:00`).
    public String offsets(final long fromMs, final long toMs) {
        final ZoneRules rules = zone.getRules();
        final Instant from = Instant.ofEpochMilli(fromMs);
        final Instant to = Instant.ofEpochMilli(Math.max(fromMs, toMs));
        final List<String> applied = new ArrayList<>();
        applied.add(offsetId(rules.getOffset(from)));
        ZoneOffsetTransition transition = rules.nextTransition(from);
        while (transition != null && !transition.getInstant().isAfter(to) && applied.size() <= MAX_OFFSETS_SAID) {
            final String after = offsetId(transition.getOffsetAfter());
            if (!after.equals(applied.getLast())) {
                applied.add(after);
            }
            transition = rules.nextTransition(transition.getInstant());
        }
        if (applied.size() == 1) {
            return applied.getFirst();
        } else if (applied.size() == 2) {
            return applied.get(0) + " to " + applied.get(1);
        }
        return String.join(" and ", new LinkedHashSet<>(applied));
    }

    /// @return What a result says of its times, where they aren't known ([#label()]), e.g. "Times are in
    /// Australia/Canberra (+11:00 now), the user's device's time zone." with the note, if any, after it.
    public String stated() {
        return stated(label());
    }

    /// @param fromMs The start of the period the result's times are in, in epoch milliseconds.
    /// @param toMs   Its end, in epoch milliseconds.
    /// @return What a result says of its times ([#label(long, long)]), e.g. "Times are in Australia/Canberra
    /// (+10:00), the user's device's time zone." with the note, if any, after it.
    public String stated(final long fromMs, final long toMs) {
        return stated(label(fromMs, toMs));
    }

    /// @param timeRange The time range a result's times are of (e.g. a query's), or null.
    /// @return What a result says of its times: of the range's offsets ([#stated(long, long)]) where its ends are
    /// times (ISO 8601 with an offset, or epoch milliseconds), of the one end that is, or else as [#stated()] says.
    public String stated(final TimeRange timeRange) {
        final Long from = timeRange == null
                ? null
                : epochMs(timeRange.getFrom());
        final Long to = timeRange == null
                ? null
                : epochMs(timeRange.getTo());
        if (from == null && to == null) {
            return stated();
        }
        return stated(Objects.requireNonNullElse(from, to), Objects.requireNonNullElse(to, from));
    }

    // A time range's end as epoch milliseconds, or null if it isn't a time (e.g. empty, or an expression).
    private static Long epochMs(final String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        final String trimmed = text.strip();
        try {
            return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli();
        } catch (final DateTimeParseException e) {
            try {
                return Long.parseLong(trimmed);
            } catch (final NumberFormatException e2) {
                return null;
            }
        }
    }

    private String stated(final String label) {
        final String said = "Times are in " + label + source.said + ".";
        return note == null
                ? said
                : said + " " + note;
    }

    private static String offsetId(final ZoneOffset offset) {
        return offset.getTotalSeconds() == 0
                ? "+00:00"
                : offset.getId();
    }

    /// @return The zone as a JSON result gives it: `time_zone` (its id), `utc_offset` (now), `time_zone_source`,
    /// and `time_zone_note` if there is one.
    public Map<String, Object> structured() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("time_zone", id());
        map.put("utc_offset", offsetNow());
        map.put("time_zone_source", source.name().toLowerCase(Locale.ROOT));
        if (note != null) {
            map.put("time_zone_note", note);
        }
        return map;
    }

    /// @param referenceTime What `now()` is, in epoch milliseconds.
    /// @return Query date and time settings in the zone, as the Stroom UI sends them for the user's preference, with
    /// results' times in ISO 8601 ([#DATE_TIME_PATTERN]).
    public DateTimeSettings dateTimeSettings(final long referenceTime) {
        return DateTimeSettings.builder()
                .dateTimePattern(DATE_TIME_PATTERN)
                .timeZone(userTimeZone())
                .referenceTime(referenceTime)
                .build();
    }

    /// @return The zone as a Stroom user time zone setting.
    public UserTimeZone userTimeZone() {
        if (isUtc()) {
            return UserTimeZone.utc();
        } else if (zone instanceof final ZoneOffset offset) {
            final int totalMinutes = offset.getTotalSeconds() / 60;
            return UserTimeZone.fromOffset(totalMinutes / 60, totalMinutes % 60);
        }
        return UserTimeZone.fromId(zone.getId());
    }

    /// @param cell A result's cell.
    /// @return A time as Stroom writes a date in UTC (e.g. `2026-11-20T14:00:00.000Z`, as an unformatted StroomQL
    /// column gives a date field's value, whatever the query's zone) as the same time in the zone (e.g.
    /// `2026-11-21T01:00:00.000+11:00`); anything else as it is.
    public String inZone(final String cell) {
        if (isUtc() || cell == null || !STROOM_UTC_TIME.matcher(cell).matches()) {
            return cell;
        }
        return IN_ZONE.format(Instant.parse(cell).atZone(zone));
    }

    /// @param cell A result's cell.
    /// @return The time of a cell as Stroom writes a date in UTC (as [#inZone(String)] reads one), in epoch
    /// milliseconds; null for anything else.
    public static Long stroomUtcTimeMs(final String cell) {
        return cell == null || !STROOM_UTC_TIME.matcher(cell).matches()
                ? null
                : Instant.parse(cell).toEpochMilli();
    }

    /// @param instant A time.
    /// @return It in the zone, to the second if it has no fraction, e.g. `2026-11-21T10:42:00+11:00`.
    public String format(final Instant instant) {
        final ZonedDateTime time = instant.atZone(zone);
        return ISO_SECONDS.format(instant.getNano() == 0
                ? time
                : time.truncatedTo(ChronoUnit.MILLIS));
    }

    /// A time as a result shows it: [#DATE_TIME_PATTERN] in the zone, which in UTC is as Stroom writes a time (e.g.
    /// `2026-11-20T14:00:00.000Z`) and elsewhere has the zone's offset (e.g. `2026-11-21T01:00:00.000+11:00`).
    ///
    /// @param epochMs A time in epoch milliseconds.
    /// @return It in the zone.
    public String dateTime(final long epochMs) {
        return dateTime(Instant.ofEpochMilli(epochMs));
    }

    /// A time as a result shows it ([#dateTime(long)]).
    ///
    /// @param instant A time.
    /// @return It in the zone.
    public String dateTime(final Instant instant) {
        return IN_ZONE.format(instant.atZone(zone));
    }

    /// @param instant A time.
    /// @return Its date in the zone, e.g. `2026-11-21`.
    public String date(final Instant instant) {
        return DATE.format(instant.atZone(zone));
    }

    /// @param formatter A result's own format for times, without a zone of its own.
    /// @param instant   A time.
    /// @return The time in the zone, in that format.
    public String format(final DateTimeFormatter formatter, final Instant instant) {
        return formatter.withZone(zone).format(instant);
    }


    // --------------------------------------------------------------------------------


    /// Where a tool call's time zone came from.
    public enum Source {
        /// The call gave it (`time_zone`).
        GIVEN(""),
        /// The user's device's zone, as the chat's browser sends it.
        BROWSER(", the user's device's time zone"),
        /// The user's Stroom time zone preference (their own, else the site's default).
        PREFERENCE(", the user's Stroom time zone preference"),
        /// UTC, as the user's device's zone isn't known (see the note).
        FALLBACK("");

        private final String said;

        Source(final String said) {
            this.said = said;
        }

        /// @return Where the zone came from, as said after it (e.g. ", the user's Stroom time zone preference"), or
        /// nothing where the zone was given or is a fallback.
        public String said() {
            return said;
        }
    }
}
