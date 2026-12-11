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

package stroom.ai.impl.tools.catalogue;

import stroom.ai.impl.tools.generation.ModelReader;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// The timeline roles of a catalogue's event types: filled in from the schema's table where the element and Action
/// settle one, asked for otherwise, a given one kept, and read back by TypeId.
class TestTimelineRoles {

    private static final String PROPOSED = TimelineRoles.FROM_PROPOSED;

    @Test
    void theSchemasTableSettlesAuthenticateAndProcessActionsAndOtherElements() {
        assertThat(TimelineRoles.bySchema("Authenticate", "Logon")).contains(TimelineRole.ACTIVE);
        assertThat(TimelineRoles.bySchema("authenticate", "screenunlock")).contains(TimelineRole.ACTIVE);
        assertThat(TimelineRoles.bySchema("Authenticate", "ScreenLock")).contains(TimelineRole.IDLE);
        assertThat(TimelineRoles.bySchema("Process", "Execute")).contains(TimelineRole.OPEN);
        assertThat(TimelineRoles.bySchema("Process", "Terminate")).contains(TimelineRole.CLOSE);
        assertThat(TimelineRoles.bySchema("View", null)).contains(TimelineRole.ACTION);
        assertThat(TimelineRoles.bySchema("Network/Permit", null)).contains(TimelineRole.ACTION);
    }

    @Test
    void whatTheTableDoesntNameIsNotSettled() {
        // Unknown, no element, an element of a fork the schema doesn't have, and Actions the table doesn't name.
        assertThat(TimelineRoles.bySchema("Unknown", null)).isEmpty();
        assertThat(TimelineRoles.bySchema(null, null)).isEmpty();
        assertThat(TimelineRoles.bySchema("  ", "Logon")).isEmpty();
        assertThat(TimelineRoles.bySchema("Telemetry", null)).isEmpty();
        assertThat(TimelineRoles.bySchema("Authenticate", "ChangePassword")).isEmpty();
        assertThat(TimelineRoles.bySchema("Authenticate", null)).isEmpty();
        assertThat(TimelineRoles.bySchema("Process", "Other")).isEmpty();
    }

    @Test
    void theKindOfAnActionIsItsElementAndAction() {
        assertThat(TimelineRoles.kind("View", null)).isEqualTo("view");
        assertThat(TimelineRoles.kind("Network/Permit", " Other ")).isEqualTo("network other");
        assertThat(TimelineRoles.kind(null, null)).isEqualTo("event");
    }

    @Test
    void aSchemaRoleIsFilledInAndFilledInAgainWhenTheElementChanges() {
        final EventType logon = type("Logon-User", "Authenticate", "Logon");

        final EventType settled = TimelineRoles.settled(logon);

        assertThat(settled.timelineRole()).isEqualTo("active");
        assertThat(settled.timelineRoleFrom()).isEqualTo(TimelineRoles.FROM_SCHEMA);
        // Its element changed by a proposal: its schema role follows.
        final EventType changed = EventType.builder()
                .typeId("Logon-User")
                .title("t")
                .eventDetail("Process")
                .action("Execute")
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .timelineRole(settled.timelineRole())
                .timelineRoleFrom(settled.timelineRoleFrom())
                .build();
        assertThat(TimelineRoles.settled(changed).timelineRole()).isEqualTo("open");
        // Changed to Unknown: no role the schema settles, so none.
        final EventType unknown = changed.withTimelineRole("open", TimelineRoles.FROM_SCHEMA);
        assertThat(TimelineRoles.settled(EventType.builder()
                .typeId("Logon-User")
                .title("t")
                .eventDetail("Unknown")
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .timelineRole(unknown.timelineRole())
                .timelineRoleFrom(unknown.timelineRoleFrom())
                .build()).timelineRole()).isNull();
    }

    @Test
    void aGivenRoleIsKeptOverTheSchemas() {
        final EventType focus = type("View-Window", "View", null).withTimelineRole("focus", TimelineRoles.FROM_GIVEN);

        assertThat(TimelineRoles.settled(focus).timelineRole()).isEqualTo("focus");
        assertThat(TimelineRoles.settled(focus).timelineRoleFrom()).isEqualTo(TimelineRoles.FROM_GIVEN);
    }

    @Test
    void theUnsettledAreThoseWithNeitherASchemaRoleNorAGivenOneButNotDropped() {
        final EventType focus = type("Focus-Window", "Unknown", null);
        final EventType vendor = type("Authenticate-Other", "Authenticate", "Other");
        final EventType given = type("Gained-Focus", "Unknown", null).withTimelineRole("focus",
                TimelineRoles.FROM_GIVEN);
        final EventType view = type("View-File", "View", null);
        final EventType dropped = EventType.builder()
                .typeId("Heartbeat")
                .title("t")
                .eventDetail("Unknown")
                .drop(true)
                .basis(EventType.USER_CONFIRMED)
                .confidence("high")
                .status(EventType.CONFIRMED)
                .build();

        assertThat(TimelineRoles.unsettled(List.of(focus, vendor, given, view, dropped)))
                .extracting(EventType::typeId)
                .containsExactly("Focus-Window", "Authenticate-Other");
    }

    @Test
    void theRolesAreReadByTypeIdFilledFromTheSchemaWhereTheCatalogueHasNone() {
        final Catalogue catalogue = new Catalogue(List.of(type("Logon-User", "Authenticate", "Logon"),
                type("Focus-Window", "Unknown", null).withTimelineRole("focus", TimelineRoles.FROM_GIVEN),
                type("View-File", "View", null), type("Odd-Thing", "Unknown", null)), null, null);

        final Map<String, TimelineRoles.Role> roles = TimelineRoles.byTypeId(catalogue);

        assertThat(roles.keySet()).containsExactly("Logon-User", "Focus-Window", "View-File");
        assertThat(roles.get("Logon-User").role()).isEqualTo(TimelineRole.ACTIVE);
        assertThat(roles.get("Focus-Window").from()).isEqualTo(TimelineRoles.FROM_GIVEN);
        assertThat(roles.get("View-File").kind()).isEqualTo("view");
        assertThat(TimelineRoles.byTypeId(null)).isEmpty();
    }

    @Test
    void aSetShowsNothingOfRolesWhenEveryOneIsSettled() {
        // Decided by the user 2026-12-07: no list of settled or given roles.
        final List<EventType> settled = List.of(type("Logon-User", "Authenticate", "Logon"),
                type("View-File", "View", null),
                type("Gained-Focus", "Unknown", null).withTimelineRole("focus", TimelineRoles.FROM_GIVEN));

        assertThat(TimelineRoles.table(settled)).isEmpty();
        assertThat(TimelineRoles.unsettled(settled)).isEmpty();
        assertThat(TimelineRoles.table(List.of())).isEmpty();
    }

    @Test
    void aSetShowsTheRolesTheSchemaLeavesWithTheProposalsInPlainWords() {
        final List<EventType> set = List.of(type("Logon-User", "Authenticate", "Logon"),
                type("Execute-JobScheduler", "Unknown", null).withTimelineRole("ignore", PROPOSED),
                type("Join-Call", "Unknown", null).withTimelineRole("period_start", PROPOSED,
                        new TimelinePeriod(TimelinePeriod.CALL, null)),
                type("Leave-Vpn", "Unknown", null).withTimelineRole("period_end", PROPOSED,
                        new TimelinePeriod(TimelinePeriod.REMOTE_SESSION, null)),
                type("Print-Doc", "Unknown", null).withTimelineRole("action", PROPOSED),
                type("Execute-SystemPulse", "Unknown", null),
                type("Gained-Focus", "Unknown", null).withTimelineRole("active", TimelineRoles.FROM_GIVEN));

        final String table = TimelineRoles.table(set);

        assertThat(table).isEqualTo("""
                | Event type | Proposed timeline role |
                | --- | --- |
                | Leave-Vpn | end of a remote sign-in session |
                | Execute-JobScheduler | not shown on the timeline |
                | Print-Doc | something the user does |
                | Join-Call | start of a call |
                | Execute-SystemPulse | none proposed |""");
        // No role names or period kinds (codes, with `_`), no settled or given roles.
        assertThat(table).doesNotContain("_").doesNotContain("Logon-User").doesNotContain("Gained-Focus");
    }

    @Test
    void aSetsRolesAreARowARoleNamingAtMostThreeEventTypesAlphabetically() {
        // Decided by the user 2026-12-08: a row a role, up to three event types then how many more, so the table
        // stays short however many event types a set has (the 300-type scale test showed 100 rows).
        final List<EventType> set = new ArrayList<>();
        for (int i = 1; i <= 100; i++) {
            set.add(type(String.format("Tick-Thing%03d", i), "Unknown", null));
        }
        set.add(type("ping-Probe", "Unknown", null).withTimelineRole("ignore", PROPOSED));
        set.add(type("Beat-Heart", "Unknown", null).withTimelineRole("ignore", PROPOSED));
        set.add(type("Keep-Alive", "Unknown", null).withTimelineRole("ignore", PROPOSED));
        set.add(type("Echo-Probe", "Unknown", null).withTimelineRole("ignore", PROPOSED));
        set.add(type("Switch-Window", "Unknown", null).withTimelineRole("focus", PROPOSED));

        assertThat(TimelineRoles.table(set)).isEqualTo("""
                | Event type | Proposed timeline role |
                | --- | --- |
                | Beat-Heart, Echo-Probe, Keep-Alive and 1 more | not shown on the timeline |
                | Switch-Window | window gaining focus |
                | Tick-Thing001, Tick-Thing002, Tick-Thing003 and 97 more | none proposed |""");
    }

    @Test
    void everyRoleAndWellKnownPeriodIsSaidInPlainWords() {
        assertThat(plain("action", null, "View")).isEqualTo("something the user does (view)");
        assertThat(plain("action", null, "Unknown")).isEqualTo("something the user does");
        assertThat(plain("focus", null, "Unknown")).isEqualTo("window gaining focus");
        assertThat(plain("active", null, "Unknown")).isEqualTo("user active from here");
        assertThat(plain("idle", null, "Unknown")).isEqualTo("user idle from here");
        assertThat(plain("open", null, "Unknown")).isEqualTo("something opening, such as a program starting");
        assertThat(plain("close", null, "Unknown")).isEqualTo("something closing, such as a program ending");
        assertThat(plain("ignore", null, "Unknown")).isEqualTo("not shown on the timeline");
        assertThat(plain("period_start", TimelinePeriod.REMOTE_SESSION, "Unknown"))
                .isEqualTo("start of a remote sign-in session");
        assertThat(plain("period_end", TimelinePeriod.ON_SITE, "Unknown")).isEqualTo("leaving the site");
        assertThat(plain("period_start", TimelinePeriod.ON_SITE, "Unknown")).isEqualTo("arriving on site");
        assertThat(plain("period_start", TimelinePeriod.ELEVATED, "Unknown")).isEqualTo("start of raised privileges");
        assertThat(plain("period_start", TimelinePeriod.DEVICE_ATTACHED, "Unknown")).isEqualTo("device plugged in");
        assertThat(plain("period_end", TimelinePeriod.DEVICE_ATTACHED, "Unknown")).isEqualTo("device removed");
        assertThat(plain("period_end", TimelinePeriod.CALL, "Unknown")).isEqualTo("end of a call");
        assertThat(plain("period_end", "badge zone", "Unknown")).isEqualTo("end of badge zone");
        // Every role has its words.
        TimelineRole.NAMES.forEach(name -> assertThat(plain(name, TimelinePeriod.CALL, "View")).isNotBlank());
    }

    @Test
    void aProposedRoleIsTheAgentsUntilTheUserAcceptsOrLeavesIt() {
        final Catalogue catalogue = new Catalogue(List.of(
                type("Switch-Session", "Unknown", null).withTimelineRole("focus", PROPOSED),
                type("Odd-Thing", "Unknown", null).withTimelineRole("ignore", PROPOSED),
                type("Logon-User", "Authenticate", "Logon")), null, null);

        // Proposed: shown to the user, kept over the schema, not read by a timeline.
        assertThat(TimelineRoles.unsettled(catalogue.eventTypes())).extracting(EventType::typeId)
                .containsExactly("Switch-Session", "Odd-Thing");
        assertThat(TimelineRoles.unproposed(catalogue.eventTypes())).isEmpty();
        assertThat(TimelineRoles.byTypeId(catalogue).keySet()).containsExactly("Logon-User");

        final Catalogue accepted = TimelineRoles.answered(catalogue, Set.of("Switch-Session"), true);
        assertThat(accepted.eventType("Switch-Session").timelineRoleFrom()).isEqualTo(TimelineRoles.FROM_GIVEN);
        assertThat(accepted.eventType("Odd-Thing").timelineRoleFrom()).isEqualTo(PROPOSED);
        assertThat(TimelineRoles.byTypeId(accepted).keySet()).containsExactly("Switch-Session", "Logon-User");

        final Catalogue left = TimelineRoles.answered(catalogue, Set.of("Switch-Session", "Odd-Thing",
                "Logon-User"), false);
        assertThat(left.eventType("Switch-Session").timelineRole()).isNull();
        assertThat(left.eventType("Odd-Thing").timelineRole()).isNull();
        // A role the schema settles is no proposal: left alone.
        assertThat(TimelineRoles.settled(left.eventType("Logon-User")).timelineRole()).isEqualTo("active");
        assertThat(TimelineRoles.table(left.eventTypes())).contains("| Odd-Thing, Switch-Session | none proposed |");
    }

    @Test
    void aDroppedEventTypeIsAskedNoRole() {
        // A dropped event type writes no events: no role asked.
        final List<EventType> dropped = List.of(EventType.builder()
                .typeId("Heartbeat")
                .title("t")
                .eventDetail("Unknown")
                .drop(true)
                .basis(EventType.USER_CONFIRMED)
                .confidence("high")
                .status(EventType.CONFIRMED)
                .build());
        assertThat(TimelineRoles.table(dropped)).isEmpty();
        assertThat(TimelineRoles.unproposed(dropped)).isEmpty();
    }

    @Test
    void theAgentHintAsksForProposalsAndNamesEveryRoleAndTheWellKnownPeriodKinds() {
        final String hint = TimelineRoles.agentHint();

        assertThat(hint).isEqualTo("Before confirm=true, propose a timeline_role for each (op: change), for the user "
                                   + "to accept, change or leave once they accept the set: focus, active, idle, "
                                   + "open, close, action, ignore, or period_start/period_end with a kind "
                                   + "(remote_session, on_site, elevated, device_attached, call, or another), e.g. "
                                   + "'period_start call'. " + TimelineRoles.NOT_A_USERS_ACTIVITY);
        // Decided by the user 2026-12-08: what isn't a user's activity takes ignore, over the schema's role too.
        assertThat(TimelineRoles.NOT_A_USERS_ACTIVITY).isEqualTo("An event type that isn't a user's activity "
                                                                 + "(operational noise, alerts, system health) "
                                                                 + "takes ignore, even where the schema settles its "
                                                                 + "role.");
        TimelineRole.NAMES.forEach(name -> assertThat(hint).contains(name));
        TimelinePeriod.KINDS.forEach(kind -> assertThat(hint).contains(kind));
    }

    @Test
    void theRoleIsWrittenToJsonOnlyWhenItHasOneAndReadBack() {
        final EventType plain = type("View-File", "View", null);
        assertThat(plain.toJson()).doesNotContainKeys(EventType.TIMELINE_ROLE, EventType.TIMELINE_ROLE_FROM);

        final EventType focus = plain.withTimelineRole("focus", TimelineRoles.FROM_GIVEN);
        final Map<String, Object> json = focus.toJson();
        assertThat(json).containsEntry(EventType.TIMELINE_ROLE, "focus")
                .containsEntry(EventType.TIMELINE_ROLE_FROM, TimelineRoles.FROM_GIVEN);
        assertThat(EventType.read(new ModelReader(), json, List.of())).isEqualTo(focus);
    }

    @Test
    void aRoleGivenWithoutItsSourceIsGivenAndAnUnknownRoleIsAnError() {
        final Map<String, Object> json = new LinkedHashMap<>(type("View-File", "View", null).toJson());
        json.put(EventType.TIMELINE_ROLE, "focus");
        assertThat(EventType.read(new ModelReader(), json, List.of()).timelineRoleFrom())
                .isEqualTo(TimelineRoles.FROM_GIVEN);

        json.put(EventType.TIMELINE_ROLE, "sometimes");
        final ModelReader reader = new ModelReader();
        assertThat(EventType.read(reader, json, List.of())).isNull();
        assertThat(reader.errors()).isNotEmpty();
    }

    @Test
    void aConnectStartsAndADisconnectEndsARemoteSessionByTheSchema() {
        assertThat(TimelineRoles.bySchema("Authenticate", "Connect")).contains(TimelineRole.PERIOD_START);
        assertThat(TimelineRoles.bySchema("Authenticate", "reconnect")).contains(TimelineRole.PERIOD_START);
        assertThat(TimelineRoles.bySchema("Authenticate", "Disconnect")).contains(TimelineRole.PERIOD_END);
        assertThat(TimelineRoles.periodBySchema("Authenticate", "Connect"))
                .isEqualTo(new TimelinePeriod(TimelinePeriod.REMOTE_SESSION, null));
        // A logon and a lock stay attention's, with no period.
        assertThat(TimelineRoles.bySchema("Authenticate", "Logon")).contains(TimelineRole.ACTIVE);
        assertThat(TimelineRoles.periodBySchema("Authenticate", "Logon")).isNull();
        assertThat(TimelineRoles.bySchema("Authenticate", "ScreenLock")).contains(TimelineRole.IDLE);
        // ElevatePrivilege names no end, so it stays asked.
        assertThat(TimelineRoles.bySchema("Authenticate", "ElevatePrivilege")).isEmpty();
    }

    @Test
    void aConnectFilledInAsActiveBeforeIsFilledInAgainAsARemoteSessionAndAGivenOneKept() {
        // As a catalogue written before 2026-11-26 holds it: active, from the schema.
        final EventType before = type("Connect-Vpn", "Authenticate", "Connect")
                .withTimelineRole("active", TimelineRoles.FROM_SCHEMA);

        final EventType settled = TimelineRoles.settled(before);

        assertThat(settled.timelineRole()).isEqualTo("period_start");
        assertThat(settled.timelineRoleFrom()).isEqualTo(TimelineRoles.FROM_SCHEMA);
        assertThat(settled.timelinePeriod().kind()).isEqualTo(TimelinePeriod.REMOTE_SESSION);
        // The user's own active is kept.
        final EventType given = before.withTimelineRole("active", TimelineRoles.FROM_GIVEN);
        assertThat(TimelineRoles.settled(given).timelineRole()).isEqualTo("active");
        assertThat(TimelineRoles.settled(given).timelinePeriod()).isNull();
    }

    @Test
    void aPeriodRoleIsReadByTypeIdWithItsKindAndKey() {
        final Catalogue catalogue = new Catalogue(List.of(type("Connect-Vpn", "Authenticate", "Connect"),
                type("Enter-Door", "Unknown", null).withTimelineRole("period_start", TimelineRoles.FROM_GIVEN,
                        new TimelinePeriod("on_site", "Location/Building")),
                // A period role with no kind (written by hand) is no role.
                type("Odd-Thing", "Unknown", null).withTimelineRole("period_end", TimelineRoles.FROM_GIVEN)), null,
                null);

        final Map<String, TimelineRoles.Role> roles = TimelineRoles.byTypeId(catalogue);

        assertThat(roles.keySet()).containsExactly("Connect-Vpn", "Enter-Door");
        assertThat(roles.get("Connect-Vpn").period().kind()).isEqualTo(TimelinePeriod.REMOTE_SESSION);
        assertThat(roles.get("Enter-Door").role()).isEqualTo(TimelineRole.PERIOD_START);
        assertThat(roles.get("Enter-Door").period()).isEqualTo(new TimelinePeriod("on_site", "Location/Building"));
    }

    @Test
    void aSetWhosePeriodRolesAreSettledOrGivenShowsNothing() {
        final List<EventType> set = List.of(type("Connect-Vpn", "Authenticate", "Connect"),
                type("Enter-Door", "Unknown", null).withTimelineRole("period_start", TimelineRoles.FROM_GIVEN,
                        new TimelinePeriod("on_site", null)));

        assertThat(TimelineRoles.table(set)).isEmpty();
    }

    @Test
    void aPeriodRoleIsWrittenWithItsKindAndKeyAndReadBackEitherWay() {
        final EventType door = type("Enter-Door", "Unknown", null).withTimelineRole("period_start",
                TimelineRoles.FROM_GIVEN, new TimelinePeriod("on_site", "Location/Building"));
        final Map<String, Object> json = door.toJson();
        assertThat(json).containsEntry(EventType.TIMELINE_ROLE, "period_start")
                .containsEntry(EventType.TIMELINE_PERIOD, "on_site")
                .containsEntry(EventType.TIMELINE_PERIOD_KEY, "Location/Building");
        assertThat(EventType.read(new ModelReader(), json, List.of())).isEqualTo(door);

        // The role's text form, as a proposal may give it.
        final Map<String, Object> text = new LinkedHashMap<>(type("Leave-Door", "Unknown", null).toJson());
        text.put(EventType.TIMELINE_ROLE, "period_end On Site");
        final EventType read = EventType.read(new ModelReader(), text, List.of());
        assertThat(read.timelineRole()).isEqualTo("period_end");
        assertThat(read.timelinePeriod()).isEqualTo(new TimelinePeriod("on_site", null));

        // A period role with no kind is refused; a kind on another role is dropped.
        final Map<String, Object> noKind = new LinkedHashMap<>(type("Leave-Door", "Unknown", null).toJson());
        noKind.put(EventType.TIMELINE_ROLE, "period_end");
        final ModelReader reader = new ModelReader();
        assertThat(EventType.read(reader, noKind, List.of())).isNull();
        assertThat(reader.errors()).isNotEmpty();
        noKind.put(EventType.TIMELINE_ROLE, "action");
        noKind.put(EventType.TIMELINE_PERIOD, "on_site");
        assertThat(EventType.read(new ModelReader(), noKind, List.of()).timelinePeriod()).isNull();
    }

    @Test
    void theCatalogueRecordsTheFeedsItWasCheckedAgainst() {
        final Catalogue catalogue = new Catalogue(List.of(type("View-File", "View", null)), null, null)
                .withCheckedFeeds(List.of("ACME-A", "ACME-B"));

        final Map<String, Object> json = catalogue.toJson();

        assertThat(json).containsEntry(Catalogue.CHECKED_FEEDS, List.of("ACME-A", "ACME-B"));
        assertThat(Catalogue.fromJson(json).checkedFeeds()).containsExactly("ACME-A", "ACME-B");
        assertThat(new Catalogue(List.of(), null, null).toJson()).doesNotContainKey(Catalogue.CHECKED_FEEDS);
        // Kept through the catalogue's own changes.
        assertThat(catalogue.withEventTypes(List.of()).confirmedByUser(Set.of()).checkedFeeds())
                .containsExactly("ACME-A", "ACME-B");
    }

    // Eval case 66 on Haiku (2026-12-12): "Unknown" typed in the roles form was taken for role changes, and the
    // form looped. Decided by the user 2026-12-12: words saying no change are asked again once.
    @Test
    void wordsSayAChangeOnlyWhereTheyNameAnEventTypeARoleOrAPeriod() {
        final List<EventType> set = List.of(type("Pega-Logon", "Authenticate", "Logon"),
                EventType.builder()
                        .typeId("Switch-Desk")
                        .title("Desk switch")
                        .eventDetail("Process")
                        .action("Execute")
                        .basis(EventType.AGENT_KNOWLEDGE)
                        .confidence("high")
                        .status(EventType.PROPOSED)
                        .build());

        assertThat(TimelineRoles.saysARoleChange("pega-logon starts a call", set)).isTrue();
        assertThat(TimelineRoles.saysARoleChange("The desk switch should be hidden", set)).isTrue();
        assertThat(TimelineRoles.saysARoleChange("The logon starts a remote session", set)).isTrue();
        assertThat(TimelineRoles.saysARoleChange("make it period_start on_site", set)).isTrue();
        assertThat(TimelineRoles.saysARoleChange("ignore the switches", set)).isTrue();

        assertThat(TimelineRoles.saysARoleChange("Unknown", set)).isFalse();
        assertThat(TimelineRoles.saysARoleChange("Not sure", set)).isFalse();
        // A word inside another is no match.
        assertThat(TimelineRoles.saysARoleChange("Pega-Logons are weekend activity", set)).isFalse();
        assertThat(TimelineRoles.saysARoleChange("  ", set)).isFalse();
        assertThat(TimelineRoles.saysARoleChange(null, set)).isFalse();
    }

    // A role's plain words for an event type of the element.
    private static String plain(final String role, final String periodKind, final String element) {
        final EventType type = type("T-T", element, null).withTimelineRole(role, PROPOSED,
                new TimelinePeriod(periodKind, null));
        return TimelineRoles.plain(type);
    }

    private static EventType type(final String typeId, final String element, final String action) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId)
                .eventDetail(element)
                .action(action)
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
    }
}
