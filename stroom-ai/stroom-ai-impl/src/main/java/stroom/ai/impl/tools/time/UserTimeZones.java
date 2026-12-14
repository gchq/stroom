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

import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolRefusal;
import stroom.ai.impl.tools.time.ToolTimeZone.Source;
import stroom.query.api.UserTimeZone;
import stroom.util.shared.NullSafe;

import java.time.DateTimeException;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Optional;

/// Resolves the time zone of a tool call that has times in it (run_stroomql, sequence_query, esql_query,
/// get_current_datetime and the other tools taking `time_zone`): the zone the call gives (`time_zone`), else the
/// user's Stroom time zone preference exactly as set (decided by the user, 2026-11-28), which is their own
/// preferences' or, if they have none, the site's default preferences' ([PreferredTimeZones]): `UTC`; an id or an
/// offset; or `Local`, the user's device's zone, which the Stroom AI chat's browser sends with each question and
/// which is saved with the chat ([ChatBrowserZones]). Where the device's zone isn't known (over MCP, whose clients
/// send no zone, or a chat whose browser has never sent one), or the preference can't be read or names no zone, the
/// zone is UTC, with a note saying so.
///
/// A zone is given as `local` (the device's), `UTC` or `GMT`, a zone id (e.g. `Australia/Canberra`) or an offset
/// (e.g. `+11:00`).
public final class UserTimeZones {

    /// The argument the tools take.
    public static final String ARG = "time_zone";
    /// The argument's description, kept short as it is paid for on every call.
    public static final String DESCRIPTION = "Time zone for the times and results: local, UTC, a zone id or an "
                                             + "offset; default the user's.";

    static final String LOCAL = "local";
    // How a note ends where the tool takes timeZone.
    private static final String GIVE_TIME_ZONE = ": give time_zone to use another.";
    public static final String DEVICE_NOT_KNOWN = "The user's time zone isn't known here, so times are in UTC: give "
                                                  + "time_zone to use another.";
    public static final String PREFERENCE_NOT_KNOWN = "The user's Stroom time zone preference isn't known here, so "
                                                      + "times are in UTC: give time_zone to use another.";

    private UserTimeZones() {
        // Static methods only.
    }

    /// @param given   The zone the call gives (`time_zone`), or null/blank for the user's.
    /// @param context The call's context, with the user's device's zone if the session's client sent it.
    /// @return The call's zone.
    /// @throws ToolRefusal for a zone that isn't one, saying what to give.
    public static ToolTimeZone resolve(final String given, final ToolCallContext context) {
        final String text = NullSafe.trim(given);
        final String lower = text.toLowerCase(Locale.ROOT);
        if (text.isEmpty()) {
            return preferred(context);
        } else if (LOCAL.equals(lower)) {
            return device(context);
        } else if ("utc".equals(lower) || "gmt".equals(lower) || "z".equals(lower)) {
            return ToolTimeZone.UTC;
        }
        return new ToolTimeZone(parse(text).orElseThrow(() -> new ToolRefusal(unknown(text))), Source.GIVEN, null);
    }

    /// The zone a call's shown times are in where the tool takes no `time_zone`: the user's Stroom time zone
    /// preference, else UTC, saying why ([#resolve] without a zone, its note not offering `time_zone`).
    ///
    /// @param context The call's context.
    /// @return The zone.
    public static ToolTimeZone preference(final ToolCallContext context) {
        final ToolTimeZone zone = preferred(context);
        return zone.note() == null
                ? zone
                : new ToolTimeZone(zone.zone(), zone.source(), zone.note().replace(GIVE_TIME_ZONE, "."));
    }

    /// @param text A zone as the user or agent wrote it.
    /// @return What a call is told for a zone that isn't one.
    public static String unknown(final String text) {
        return "unknown time zone '" + text + "': give local, UTC, a zone id such as Europe/London, or an offset "
               + "such as +01:00";
    }

    /// @param id The zone id the user's preference names.
    /// @return What a result says when the preference's zone isn't one.
    static String preferenceNotAZone(final String id) {
        return "The user's Stroom time zone preference '" + id + "' isn't a time zone, so times are in UTC: give "
               + "time_zone to use another.";
    }

    /// @param text A zone id (in any case) or an offset (e.g. `+11:00`, `+11`, `UTC+11:00`).
    /// @return The zone, or empty if it isn't one.
    public static Optional<ZoneId> parse(final String text) {
        try {
            return Optional.of(ZoneId.of(text));
        } catch (final DateTimeException e) {
            // A region written in another case, e.g. australia/canberra.
            return ZoneId.getAvailableZoneIds().stream()
                    .filter(id -> id.equalsIgnoreCase(text))
                    .findFirst()
                    .map(ZoneId::of);
        }
    }

    /// The zone a Stroom time zone preference gives, as the Stroom UI shows times for it: `UTC` (or no preference)
    /// UTC; `Id` that zone; `Offset` that offset from UTC; `Local` the user's device's zone. Where that zone can't be
    /// had (the device's zone isn't known, or the id or offset isn't a zone) it is UTC, saying why.
    ///
    /// @param preference The preference, or null for Stroom's default (UTC).
    /// @param deviceZone The user's device's zone id, if known.
    /// @return The zone.
    public static Preferred ofPreference(final UserTimeZone preference, final Optional<String> deviceZone) {
        final UserTimeZone.Use use = NullSafe.getOrElse(preference, UserTimeZone::getUse, UserTimeZone.Use.UTC);
        return switch (use) {
            case LOCAL -> deviceZone.flatMap(UserTimeZones::parse)
                    .map(zone -> new Preferred(zone, Source.BROWSER, null))
                    .orElseGet(() -> new Preferred(ZoneOffset.UTC, Source.FALLBACK, Fallback.DEVICE_NOT_KNOWN));
            case ID -> parse(NullSafe.trim(preference.getId()))
                    .map(zone -> new Preferred(zone, Source.PREFERENCE, null))
                    .orElseGet(() -> new Preferred(ZoneOffset.UTC, Source.FALLBACK, Fallback.NOT_A_ZONE));
            case OFFSET -> offset(preference)
                    .map(zone -> new Preferred(zone, Source.PREFERENCE, null))
                    .orElseGet(() -> new Preferred(ZoneOffset.UTC, Source.FALLBACK, Fallback.NOT_A_ZONE));
            case UTC -> new Preferred(ZoneOffset.UTC, Source.PREFERENCE, null);
        };
    }

    // The user's preference's zone, else UTC, saying why.
    private static ToolTimeZone preferred(final ToolCallContext context) {
        final Optional<UserTimeZone> preference = context.preferredTimeZone();
        if (preference.isEmpty()) {
            return new ToolTimeZone(ZoneOffset.UTC, Source.FALLBACK, PREFERENCE_NOT_KNOWN);
        }
        final Preferred preferred = ofPreference(preference.get(), context.localZoneId());
        final String note;
        if (preferred.fallback() == Fallback.DEVICE_NOT_KNOWN) {
            note = DEVICE_NOT_KNOWN;
        } else if (preferred.fallback() == Fallback.NOT_A_ZONE) {
            note = preferenceNotAZone(describe(preference.get()));
        } else {
            note = null;
        }
        return new ToolTimeZone(preferred.zone(), preferred.source(), note);
    }

    // The user's device's zone if the client sent it, else UTC, saying so.
    private static ToolTimeZone device(final ToolCallContext context) {
        return context.localZoneId()
                .flatMap(UserTimeZones::parse)
                .map(zone -> new ToolTimeZone(zone, Source.BROWSER, null))
                .orElseGet(() -> new ToolTimeZone(ZoneOffset.UTC, Source.FALLBACK, DEVICE_NOT_KNOWN));
    }

    // An offset preference's offset, as the Stroom UI adds its hours and minutes, or empty if it isn't one.
    private static Optional<ZoneId> offset(final UserTimeZone preference) {
        final int minutes = NullSafe.getInt(preference.getOffsetHours()) * 60
                            + NullSafe.getInt(preference.getOffsetMinutes());
        try {
            return Optional.of(ZoneOffset.ofTotalSeconds(minutes * 60));
        } catch (final DateTimeException e) {
            return Optional.empty();
        }
    }

    // A preference as said in a note: its id, or its offset in hours and minutes.
    private static String describe(final UserTimeZone preference) {
        return preference.getUse() == UserTimeZone.Use.OFFSET
                ? NullSafe.getInt(preference.getOffsetHours()) + "h " + NullSafe.getInt(preference.getOffsetMinutes())
                  + "m"
                : preference.getId();
    }


    // --------------------------------------------------------------------------------


    /// The zone a Stroom time zone preference gives ([UserTimeZones#ofPreference]).
    ///
    /// @param zone     The zone.
    /// @param source   Where it came from: [Source#PREFERENCE], [Source#BROWSER] for `Local`, or
    ///                 [Source#FALLBACK] (UTC) where the preference's zone can't be had.
    /// @param fallback Why it is UTC in place of the preference's zone, or null if it isn't.
    public record Preferred(ZoneId zone, Source source, Fallback fallback) {

    }


    // --------------------------------------------------------------------------------


    /// Why a preference's zone couldn't be had, so UTC is used.
    public enum Fallback {
        /// The preference is `Local` and the user's device's zone isn't known here.
        DEVICE_NOT_KNOWN,
        /// The preference's id or offset isn't a time zone.
        NOT_A_ZONE
    }
}
