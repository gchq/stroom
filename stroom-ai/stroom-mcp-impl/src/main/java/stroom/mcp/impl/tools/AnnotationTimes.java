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

import stroom.ai.impl.tools.time.ToolTimeZone;
import stroom.query.api.UserTimeZone;
import stroom.ui.config.shared.UserPreferences;
import stroom.util.shared.NullSafe;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Times as the user sees them in Stroom: in their preferences' date and time pattern and time zone
/// ([UserPreferences#getDateTimePattern()], [UserPreferences#getTimeZone()]), as a dashboard's table formats a date
/// (Stroom's `DateTimeFormatter`: the pattern in English, in the zone) and so as its "add to annotation" stores the
/// rows. A zone preference of the user's device's own (`Local`) is the device's zone where the chat sent it, else
/// UTC, said.
///
/// @param formatter The pattern, as a formatter.
/// @param pattern   The pattern, e.g. `yyyy-MM-dd'T'HH:mm:ss.SSSXX`.
/// @param zone      The zone.
/// @param note      Why the zone isn't the one the preference names (the device's zone not known here), or null.
record AnnotationTimes(DateTimeFormatter formatter, String pattern, ZoneId zone, String note) {

    // A time with its zone or offset, as ISO 8601 writes it (a 'T' or a space between the date and the time), e.g.
    // 2026-11-20T14:00:00.000Z or 2026-11-21 01:00:00+11:00. A time with no zone is left as it is: what zone it is
    // in can't be told.
    private static final Pattern ISO_TIME = Pattern.compile(
            "(?<![\\d-])(\\d{4}-\\d{2}-\\d{2})[T ](\\d{2}:\\d{2}(?::\\d{2}(?:[.,]\\d{1,9})?)?)"
            + "(Z|[+-]\\d{2}(?::?\\d{2})?)(?![\\d:])");

    /// @param preferences The user's preferences, or null for Stroom's defaults.
    /// @param deviceZone  The user's device's zone, if the chat sent it.
    /// @return Their times.
    static AnnotationTimes of(final UserPreferences preferences, final Optional<String> deviceZone) {
        final String pattern = NullSafe.nonBlankStringElse(
                NullSafe.get(preferences, UserPreferences::getDateTimePattern),
                UserPreferences.DEFAULT_DATE_TIME_PATTERN);
        final UserTimeZone timeZone = NullSafe.get(preferences, UserPreferences::getTimeZone);
        ZoneId zone = ZoneOffset.UTC;
        String note = null;
        if (timeZone != null && timeZone.getUse() == UserTimeZone.Use.LOCAL) {
            final Optional<ZoneId> device = deviceZone.flatMap(AnnotationTimes::zoneOf);
            if (device.isPresent()) {
                zone = device.get();
            } else {
                note = "The user's preferences give their device's time zone, which isn't known here, so times "
                       + "are in UTC.";
            }
        } else if (timeZone != null && timeZone.getUse() == UserTimeZone.Use.ID) {
            zone = zoneOf(timeZone.getId()).orElse(ZoneOffset.UTC);
        } else if (timeZone != null && timeZone.getUse() == UserTimeZone.Use.OFFSET) {
            zone = ZoneOffset.ofHoursMinutes(NullSafe.getInt(timeZone.getOffsetHours()),
                    NullSafe.getInt(timeZone.getOffsetMinutes()));
        }
        DateTimeFormatter formatter;
        try {
            formatter = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH);
        } catch (final IllegalArgumentException e) {
            formatter = DateTimeFormatter.ofPattern(UserPreferences.DEFAULT_DATE_TIME_PATTERN, Locale.ENGLISH);
        }
        return new AnnotationTimes(formatter, pattern, zone, note);
    }

    /// @param epochMs A time in epoch milliseconds, or null.
    /// @return It as the user sees times, or empty for none.
    String format(final Long epochMs) {
        return epochMs == null
                ? ""
                : format(Instant.ofEpochMilli(epochMs));
    }

    /// @param instant A time.
    /// @return It as the user sees times.
    String format(final Instant instant) {
        return formatter.format(instant.atZone(zone));
    }

    /// @param cell A table's cell.
    /// @return A time with its zone or offset (ISO 8601) as the user sees times; anything else as it is.
    String cell(final String cell) {
        if (cell == null) {
            return null;
        }
        final Matcher matcher = ISO_TIME.matcher(cell.strip());
        if (!matcher.matches()) {
            return cell;
        }
        return parsed(matcher).map(this::format).orElse(cell);
    }

    /// @param text Free text, e.g. a comment.
    /// @return It with each time with its zone or offset (ISO 8601) as the user sees times.
    String inText(final String text) {
        if (text == null) {
            return null;
        }
        final Matcher matcher = ISO_TIME.matcher(text);
        final StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            final String replacement = parsed(matcher).map(this::format).orElse(matcher.group());
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /// @return The zone as said once, e.g. `Australia/Canberra (+11:00)`.
    String zoneLabel() {
        return new ToolTimeZone(zone, ToolTimeZone.Source.GIVEN, null).label();
    }

    /// @return What a result says of its times, e.g. "Times are in the user's preferences: yyyy-MM-dd HH:mm, in
    /// Australia/Canberra (+11:00)." with the note, if any.
    String said() {
        final String said = "Times are in the user's preferences: " + pattern + ", in " + zoneLabel() + ".";
        return note == null
                ? said
                : said + " " + note;
    }

    private static Optional<Instant> parsed(final Matcher matcher) {
        final String offset = matcher.group(3);
        final String normalised;
        if ("Z".equals(offset)) {
            normalised = "Z";
        } else if (offset.length() == 3) {
            normalised = offset + ":00";
        } else if (offset.length() == 5) {
            normalised = offset.substring(0, 3) + ":" + offset.substring(3);
        } else {
            normalised = offset;
        }
        final String time = matcher.group(2).replace(',', '.');
        try {
            return Optional.of(OffsetDateTime.parse(matcher.group(1) + "T" + (time.length() == 5
                    ? time + ":00"
                    : time) + normalised).toInstant());
        } catch (final DateTimeException e) {
            return Optional.empty();
        }
    }

    private static Optional<ZoneId> zoneOf(final String id) {
        try {
            return Optional.of(ZoneId.of(id));
        } catch (final RuntimeException e) {
            return Optional.empty();
        }
    }
}
