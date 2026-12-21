/*
 * Copyright 2020 Crown Copyright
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

package stroom.query.common.v2.format;

import stroom.query.api.DateTimeFormatSettings;
import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.language.functions.DateUtil;
import stroom.query.language.functions.UserTimeZoneUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValDateTime;
import stroom.util.shared.NullSafe;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Locale;

public class DateTimeFormatter implements Formatter {

    private final java.time.format.DateTimeFormatter format;
    private final ZoneId zone;

    private DateTimeFormatter(final java.time.format.DateTimeFormatter format,
                              final ZoneId zone) {
        this.format = format;
        this.zone = zone;
    }

    public static DateTimeFormatter create(final DateTimeFormatSettings dateTimeFormat,
                                           final DateTimeSettings dateTimeSettings) {
        java.time.format.DateTimeFormatter format = null;

        String pattern = null;
        UserTimeZone timeZone = null;
        String localZoneId = null;
        if (dateTimeSettings != null) {
            pattern = dateTimeSettings.getDateTimePattern();
            timeZone = dateTimeSettings.getTimeZone();
            localZoneId = dateTimeSettings.getLocalZoneId();
        }

        if (dateTimeFormat != null && !dateTimeFormat.isUsePreferences()) {
            pattern = NullSafe.getOrElse(dateTimeFormat, DateTimeFormatSettings::getPattern, pattern);
            timeZone = NullSafe.getOrElse(dateTimeFormat, DateTimeFormatSettings::getTimeZone, timeZone);
        }
        final ZoneId zoneId = UserTimeZoneUtil.getZoneId(timeZone, localZoneId);

        if (!NullSafe.isBlankString(pattern)) {
            format = java.time.format.DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH);
        }
        return new DateTimeFormatter(format, zoneId);
    }

    public LocalDateTime parse(final String value) throws DateTimeParseException {
        return NullSafe.get(
                value,
                val -> DateUtil.parseLocal(val, format, zone));
    }

    /// Reads text as a datetime by the format's pattern, in its time zone, as a person types what a column shows.
    ///
    /// @param value The text.
    /// @return The datetime, or null if there is no pattern or the text doesn't fit it.
    public Instant parseInstant(final String value) {
        if (format == null || value == null) {
            return null;
        }
        try {
            return parse(value).atZone(zone).toInstant();
        } catch (final RuntimeException e) {
            return null;
        }
    }

    /// Gives the time zone that the format shows datetimes in.
    ///
    /// @return The time zone.
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public String format(final Val value) {
        if (value == null) {
            return null;
        } else {
            if (value instanceof final ValDateTime dateTime) {
                // To the nanosecond, if the format has the digits for it; with no format, in the time zone, with
                // its offset
                return format == null
                        ? dateTime.toString(zone)
                        : format.format(dateTime.toInstant().atZone(zone));
            }
            // A number is a datetime of its milliseconds, as a column of them has always been shown.
            final Long millis = value.toLong();
            if (millis != null) {
                if (format == null) {
                    return ValDateTime.create(millis).toString(zone);
                } else {
                    return format.format(Instant.ofEpochMilli(millis).atZone(zone));
                }
            } else {
                return value.toString();
            }
        }
    }
}
