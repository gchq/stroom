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

package stroom.query.language.types;

import stroom.query.api.UserTimeZone;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The reader of a time zone as the author of a query writes it: as the argument of a function, as the zone of a
/// `timezone` clause, and where a zone is picked, in a preference, on a rule or a report and in a column's format.
///
/// A zone has three forms only, and is spelled exactly, so that a zone has few spellings: `UTC`, a fixed offset as
/// `+01:00`, and an id of the tz database of the form Area/Location, as `Europe/London`. Anything else is refused,
/// with what to write in its place. A zone that is data is read more widely, by [TextReader#dataZone(String)].
public final class ZoneReader {

    private static final String UTC = "UTC";
    private static final int MAX_OFFSET_HOURS = 18;
    private static final int MINUTES_PER_HOUR = 60;
    // The names that mean UTC and are not its one spelling, in upper case.
    private static final Set<String> UTC_NAMES = Set.of(
            "UTC", "GMT", "UCT", "UT", "Z", "ZULU", "GREENWICH", "UNIVERSAL", "GMT0", "ETC/UTC", "ETC/GMT",
            "ETC/UCT", "ETC/UT", "ETC/ZULU", "ETC/GREENWICH", "ETC/UNIVERSAL", "ETC/GMT0", "ETC/GMT+0",
            "ETC/GMT-0");
    // The one spelling of a fixed offset.
    private static final Pattern OFFSET = Pattern.compile("([+-])(\\d{2}):(\\d{2})");
    // The other spellings of a fixed offset of hours and minutes, as +0100, +01, +1, GMT+1 and UTC+01:00.
    private static final Pattern OTHER_OFFSET = Pattern.compile(
            "(?:UTC|GMT|UT)?([+-])(\\d{1,2})(?::?(\\d{2}))?", Pattern.CASE_INSENSITIVE);
    // An id of the Etc area, whose sign is the reverse of that of an offset.
    private static final Pattern ETC_OFFSET = Pattern.compile("Etc/GMT([+-])(\\d{1,2})", Pattern.CASE_INSENSITIVE);
    // The ids of the tz database that name a place, by their lower case, for the spelling of one in another case.
    private static final Map<String, String> PLACES = places();
    private static final String FORMS = "Write 'UTC', an offset such as '+01:00', or a place such as "
                                        + "'Europe/London'";

    private ZoneReader() {
        // Static methods only.
    }

    /// Reads a time zone that the author of a query wrote, or that was picked.
    ///
    /// @param text The text of the zone, which is read exactly, so white space around it is refused.
    /// @return The zone, or why the text is refused, with what to write. Blank text is refused too, and `null`
    ///         text is, as a zone that is written is never left out.
    public static TextReading<ZoneId> written(final String text) {
        if (text == null || text.isBlank()) {
            return TextReading.bad("A time zone can't be blank. " + FORMS);
        } else if (UTC.equals(text)) {
            return TextReading.of(ZoneOffset.UTC);
        }
        final Matcher offset = OFFSET.matcher(text);
        if (offset.matches()) {
            return offset(text, offset);
        }
        final int slash = text.indexOf('/');
        if (slash > 0 && text.equals(PLACES.get(text.toLowerCase(Locale.ROOT)))) {
            return TextReading.of(ZoneId.of(text));
        }
        return TextReading.bad(refusal(text));
    }

    /// Tells whether text is a time zone in one of the three forms that an author writes.
    ///
    /// @param text The text of the zone.
    /// @return True if [#written(String)] reads it.
    public static boolean isWritten(final String text) {
        return !written(text).isBad();
    }

    /// Writes a time zone in the form that [#written(String)] reads, where it has one.
    ///
    /// @param zone The zone.
    /// @return `UTC`, an offset as `+01:00` or the id of a place, or `null` if the zone has none of the three forms,
    ///         as an offset with seconds and a zone with no place.
    public static String write(final ZoneId zone) {
        if (zone == null) {
            return null;
        }
        final ZoneId normal = zone.normalized();
        final String id = normal instanceof final ZoneOffset zoneOffset
                ? (zoneOffset.getTotalSeconds() == 0
                        ? UTC
                        : zoneOffset.getId())
                : zone.getId();
        return isWritten(id)
                ? id
                : null;
    }

    private static TextReading<ZoneId> offset(final String text, final Matcher matcher) {
        final int hours = Integer.parseInt(matcher.group(2));
        final int minutes = Integer.parseInt(matcher.group(3));
        if (hours > MAX_OFFSET_HOURS || minutes >= MINUTES_PER_HOUR || hours == MAX_OFFSET_HOURS && minutes != 0) {
            return TextReading.bad("'" + text + "' is not an offset that there is. An offset is at most 18 hours "
                                   + "either way, as '+01:00'");
        } else if (hours == 0 && minutes == 0) {
            return "-".equals(matcher.group(1))
                    ? TextReading.bad(hint(text, UTC))
                    : TextReading.of(ZoneOffset.UTC);
        }
        final int sign = "-".equals(matcher.group(1))
                ? -1
                : 1;
        return TextReading.of(ZoneOffset.ofHoursMinutes(sign * hours, sign * minutes));
    }

    // Why text that is in none of the three forms is refused, with what to write.
    private static String refusal(final String text) {
        final String upper = text.toUpperCase(Locale.ROOT);
        if (UTC_NAMES.contains(upper)) {
            return hint(text, UTC);
        }
        final Matcher etc = ETC_OFFSET.matcher(text);
        if (etc.matches()) {
            // The sign of an Etc id is reversed: Etc/GMT+1 is an hour behind UTC.
            final String sign = "+".equals(etc.group(1))
                    ? "-"
                    : "+";
            final String written = offsetText(sign, etc.group(2), null);
            return written == null
                    ? unknown(text)
                    : hint(text, written) + ", as the sign of an Etc id is reversed";
        }
        final Matcher other = OTHER_OFFSET.matcher(text);
        if (other.matches()) {
            final String written = offsetText(other.group(1), other.group(2), other.group(3));
            return written == null
                    ? "'" + text + "' is not an offset that there is. An offset is at most 18 hours either way, "
                      + "as '+01:00'"
                    : hint(text, written);
        }
        final String place = PLACES.get(text.toLowerCase(Locale.ROOT));
        if (place != null) {
            return hint(text, place) + ", as the name of a time zone is spelled exactly";
        } else if (text.strip().length() != text.length() && isWritten(text.strip())) {
            return hint(text, text.strip()) + ", with no space around it";
        } else if (ZoneId.getAvailableZoneIds().contains(text) || ZoneId.SHORT_IDS.containsKey(text)) {
            return "The time zone '" + text + "' doesn't say which place's changes of the clock it follows, if "
                   + "any. Name a place, such as 'Europe/Paris', or an offset, such as '+01:00'";
        }
        return unknown(text);
    }

    private static String unknown(final String text) {
        return "'" + text + "' is not a time zone that is known. " + FORMS;
    }

    private static String hint(final String text, final String written) {
        return "The time zone '" + text + "' is written '" + written + "'";
    }

    // The one spelling of an offset, `UTC` for one of zero, or null if there is no such offset.
    private static String offsetText(final String sign, final String hoursText, final String minutesText) {
        final int hours = Integer.parseInt(hoursText);
        final int minutes = minutesText == null
                ? 0
                : Integer.parseInt(minutesText);
        if (hours > MAX_OFFSET_HOURS || minutes >= MINUTES_PER_HOUR || hours == MAX_OFFSET_HOURS && minutes != 0) {
            return null;
        } else if (hours == 0 && minutes == 0) {
            return UTC;
        }
        return String.format(Locale.ROOT, "%s%02d:%02d", sign, hours, minutes);
    }

    private static Map<String, String> places() {
        final Map<String, String> places = new HashMap<>();
        for (final String id : ZoneId.getAvailableZoneIds()) {
            if (UserTimeZone.isPlaceId(id)) {
                places.put(id.toLowerCase(Locale.ROOT), id);
            }
        }
        return Map.copyOf(places);
    }
}
