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

package stroom.ai.client;

import stroom.preferences.client.UserPreferencesManager;
import stroom.query.api.UserTimeZone;
import stroom.ui.config.shared.UserPreferences;

/// The offsets of a chart's times in a zone as the browser knows them (moment-timezone, as Stroom's own dates
/// are formatted), and in the user's own zone (their Stroom time zone preference), for a chart tooltip's times
/// ([AiGanttTooltips#zoned]).
class AiGanttZoneOffsets implements AiGanttTooltips.Offsets {

    // A wall-clock time as moment reads it, in a zone of its choosing.
    private static final String LOCAL_FORMAT = "%Y-%m-%dT%H:%M:%S";

    private final UserPreferencesManager userPreferencesManager;

    /// @param userPreferencesManager The user's preferences, their time zone among them.
    AiGanttZoneOffsets(final UserPreferencesManager userPreferencesManager) {
        this.userPreferencesManager = userPreferencesManager;
    }

    @Override
    public String ofZone(final String zoneId, final long wallClock) {
        return zoneId == null
                ? null
                : nativeOffset(AiGanttChart.format(wallClock, LOCAL_FORMAT), zoneId);
    }

    @Override
    public String ofUser(final long wallClock) {
        final UserPreferences preferences = userPreferencesManager.getCurrentUserPreferences();
        final UserTimeZone zone = preferences == null
                ? null
                : preferences.getTimeZone();
        if (zone == null || zone.getUse() == UserTimeZone.Use.UTC) {
            return "+00:00";
        } else if (zone.getUse() == UserTimeZone.Use.OFFSET) {
            return offset(nullToZero(zone.getOffsetHours()) * 60 + nullToZero(zone.getOffsetMinutes()));
        } else if (zone.getUse() == UserTimeZone.Use.ID) {
            return ofZone(zone.getId(), wallClock);
        }
        return nativeOffset(AiGanttChart.format(wallClock, LOCAL_FORMAT), null);
    }

    /// @param minutes An offset from UTC in minutes.
    /// @return It as `+HH:MM`, e.g. `+11:00`, `-05:30`, `+00:00`.
    static String offset(final int minutes) {
        final int whole = Math.abs(minutes);
        return (minutes < 0
                ? "-"
                : "+") + twoDigits(whole / 60) + ":" + twoDigits(whole % 60);
    }

    private static String twoDigits(final int value) {
        return value < 10
                ? "0" + value
                : String.valueOf(value);
    }

    private static int nullToZero(final Integer value) {
        return value == null
                ? 0
                : value;
    }

    // The offset of a local time in a zone (the browser's own for null), e.g. "+11:00"; null for a zone moment
    // doesn't know.
    private static native String nativeOffset(final String local, final String zoneId)/*-{
        var moment = $wnd.moment;
        if (!moment) {
            return null;
        }
        if (zoneId == null) {
            return moment(local).format("Z");
        }
        if (!moment.tz || !moment.tz.zone(zoneId)) {
            return null;
        }
        return moment.tz(local, zoneId).format("Z");
    }-*/;
}
