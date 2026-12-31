/*
 * Copyright 2025 Crown Copyright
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

import stroom.query.api.DateTimeSettings;
import stroom.query.api.UserTimeZone;
import stroom.query.language.types.TextReader;
import stroom.query.language.types.TextReading;
import stroom.query.language.types.ZoneReader;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.shared.NullSafe;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/// The time zones of queries: the context zone of a query, and the readers of a zone that is given to a function.
///
/// There are two readers. A zone that the author of a query writes, as a constant or a parameter, and one that is
/// picked, is in one of three forms, spelled exactly, and [#writtenZone(String)] reads it. A zone that is data, as
/// one from a field, is read more widely by [#dataZone(String)], as data can't be corrected.
public class UserTimeZoneUtil {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UserTimeZoneUtil.class);
    // The zones of browsers that have been warned of, so that each is warned of once and the log is not filled.
    private static final Set<String> WARNED_LOCAL_ZONES = ConcurrentHashMap.newKeySet();
    private static final int MAX_WARNED_LOCAL_ZONES = 100;

    /// Gets the context zone that settings give: the zone that a query works in unless a function is given another.
    ///
    /// @param dateTimeSettings The settings of a search, or `null`.
    /// @return The zone, which is UTC where there are no settings.
    /// @throws DateTimeException If the zone of the settings is not one that can be picked.
    public static ZoneId getZoneId(final DateTimeSettings dateTimeSettings) {
        if (dateTimeSettings == null) {
            return ZoneOffset.UTC;
        }
        return getZoneId(dateTimeSettings.getTimeZone(), dateTimeSettings.getLocalZoneId());
    }

    /// Gets the zone that was picked, as a preference of a user, the zone of a rule or a report, or the zone of a
    /// column's format. A zone by its id is in one of the three forms that [#writtenZone(String)] reads. `Local` is
    /// the zone of the user's browser, which is read as data is, and is UTC, with a warning in the log, where the
    /// browser gives none that can be used. It is never the zone of the server, which can differ from node to node.
    ///
    /// @param userTimeZone The zone that was picked, or `null` for UTC.
    /// @param localZoneId  The zone of the user's browser, or `null` if there is none.
    /// @return The zone.
    /// @throws DateTimeException If the zone is picked by an id that is not in one of the three forms.
    public static ZoneId getZoneId(final UserTimeZone userTimeZone,
                                   final String localZoneId) {
        if (userTimeZone != null) {
            if (UserTimeZone.Use.UTC.equals(userTimeZone.getUse())) {
                return ZoneOffset.UTC;
            } else if (UserTimeZone.Use.LOCAL.equals(userTimeZone.getUse())) {
                return localZone(localZoneId);
            } else if (UserTimeZone.Use.ID.equals(userTimeZone.getUse())) {
                return writtenZone(userTimeZone.getId());
            } else if (UserTimeZone.Use.OFFSET.equals(userTimeZone.getUse())) {
                return offsetZone(userTimeZone);
            }
        }
        return ZoneOffset.UTC;
    }

    /// Gets a zone that was stored before zones had three forms only, and that no upgrade rewrites, as that of a
    /// processor profile or of the keys of a store. It is read as it always was: a zone by its id is any id that
    /// Java knows, and `Local` is the zone of the server.
    ///
    /// @param userTimeZone The zone that was stored, or `null` for UTC.
    /// @return The zone.
    /// @throws DateTimeException If the zone has an id that is not known.
    public static ZoneId getStoredZoneId(final UserTimeZone userTimeZone) {
        if (userTimeZone != null) {
            if (UserTimeZone.Use.ID.equals(userTimeZone.getUse())) {
                final String id = userTimeZone.getId();
                if (NullSafe.isBlankString(id)) {
                    throw new DateTimeException("There is no time zone");
                }
                try {
                    return ZoneId.of(id);
                } catch (final DateTimeException e) {
                    throw new DateTimeException("'" + id + "' is not a time zone that is known", e);
                }
            } else if (UserTimeZone.Use.OFFSET.equals(userTimeZone.getUse())) {
                return offsetZone(userTimeZone);
            } else if (UserTimeZone.Use.LOCAL.equals(userTimeZone.getUse())) {
                return ZoneId.systemDefault();
            }
        }
        return ZoneOffset.UTC;
    }

    /// Gets the time zone that the functions of an expression work in unless they are given one.
    ///
    /// @param expressionContext The context of the expression, or `null`.
    /// @return The time zone of the query, or UTC if it has none.
    public static ZoneId getZoneId(final ExpressionContext expressionContext) {
        return getZoneId(NullSafe.get(expressionContext, ExpressionContext::getDateTimeSettings));
    }

    /// Reads a time zone that the author of a query wrote, as a constant or a parameter, or that was picked. It is
    /// `UTC`, an offset as `+01:00`, or a place as `Europe/London`, spelled exactly.
    ///
    /// @param name The text of the zone.
    /// @return The zone.
    /// @throws DateTimeException If the text is blank or is not in one of the three forms. The message says what
    ///                           to write, and is fit to show the author.
    public static ZoneId writtenZone(final String name) {
        final TextReading<ZoneId> reading = ZoneReader.written(name);
        if (reading.isBad()) {
            throw new DateTimeException(reading.reason());
        }
        return reading.value();
    }

    /// Reads a time zone that is data, as one from a field: any id of the tz database, spelled exactly, `Z`, or an
    /// offset in any form that the reader of datetimes takes, alone or after `UTC`, `GMT` or `UT`.
    ///
    /// @param name The text of the zone, which white space around is ignored in.
    /// @return The zone, or `null` if the text is `null` or blank.
    /// @throws DateTimeException If the text is not a zone. The message names it.
    public static ZoneId dataZone(final String name) {
        if (NullSafe.isBlankString(name)) {
            return null;
        }
        final String trimmed = name.strip();
        final ZoneId zone = TextReader.dataZone(trimmed);
        if (zone == null) {
            throw new DateTimeException("'" + trimmed + "' is not a time zone");
        }
        return zone;
    }

    /// Reads the time zone that a function is given as a constant, which is checked when the query is compiled.
    ///
    /// @param val The constant, which is a value.
    /// @return The zone.
    /// @throws DateTimeException If it is blank or is not in one of the three forms that an author writes.
    static ZoneId writtenZone(final Val val) {
        if (!(val instanceof ValString)) {
            throw new DateTimeException("A time zone is text, as 'Europe/London', and not "
                                        + Casts.lowerArticle(val.type()));
        }
        return writtenZone(val.toString());
    }

    /// Reads the time zone that a function is given for a row, from a field or any value that is not a constant.
    ///
    /// @param val The value of the row.
    /// @return The zone, or `null` if the value is null or blank, which gives null.
    /// @throws DateTimeException If it is not a zone, which is an error for the row.
    static ZoneId dataZone(final Val val) {
        if (!val.type().isValue()) {
            return null;
        }
        return dataZone(val.toString());
    }

    /// Says why the time zone that a function is given is refused, where it is a constant or a query parameter, which
    /// the author of the query wrote, and so must be in one of the three forms of a zone that is written.
    ///
    /// @param param The parameter of the function that is its time zone.
    /// @return Why it is refused, or `null` if it is not, as it is in one of the three forms, is null, or is worked
    ///         out for each row.
    static String writtenZoneRefusal(final Param param) {
        if (ConstantParam.isPerRow(param)) {
            return null;
        }
        final Val val = ConstantParam.getValue(param);
        if (val == null) {
            return null;
        }
        try {
            writtenZone(val);
            return null;
        } catch (final DateTimeException e) {
            return e.getMessage();
        }
    }

    // The zone of a user's browser, which is data, or UTC where the browser gives none that can be used.
    private static ZoneId localZone(final String localZoneId) {
        try {
            final ZoneId zone = dataZone(localZoneId);
            if (zone != null) {
                return zone;
            }
        } catch (final DateTimeException e) {
            LOGGER.debug(() -> "The time zone of the browser can't be used", e);
        }
        final String key = String.valueOf(localZoneId);
        if (WARNED_LOCAL_ZONES.size() < MAX_WARNED_LOCAL_ZONES && WARNED_LOCAL_ZONES.add(key)) {
            LOGGER.warn("A time zone of Local was asked for, but the browser gave '{}', which is not a time zone "
                        + "that can be used, so UTC is used", localZoneId);
        }
        return ZoneOffset.UTC;
    }

    private static ZoneId offsetZone(final UserTimeZone userTimeZone) {
        return ZoneOffset.ofHoursMinutes(
                NullSafe.getInt(userTimeZone.getOffsetHours()),
                NullSafe.getInt(userTimeZone.getOffsetMinutes()));
    }
}
