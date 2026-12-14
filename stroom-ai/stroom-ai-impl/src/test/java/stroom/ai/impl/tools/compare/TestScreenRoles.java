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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.catalogue.TimelinePeriod;
import stroom.ai.impl.tools.catalogue.TimelineRole;
import stroom.ai.impl.tools.instructions.InstructionRules.TypeRoleRule;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;

import static org.assertj.core.api.Assertions.assertThat;

/// A population screen's timeline features ([ScreenRoles]): periods by kind and hour, and the consistency proxies,
/// from a person's events a day by event type, each type's role from the call, an AGENTS doc or the schema's table.
class TestScreenRoles {

    private static final ZoneId ZONE = ZoneId.of("Australia/Sydney");
    private static final LocalDate DAY = LocalDate.of(2026, 5, 13);
    private static final ScreenRoles.TypeFields TYPED = new ScreenRoles.TypeFields("event.action", null, null);

    @Test
    void aDaysPeriodsGiveTheirStartsHoursAndFirstStart() {
        final ScreenRoles.Roles roles = new ScreenRoles.Roles(TYPED, CompareActivityTool.typeRoles(List.of(
                "badge_in: period_start on_site", "badge_out: period_end on_site", "work: action")), Map.of());

        final Map<String, SortedMap<LocalDate, Double>> features = ScreenRoles.features(List.of(
                row("badge_in", 2, "08:30", "12:30"),
                row("badge_out", 2, "12:00", "17:30"),
                row("work", 40, "08:45", "17:15")), TYPED, roles, ZONE, new LinkedHashSet<>());

        assertThat(features.get("period:on_site")).containsEntry(DAY, 2.0);
        assertThat(features.get("period:on_site hours")).containsEntry(DAY, 9.0);
        assertThat(features.get("period:on_site start")).containsEntry(DAY, 8 * 60 + 30.0);
        // Active within the period: nothing outside it.
        assertThat(features.get(ScreenRoles.OUTSIDE_PERIODS)).containsEntry(DAY, 0.0);
        assertThat(features).doesNotContainKey(ScreenRoles.REMOTE_ON_SITE);
    }

    @Test
    void activityOutsideTheDaysPeriodsAndARemoteSessionOnSiteAreCounted() {
        final ScreenRoles.Roles roles = new ScreenRoles.Roles(TYPED, CompareActivityTool.typeRoles(List.of(
                "badge_in: period_start on_site", "badge_out: period_end on_site", "work: action",
                "vpn_up: period_start remote_session", "vpn_down: period_end remote_session")), Map.of());

        final Map<String, SortedMap<LocalDate, Double>> features = ScreenRoles.features(List.of(
                row("badge_in", 1, "09:00", "09:00"),
                row("badge_out", 1, "17:00", "17:00"),
                row("vpn_up", 1, "16:00", "16:00"),
                row("vpn_down", 1, "18:00", "18:00"),
                row("work", 40, "07:00", "21:00")), TYPED, roles, ZONE, new LinkedHashSet<>());

        // The periods together span 09:00 to 18:00: two hours before, three after.
        assertThat(features.get(ScreenRoles.OUTSIDE_PERIODS)).containsEntry(DAY, 300.0);
        // The remote session's 16:00 to 18:00 overlaps on site to 17:00.
        assertThat(features.get(ScreenRoles.REMOTE_ON_SITE)).containsEntry(DAY, 60.0);
        assertThat(features.get("period:remote_session hours")).containsEntry(DAY, 2.0);
    }

    @Test
    void theCallsRoleComesBeforeAnAgentsDocsAndAnUnsettledTypeIsSaid() {
        final ScreenRoles.Roles roles = new ScreenRoles.Roles(TYPED, CompareActivityTool.typeRoles(List.of(
                "Door: period_start on_site")), Map.of("door", new TypeRoleRule(TimelineRole.IGNORE, "/Security"),
                "Lock", new TypeRoleRule(TimelineRole.IDLE, "/Security"),
                "Turnstile", new TypeRoleRule(TimelineRole.PERIOD_START, "/Security",
                        new TimelinePeriod("on_site", null))));
        final Set<String> unsettled = new LinkedHashSet<>();

        final Map<String, SortedMap<LocalDate, Double>> features = ScreenRoles.features(List.of(
                row("door", 1, "08:00", "08:00"),
                row("TURNSTILE", 2, "09:00", "09:30"),
                row("mystery", 1, "10:00", "10:00")), TYPED, roles, ZONE, unsettled);

        assertThat(features.get("period:on_site")).containsEntry(DAY, 3.0);
        assertThat(features.get("period:on_site start")).containsEntry(DAY, 8 * 60.0);
        assertThat(unsettled).containsExactly("mystery");
        assertThat(roles.origins()).containsEntry("the call's type_roles", 1).containsEntry("an AGENTS doc", 1);
    }

    @Test
    void theElementAndActionGiveTheSchemasRoles() {
        final ScreenRoles.TypeFields schema = new ScreenRoles.TypeFields(null, "EventDetail.Element",
                "EventDetail.Action");
        final ScreenRoles.Roles roles = new ScreenRoles.Roles(schema, Map.of(), Map.of());
        final Map<String, String> connect = row("Authenticate", 1, "10:00", "10:00");
        connect.put(AggregateQuery.groupColumn(1), "Connect");
        final Map<String, String> disconnect = row("Authenticate", 1, "12:30", "12:30");
        disconnect.put(AggregateQuery.groupColumn(1), "Disconnect");

        final Map<String, SortedMap<LocalDate, Double>> features = ScreenRoles.features(List.of(connect,
                disconnect, row("View", 5, "09:00", "13:00")), schema, roles, ZONE, new LinkedHashSet<>());

        assertThat(schema.groups()).containsExactly("EventDetail.Element", "EventDetail.Action");
        assertThat(features.get("period:remote_session hours")).containsEntry(DAY, 2.5);
        assertThat(features.get(ScreenRoles.OUTSIDE_PERIODS)).containsEntry(DAY, 90.0);
    }

    @Test
    void theFeaturesAreNamedAndTheStartIsATime() {
        assertThat(ScreenRoles.label("period:on_site")).isEqualTo("On site periods started");
        assertThat(ScreenRoles.label("period:remote_session hours")).isEqualTo("Hours in remote session periods");
        assertThat(ScreenRoles.label("period:on_site start")).isEqualTo("First on site start of the day");
        assertThat(ActivityScoring.label(ScreenRoles.REMOTE_ON_SITE))
                .isEqualTo("Minutes of a remote session during an on-site period");
        assertThat(ScreenRoles.isTime("period:on_site start")).isTrue();
        assertThat(ScreenRoles.isTime("period:on_site hours")).isFalse();
        assertThat(ActivityScoring.shown("period:on_site start", 510)).isEqualTo("08:30");
    }

    // A row of a person's events of a type a day, the times local.
    private static Map<String, String> row(final String type,
                                           final int events,
                                           final String first,
                                           final String last) {
        final Map<String, String> row = new LinkedHashMap<>();
        row.put(AggregateQuery.BUCKET_COLUMN, DAY.toString());
        row.put(AggregateQuery.groupColumn(0), type);
        row.put(ActivityProfiles.EVENTS, String.valueOf(events));
        row.put(ActivityProfiles.FIRST, DAY.atTime(LocalTime.parse(first)).atZone(ZONE).toInstant()
                .toString());
        row.put(ActivityProfiles.LAST, DAY.atTime(LocalTime.parse(last)).atZone(ZONE).toInstant()
                .toString());
        return row;
    }
}
