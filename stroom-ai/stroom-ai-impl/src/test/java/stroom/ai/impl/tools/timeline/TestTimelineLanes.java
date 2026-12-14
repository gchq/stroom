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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.accounts.AccountLinking;
import stroom.ai.impl.tools.accounts.AccountLinking.Decision;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.timeline.TimelineLanes.Candidate;
import stroom.ai.impl.tools.timeline.TimelineLanes.Choice;
import stroom.ai.impl.tools.timeline.TimelineLanes.Kind;
import stroom.ai.impl.tools.timeline.TimelineLanes.Part;
import stroom.ai.impl.tools.timeline.TimelineLanes.Values;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.ai.impl.tools.timeline.TimelineSpans.Span;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.util.shared.NullSafe;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

/// The detail view's lanes as the user chooses them: each choice read, each span's lane and label, a linked
/// account's lanes, and the candidates a recommendation is made from.
class TestTimelineLanes {

    private static final IntFunction<String> SOURCE_NAMES = source -> source == 0
            ? "Endpoint"
            : "Proxy";

    @Test
    void everyChoiceIsRead() {
        assertThat(TimelineLanes.parse(null)).isNull();
        assertThat(TimelineLanes.parse("  ")).isNull();
        assertThat(TimelineLanes.parse("Host")).satisfies(choice -> {
            assertThat(choice.text()).isEqualTo("host");
            assertThat(choice.isDefault()).isTrue();
        });
        assertThat(TimelineLanes.parse("day").isDefault()).isTrue();
        assertThat(TimelineLanes.parse("theme").text()).isEqualTo("theme");
        // As an older Stroom named it, read as the new.
        assertThat(TimelineLanes.parse("activity")).isEqualTo(TimelineLanes.parse("theme"));
        assertThatThrownBy(() -> TimelineLanes.parse("theme+host"))
                .hasMessageContaining("can't be part of a pair");
        assertThatThrownBy(() -> TimelineLanes.parse("activity+host"))
                .hasMessageContaining("can't be part of a pair");
        assertThat(TimelineLanes.parse("source").parts()).containsExactly(new Part(Kind.SOURCE, "source"));
        assertThat(TimelineLanes.parse("ACCOUNT").parts()).containsExactly(new Part(Kind.ACCOUNT, "account"));
        assertThat(TimelineLanes.parse("combined")).satisfies(choice -> {
            assertThat(choice.combined()).isTrue();
            assertThat(choice.isDefault()).isFalse();
        });
        assertThat(TimelineLanes.parse("host + account")).satisfies(choice -> {
            assertThat(choice.text()).isEqualTo("host+account");
            assertThat(choice.parts()).extracting(Part::kind).containsExactly(Kind.HOST, Kind.ACCOUNT);
        });
        // An indexed field keeps its case; a path holding a slash is an Events XML value, below Event.
        assertThat(TimelineLanes.parse("user.Domain")).satisfies(choice -> {
            assertThat(choice.fields()).containsExactly("user.Domain");
            assertThat(choice.readsXml()).isFalse();
        });
        assertThat(TimelineLanes.parse("Event/EventSource/Device/IPAddress")).satisfies(choice -> {
            assertThat(choice.xmlPaths()).containsExactly("EventSource/Device/IPAddress");
            assertThat(choice.readsXml()).isTrue();
        });
        assertThat(TimelineLanes.parse("source+EventSource/Location/Site").parts()).extracting(Part::kind)
                .containsExactly(Kind.SOURCE, Kind.XML);
    }

    @Test
    void aChoiceThatIsntOneIsRefused() {
        assertThatThrownBy(() -> TimelineLanes.parse("host+account+source")).isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("isn't a pair");
        assertThatThrownBy(() -> TimelineLanes.parse("host+")).isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("isn't a pair");
        assertThatThrownBy(() -> TimelineLanes.parse("host+host")).isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("twice");
        assertThatThrownBy(() -> TimelineLanes.parse("combined+host")).isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("can't be part of a pair");
        assertThatThrownBy(() -> TimelineLanes.parse("by the host")).isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("isn't one of");
        assertThatThrownBy(() -> TimelineLanes.parse("EventSource//Device")).isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("isn't an Events XML path");
    }

    @Test
    void aSpansLaneIsItsEventsValueOrTheirValuesJoined() {
        final Map<String, Event> byId = events(
                event("e1", 0, "ws-01"), event("e2", 0, "ws-01"), event("e3", 1, "ws-01"));
        final Map<String, Map<String, String>> extras = Map.of("e1", Map.of("zone", "dmz"), "e2",
                Map.of("zone", "dmz"), "e3", Map.of("zone", "corp"));
        final Values values = TimelineLanes.values("jsmith", List.copyOf(byId.values()), Map.of("e1", "jsmith",
                "e2", "jsmith", "e3", "jsmith"), List.of(), extras, Map.of());
        final Span span = span(List.of("e1", "e2", "e3"), "ws-01", "Endpoint; Proxy");

        assertThat(TimelineLanes.lane(null, span, byId, values, SOURCE_NAMES)).isEqualTo("ws-01");
        assertThat(lane("host", span, byId, values)).isEqualTo("ws-01");
        assertThat(lane("source", span, byId, values)).isEqualTo("Endpoint; Proxy");
        assertThat(lane("account", span, byId, values)).isEqualTo("jsmith");
        // Several values: the most frequent first.
        assertThat(lane("zone", span, byId, values)).isEqualTo("dmz + corp");
        assertThat(lane("source+zone", span, byId, values)).isEqualTo("Endpoint + Proxy / dmz + corp");
        assertThat(lane("combined", span, byId, values)).isEqualTo("jsmith");
        assertThat(TimelineLanes.label(TimelineLanes.parse("combined"), span, byId, values, SOURCE_NAMES))
                .isEqualTo("WINWORD.EXE · ws-01 · Endpoint; Proxy · jsmith");
        assertThat(TimelineLanes.label(TimelineLanes.parse("account"), span, byId, values, SOURCE_NAMES))
                .isEqualTo("WINWORD.EXE");
        // A span whose events have no value of the field is in a lane of its own.
        final Span other = span(List.of("e1"), "ws-01", "Endpoint");
        assertThat(lane("process.name", other, byId, values)).isEqualTo("(no process.name)");
    }

    @Test
    void aSpanByAMultiValuedFieldIsDrawnInEachValuesLaneAndOneByAnyOtherPartOnce() {
        final Map<String, Event> byId = events(event("e1", 0, "ws-01"), event("e2", 0, "ws-01"));
        final Map<String, Map<String, String>> extras = Map.of("e1", Map.of("to", "bob", "zone", "dmz"), "e2",
                Map.of("to", "carol", "zone", "dmz"));
        // e1 went to bob and ann; e2 to carol alone.
        final Values values = TimelineLanes.values("jsmith", List.copyOf(byId.values()), Map.of(), List.of(),
                extras, Map.of(), Map.of("e1", Map.of("to", List.of("bob", "ann"))));
        final Span span = span(List.of("e1", "e2"), "ws-01", "Mail");

        assertThat(TimelineLanes.lanes(TimelineLanes.parse("to"), span, byId, values, SOURCE_NAMES))
                .containsExactly("ann", "bob", "carol");
        assertThat(TimelineLanes.lanes(TimelineLanes.parse("host+to"), span, byId, values, SOURCE_NAMES))
                .containsExactly("ws-01 / ann", "ws-01 / bob", "ws-01 / carol");
        // A field no event holds several values of: one lane, its values joined, as before.
        assertThat(TimelineLanes.lanes(TimelineLanes.parse("zone"), span, byId, values, SOURCE_NAMES))
                .containsExactly("dmz");
        assertThat(TimelineLanes.lanes(TimelineLanes.parse("combined"), span, byId, values, SOURCE_NAMES))
                .containsExactly("jsmith");
        assertThat(TimelineLanes.lanes(null, span, byId, values, SOURCE_NAMES)).containsExactly("ws-01");
        // A span whose events hold none: a lane of its own.
        assertThat(TimelineLanes.lanes(TimelineLanes.parse("to"), span(List.of("gone"), "ws-01", "Mail"), byId,
                values, SOURCE_NAMES)).containsExactly("ws-01");
        assertThat(TimelineLanes.candidates(List.copyOf(byId.values()), values, List.of("to"), SOURCE_NAMES))
                .filteredOn(candidate -> candidate.lanes().equals("to"))
                .singleElement().satisfies(candidate -> assertThat(candidate.values()).isEqualTo(3));
    }

    @Test
    void aLinkedAccountsLanesNameTheAccountAndAPairTheHostWithoutIt() {
        // A linked account's events have its host with the account as their host (TimelineAccounts#lane).
        final Decision admin = new Decision("jsmith_a", "jsmith", AccountLinking.Status.LINKED,
                AccountLinking.Basis.EXCEPTION, "a line", "admin", null, null, null, false);
        final Map<String, Event> byId = events(event("e1", 0, "ws-01"),
                event("e2", 0, TimelineAccounts.lane(admin, "ws-01")),
                event("e3", 0, TimelineAccounts.lane(admin, null)));
        final Values values = TimelineLanes.values("jsmith", List.copyOf(byId.values()), Map.of("e1", "jsmith",
                "e2", "JSMITH_A", "e3", "jsmith_a"), List.of(admin), Map.of(), Map.of());
        final Span own = span(List.of("e1"), "ws-01", "Endpoint");
        final Span linked = span(List.of("e2"), "ws-01 (admin jsmith_a)", "Endpoint");
        final Span hostless = span(List.of("e3"), "admin jsmith_a", "Endpoint");

        assertThat(lane("host", linked, byId, values)).isEqualTo("ws-01 (admin jsmith_a)");
        assertThat(lane("account", own, byId, values)).isEqualTo("jsmith");
        assertThat(lane("account", linked, byId, values)).isEqualTo("admin jsmith_a");
        assertThat(lane("host+account", own, byId, values)).isEqualTo("ws-01 / jsmith");
        assertThat(lane("host+account", linked, byId, values)).isEqualTo("ws-01 / admin jsmith_a");
        // An event with no host: the host part says so.
        assertThat(lane("host+account", hostless, byId, values)).isEqualTo("(no host) / admin jsmith_a");
        assertThat(TimelineLanes.account(linked, byId, values)).isEqualTo("admin jsmith_a");
    }

    @Test
    void anEventsXmlValueIsAPartAsAFieldIs() {
        final Map<String, Event> byId = events(event("e1", 0, "ws-01"), event("e2", 0, "ws-01"));
        final Values values = TimelineLanes.values("jsmith", List.copyOf(byId.values()), Map.of(), List.of(),
                Map.of(), Map.of("EventSource/Location/Site", Map.of("e1", "Leeds")));
        final Span span = span(List.of("e1", "e2"), "ws-01", "Endpoint");

        assertThat(lane("EventSource/Location/Site", span, byId, values)).isEqualTo("Leeds");
        // An event with no account recorded is the person's own.
        assertThat(lane("account", span, byId, values)).isEqualTo("jsmith");
        assertThat(lane("EventSource/Location/Site", span(List.of("e2"), "ws-01", "Endpoint"), byId, values))
                .isEqualTo("(no EventSource/Location/Site)");
    }

    @Test
    void theCandidatesPreferFewValuesCoveringMostEvents() {
        final Map<String, Event> byId = new LinkedHashMap<>();
        final Map<String, Map<String, String>> extras = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) {
            final String id = "e" + i;
            byId.put(id, event(id, i % 2, "ws-0" + (i % 3)));
            // A zone on most events (3 values), a unique id on every one (too many), a category on few.
            if (i < 36) {
                extras.put(id, new LinkedHashMap<>(Map.of("zone", "z" + (i % 3), "request.id", "r" + i)));
            } else {
                extras.put(id, new LinkedHashMap<>(Map.of("request.id", "r" + i, "category", "c" + (i % 2))));
            }
        }
        final Values values = TimelineLanes.values("jsmith", List.copyOf(byId.values()), Map.of(), List.of(),
                extras, Map.of());

        final List<Candidate> candidates = TimelineLanes.candidates(List.copyOf(byId.values()), values,
                List.of("zone", "request.id", "category"), SOURCE_NAMES);

        assertThat(candidates).extracting(Candidate::lanes, Candidate::values, Candidate::fits).containsExactly(
                tuple("source", 2, true),
                tuple("host", 3, true),
                tuple("zone", 3, true),
                tuple("category", 2, true),
                // One lane, or more than a chart draws: last.
                tuple("account", 1, false),
                tuple("request.id", 40, false));
        assertThat(candidates.get(2).coverage()).isEqualTo(0.9);
        assertThat(candidates.get(2).said()).isEqualTo("zone (3 values, 90% of events)");
        assertThat(TimelineLanes.candidates(List.of(), values, List.of(), SOURCE_NAMES)).isEmpty();
    }

    @Test
    void aSourceReadByPersonIdGivesEachEventItsLogonAccountAndOneReadByLogonIdItsMatchedAccount() {
        // Source 0 read by person id with an account field, source 1 by logon id.
        final List<Source> sources = List.of(source("Endpoint", "user.id", PersonScope.By.PERSON, "user.name"),
                source("Proxy", "UserId", PersonScope.By.LOGON, null));
        final Map<String, Event> byId = events(event("e1", 0, "ws-01"), event("e2", 0, "ws-01"),
                event("e3", 0, "ws-01"), event("e4", 1, "ws-01"));
        final Map<String, String> accountOf = Map.of("e1", "P1", "e2", "P1", "e3", "P1", "e4", "pat");
        final Map<String, Map<String, String>> extras = Map.of("e1", Map.of("user.name", "pat"), "e2",
                Map.of("user.name", "adm-pat"), "e3", Map.of(), "e4", Map.of("user.name", "someone"));

        final Map<String, String> accounts = TimelineLanes.logonAccounts(List.copyOf(byId.values()), accountOf,
                sources, extras);

        // The account field's value; the person id where an event has none; a logon source's as matched.
        assertThat(accounts).containsExactlyInAnyOrderEntriesOf(Map.of("e1", "pat", "e2", "adm-pat", "e3", "P1",
                "e4", "pat"));
        final Values values = TimelineLanes.values("P1", List.copyOf(byId.values()), accounts, List.of(),
                extras, Map.of());
        assertThat(lane("account", span(List.of("e1"), "ws-01", "Endpoint"), byId, values)).isEqualTo("pat");
        assertThat(lane("account", span(List.of("e2"), "ws-01", "Endpoint"), byId, values)).isEqualTo("adm-pat");
        assertThat(lane("host+account", span(List.of("e2"), "ws-01", "Endpoint"), byId, values))
                .isEqualTo("ws-01 / adm-pat");

        // No account field: the person id, as before.
        final List<Source> noField = List.of(source("Endpoint", "user.id", PersonScope.By.PERSON, null));
        assertThat(TimelineLanes.logonAccounts(List.of(byId.get("e1")), Map.of("e1", "P1"), noField, extras))
                .containsExactlyEntriesOf(Map.of("e1", "P1"));
    }

    @Test
    void lanesByAccountSayWhereASourceReadByPersonIdShowsThePersonId() {
        final List<Source> sources = List.of(source("Endpoint", "user.id", PersonScope.By.PERSON, null),
                source("Proxy", "user.id", PersonScope.By.PERSON, "user.name"),
                source("Mail", "UserId", PersonScope.By.LOGON, null));

        assertThat(TimelineLanes.personIdNote(TimelineLanes.parse("account"), sources, "P1")).hasValue(
                "Lanes by account show the person id (P1) for Endpoint: it is read by person id and no field "
                + "holding the logon account was found (name it with user_field, or a ## Fields 'user:' line in "
                + "the AGENTS doc), so its accounts aren't told apart.");
        assertThat(TimelineLanes.personIdNote(TimelineLanes.parse("host+account"), sources, "P1")).isPresent();
        assertThat(TimelineLanes.personIdNote(TimelineLanes.parse("combined"), sources, "P1")).isPresent();
        // Not by account, or every person source with its account field: nothing to say.
        assertThat(TimelineLanes.personIdNote(TimelineLanes.parse("host"), sources, "P1")).isEmpty();
        assertThat(TimelineLanes.personIdNote(null, sources, "P1")).isEmpty();
        assertThat(TimelineLanes.personIdNote(TimelineLanes.parse("account"), sources.subList(1, 3), "P1"))
                .isEmpty();
    }

    @Test
    void theLanesTitleNamesEachPart() {
        assertThat(TimelineLaneTitles.spans(null, "Device host name (host.name)"))
                .isEqualTo("Device host name (host.name)");
        assertThat(TimelineLaneTitles.spans("account", "Host")).isEqualTo(TimelineLaneTitles.ACCOUNT);
        assertThat(TimelineLaneTitles.spans("host+account", "HostName")).isEqualTo("HostName / Account");
        assertThat(TimelineLaneTitles.spans("user.domain", "Host")).isEqualTo("user.domain");
        assertThat(TimelineLaneTitles.spans("combined", "Host")).isEqualTo(TimelineLaneTitles.COMBINED);
    }

    private static String lane(final String lanes,
                               final Span span,
                               final Map<String, Event> byId,
                               final Values values) {
        final Choice choice = TimelineLanes.parse(lanes);
        return TimelineLanes.lane(choice, span, byId, values, SOURCE_NAMES);
    }

    private static Source source(final String name,
                                 final String userField,
                                 final PersonScope.By by,
                                 final String accountField) {
        return new Source(name, new DocRef(ElasticIndexDoc.TYPE, name), userField, JoinKeys.Kind.TEXT, List.of(),
                "host.name", null, null, null, null, null, false, List.of(), true,
                NullSafe.singletonList(accountField), List.of("P1"), by, List.of(), Map.of(), accountField);
    }

    private static Map<String, Event> events(final Event... events) {
        final Map<String, Event> byId = new LinkedHashMap<>();
        for (final Event event : events) {
            byId.put(event.id(), event);
        }
        return byId;
    }

    private static Event event(final String id, final int source, final String host) {
        return new Event(1_000L, source, id, Role.ACTION, null, host, "WINWORD.EXE", null, null, null, null, null,
                null);
    }

    private static Span span(final List<String> eventIds, final String lane, final String sources) {
        return new Span(1, TimelineSpans.Kind.ACTIVITY, 1_000L, 2_000L, "WINWORD.EXE", lane, lane, sources,
                eventIds, "time", "", false, Map.of(), "", null, null, null);
    }
}
