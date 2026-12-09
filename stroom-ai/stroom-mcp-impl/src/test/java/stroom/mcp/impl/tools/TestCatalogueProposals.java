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

import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.Placement;
import stroom.ai.impl.tools.catalogue.Way;
import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// Proposals applied to a catalogue: what is refused, and the reason the agent is shown.
class TestCatalogueProposals {

    private static final EventSchema SCHEMA = schema();

    // Chat 194: every proposal's recognised_by written as bare strings ("evt=logon"); each was refused with only
    // "Input should be a valid dictionary or instance of Condition", and the agent read the mapping guide to find
    // the form. The reason now shows the condition the agent's own text would be.
    @Test
    void aConditionWrittenAsTextIsRefusedWithTheConditionItWouldBe() {
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> proposal = Map.of(
                "op", "add",
                "type_id", "Logon-User",
                "title", "Logon",
                "description", "A user logged on to a workstation.",
                "event_detail", "Authenticate",
                "action", "Logon",
                "recognised_by", List.of(Map.of("when", List.of("evt=logon"), "names", List.of())),
                "basis", "documentation",
                "confidence", "high");

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(empty, List.of(proposal));

        assertThat(applied.refused()).singleElement().satisfies(refused -> {
            assertThat(refused.typeId()).isEqualTo("Logon-User");
            assertThat(refused.why()).contains("recognised_by.0.when.0: ")
                    .contains("\"evt=logon\" is {\"field\": \"evt\", \"equals\": \"logon\"}");
        });
    }

    // Seen with local models (2026-12-10): the same wrong recognised_by sent up to 8 times, each refused with
    // "Input should be a valid dictionary or instance of Way" and no example. A way the reading can tell is shown as
    // the way it would be; one it can't gets one filled-in recognised_by, by the field the catalogue's event types
    // are recognised by.
    @Test
    void aWayInAnotherFormIsRefusedWithOneFilledInExample() {
        final Catalogue catalogue = Catalogue.fromJson(Map.of("event_types", List.of(Map.of(
                "type_id", "Logon-User",
                "title", "Logon",
                "event_detail", "Authenticate",
                "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "evt", "equals", "logon")))),
                "basis", "agent_knowledge",
                "confidence", "high"))));
        final Map<String, Object> condition = new LinkedHashMap<>();
        condition.put("field", "evt");
        condition.put("equals", "logoff");

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(catalogue, List.of(
                logoff("recognised_by", List.of("evt=logoff")),
                logoff("recognised_by", List.of(condition)),
                logoff("recognised_by", "logoff events"),
                logoff("recognised_by", List.of("the logoff events"))));

        assertThat(applied.refused()).extracting(CatalogueProposals.Refused::why).satisfiesExactly(
                why -> assertThat(why)
                        .contains("recognised_by.0: Input should be a valid dictionary or instance of Way: ")
                        .endsWith("\"evt=logoff\" is {\"when\": [{\"field\": \"evt\", \"equals\": \"logoff\"}]}"),
                why -> assertThat(why)
                        .startsWith("recognised_by.0: A condition is given where a way is wanted: ")
                        .endsWith(" is {\"when\": [{\"field\": \"evt\", \"equals\": \"logoff\"}]}")
                        .doesNotContain("no such key"),
                why -> assertThat(why).isEqualTo("recognised_by: Input should be a valid list. E.g. recognised_by: "
                                                 + "[{\"when\": [{\"field\": \"evt\", \"equals\": \"<a value "
                                                 + "its records have>\"}]}]"),
                why -> assertThat(why).endsWith(Way.SHAPE + ". E.g. recognised_by: [{\"when\": [{\"field\": "
                                                + "\"evt\", \"equals\": \"<a value its records have>\"}]}]"));
        assertThat(applied.catalogue().eventTypes()).extracting(EventType::typeId).containsExactly("Logon-User");
    }

    private static Map<String, Object> logoff(final String key, final Object recognisedBy) {
        final Map<String, Object> proposal = new LinkedHashMap<>();
        proposal.put("op", "add");
        proposal.put("type_id", "Logoff-User");
        proposal.put("title", "Logoff");
        proposal.put("description", "A user logged off.");
        proposal.put("event_detail", "Authenticate");
        proposal.put("action", "Logoff");
        proposal.put(key, recognisedBy);
        proposal.put("basis", "agent_knowledge");
        proposal.put("confidence", "high");
        return proposal;
    }

    // Decided by the user 2026-12-07: the readers were lax, so a misspelt key was dropped unsaid (recognized_by left
    // the event type with no ways, refused only as "recognised_by is empty"). Each key no reader takes is refused,
    // naming the key it most likely meant.
    @Test
    void aKeyNoReaderTakesIsRefusedNamingTheKeyItMeant() {
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> proposal = new LinkedHashMap<>();
        proposal.put("op", "add");
        proposal.put("type_id", "Authenticate-Logon");
        proposal.put("title", "Logon");
        proposal.put("description", "A user logged on.");
        proposal.put("event_detail", "Authenticate");
        proposal.put("recognized_by", List.of(Map.of("when", List.of(Map.of("field", "evt", "equals", "logon")))));
        proposal.put("data_name", "evt");
        proposal.put("basis", "agent_knowledge");
        final Map<String, Object> wayKeys = new LinkedHashMap<>(proposal);
        wayKeys.remove("recognized_by");
        wayKeys.remove("data_name");
        wayKeys.put("type_id", "Authenticate-Logoff");
        wayKeys.put("title", "Logoff");
        wayKeys.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "evt", "equal", "logoff")),
                "name", List.of())));
        wayKeys.put("placements", List.of(Map.of("path", "User/Id", "feild", "user")));

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(empty, List.of(proposal, wayKeys));

        assertThat(applied.catalogue().eventTypes()).isEmpty();
        assertThat(applied.refused()).extracting(CatalogueProposals.Refused::why).containsExactly(
                "recognized_by: no such key, did you mean recognised_by?; data_name: no such key, a field kept as "
                + "Data goes in kept_as_data: {field: why}",
                "recognised_by.0.name: no such key, did you mean names?; recognised_by.0.when.0.equal: no such key, "
                + "did you mean equals?; placements.0.feild: no such key, did you mean field?");
    }

    // Seen in testing: "How is Drop-PEGAOperational an event type, sounds like a rule": a drop rule writes no event,
    // so it is named by a plain label, never a made-up Verb-Object TypeId.
    @Test
    void aDropRuleIsNamedByAPlainLabelItsTitleWhereNoneIsGiven() {
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> labelled = Map.of(
                "op", "add",
                "type_id", "Operational logging",
                "title", "Operational logging",
                "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "event.logger_name", "equals",
                        "x")), "names", List.of())),
                "drop", true);
        final Map<String, Object> untitled = Map.of(
                "op", "add",
                "title", "Heartbeats",
                "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "event.logger_name", "equals",
                        "hb")), "names", List.of())),
                "drop", true);
        final Map<String, Object> notADrop = Map.of(
                "op", "add",
                "type_id", "Other logging",
                "title", "Other",
                "event_detail", "Process",
                "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "event.logger_name", "equals",
                        "y")), "names", List.of())));

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(empty, List.of(labelled, untitled,
                notADrop));

        assertThat(applied.catalogue().eventTypes()).extracting(type -> type.typeId())
                .containsExactly("Operational logging", "Heartbeats");
        assertThat(applied.refused()).singleElement().satisfies(refused -> assertThat(refused.why())
                .contains("isn't Verb-Object"));
    }

    // Eval case 140 (2026-12-03): a change's recognised_by replaces the list, by design; the ways it drops are said.
    @Test
    void theWaysAChangeDropsAreSaidPerEventType() {
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> add = Map.of(
                "op", "add",
                "type_id", "Authenticate-Logon",
                "title", "Logon",
                "event_detail", "Authenticate",
                "recognised_by", List.of(way("a"), way("b"), way("c"), way("d"), way("e"), way("f"), way("g")),
                "basis", "documentation");
        final Catalogue before = CatalogueProposals.apply(empty, List.of(add)).catalogue();
        final List<Map<?, ?>> change = List.of(Map.of("op", "change", "type_id", "authenticate-logon",
                "recognised_by", List.of(way("a"), way("z"))));
        final Catalogue after = CatalogueProposals.apply(before, change).catalogue();

        assertThat(CatalogueProposals.droppedWays(before, after, change)).singleElement().asString()
                .startsWith("Authenticate-Logon: 6 of its 7 ways dropped by this change (send them in recognised_by "
                            + "to keep them): [")
                .contains("\"b\"", "\"f\"").doesNotContain("\"g\"").endsWith(" and 1 more");
        // Nothing dropped; no recognised_by given; an add or remove; an event type not in the catalogue.
        assertThat(CatalogueProposals.droppedWays(before, before, change)).isEmpty();
        assertThat(CatalogueProposals.droppedWays(before, after, List.of(Map.of("op", "change", "type_id",
                "Authenticate-Logon", "title", "x")))).isEmpty();
        assertThat(CatalogueProposals.droppedWays(before, empty, List.of(Map.of("op", "remove", "type_id",
                "Authenticate-Logon")))).isEmpty();
        assertThat(CatalogueProposals.droppedWays(before, after, List.of(Map.of("op", "change", "type_id",
                "Other-Thing", "recognised_by", List.of())))).isEmpty();
    }

    // Chat 211: kept_as_data sent for a few fields dropped those kept before, as a change replaced each key whole.
    @Test
    void aChangeMergesKeptAsDataByFieldAndRemovesAFieldGivenNull() {
        final Catalogue before = sendType(List.of(Map.of("path", "Email/Subject", "field", "event.Subject")),
                Map.of("event.A", "an internal id", "event.B", "a version"));
        final Map<String, Object> kept = new LinkedHashMap<>();
        kept.put("event.C", "a flag of the client");
        kept.put("event.A", "an internal id of the store");
        kept.put("event.B", null);

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(before, List.of(Map.of(
                "op", "change", "type_id", "Send-Email", "kept_as_data", kept)));

        assertThat(applied.refused()).isEmpty();
        final EventType type = applied.catalogue().eventTypes().getFirst();
        assertThat(type.keptAsData()).containsExactly(Map.entry("event.A", "an internal id of the store"),
                Map.entry("event.C", "a flag of the client"));
        assertThat(type.placements()).hasSize(1);
    }

    // Chat 211: placements sent for a few fields dropped those placed before.
    @Test
    void aChangeMergesPlacementsByPathAndRemovesThoseAtAPathGivenRemove() {
        final Catalogue before = sendType(List.of(
                Map.of("path", "Email/Subject", "field", "event.Subject"),
                Map.of("path", "Email/From/EmailAddress", "field", "event.From"),
                Map.of("path", "Email/To", "for_each", Map.of("array", "event.To"), "fields",
                        List.of(Map.of("path", "EmailAddress", "item", true)))), Map.of());

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(before, List.of(Map.of(
                "op", "change", "type_id", "Send-Email", "placements", List.of(
                        Map.of("path", "EventDetail/Send/Email/Subject", "field", "event.Title"),
                        Map.of("path", "Email/From/EmailAddress", "remove", true),
                        Map.of("path", "Email/To", "for_each", Map.of("array", "event.Cc"), "fields",
                                List.of(Map.of("path", "EmailAddress", "item", true))),
                        Map.of("path", "Email/Id", "field", "event.MessageId")))));

        assertThat(applied.refused()).isEmpty();
        final List<Map<String, Object>> placements = applied.catalogue().eventTypes().getFirst().placements()
                .stream().map(Placement::entry).toList();
        assertThat(placements).extracting(entry -> entry.get("field") == null
                        ? entry.get("path") + " " + entry.get("for_each")
                        : entry.get("path") + " " + entry.get("field"))
                .containsExactly("EventDetail/Send/Email/Subject event.Title",
                        "Email/To {array=event.To}",
                        "Email/To {array=event.Cc}",
                        "Email/Id event.MessageId");
    }

    @Test
    void aChangeRemovingAPlacementNothingIsAtIsRefused() {
        final Catalogue before = sendType(List.of(Map.of("path", "Email/Subject", "field", "event.Subject")),
                Map.of());

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(before, List.of(Map.of(
                "op", "change", "type_id", "Send-Email", "placements",
                List.of(Map.of("path", "Email/Bcc", "remove", true)))));

        assertThat(applied.refused()).singleElement().extracting(CatalogueProposals.Refused::why)
                .isEqualTo("placements: nothing is placed at 'Email/Bcc' to remove");
        assertThat(applied.catalogue()).isEqualTo(before);
    }

    @Test
    void aChangesOtherKeysStillReplaceTheirOwn() {
        final Catalogue before = sendType(List.of(), Map.of());

        final Catalogue after = CatalogueProposals.apply(before, List.of(Map.of(
                "op", "change", "type_id", "Send-Email", "recognised_by", List.of(way("Deliver"))))).catalogue();

        assertThat(after.eventTypes().getFirst().recognisedBy()).hasSize(1)
                .singleElement().extracting(way -> way.toJson().toString()).asString().contains("Deliver");
    }

    // Chat 211: View, Send, Create and Move proposals given an Action were all refused ("has no Action, so leave
    // action out"); the Action is left out and said so instead.
    @Test
    void anActionWhereTheActionElementHasNoneIsLeftOutAndSaidSo() {
        final Catalogue before = sendType(List.of(), Map.of());
        final Map<String, Object> view = new LinkedHashMap<>();
        view.put("op", "add");
        view.put("type_id", "View-MailItems");
        view.put("event_detail", "View");
        view.put("action", "View");
        final Map<String, Object> send = Map.of("op", "change", "type_id", "Send-Email", "action", "Send");
        final Map<String, Object> update = Map.of("op", "add", "type_id", "Update-Folder", "event_detail", "Update",
                "action", "Move");
        final Map<String, Object> logon = Map.of("op", "add", "type_id", "Authenticate-Logon", "event_detail",
                "Authenticate", "action", "Logon");

        final CatalogueProposals.ActionsLeftOut leftOut = CatalogueProposals.withoutActions(before,
                List.of(view, send, update, logon), SCHEMA);

        assertThat(leftOut.said()).containsExactly(
                "View-MailItems: action 'View' left out, as EventDetail/View has no Action (the kind stays in "
                + "type_id and description)",
                "Send-Email: action 'Send' left out, as EventDetail/Send has no Action (the kind stays in type_id "
                + "and description)",
                "Update-Folder: action 'Move' left out, as EventDetail/Update has no Action; Move is an action "
                + "element of its own: event_detail Move, if that is what the records are (the kind stays in "
                + "type_id and description)");
        assertThat(new LinkedHashMap<Object, Object>(leftOut.proposals().get(0))).doesNotContainKey("action")
                .containsEntry("event_detail", "View");
        assertThat(new LinkedHashMap<Object, Object>(leftOut.proposals().get(1))).containsEntry("action", null);
        assertThat(leftOut.proposals().get(3)).isSameAs(logon);
        // The change applied: the event type keeps no Action.
        final Catalogue after = CatalogueProposals.apply(before, leftOut.proposals().subList(1, 2)).catalogue();
        assertThat(after.eventTypes().getFirst().action()).isNull();
    }

    @Test
    void anActionTheElementAllowsOrNoSchemaLeavesTheProposalsAsSent() {
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final List<Map<?, ?>> proposals = List.of(Map.of("op", "add", "type_id", "Authorise-Role", "event_detail",
                "Authorise", "action", "Create"));

        // Authorise takes only Request or Modify: still refused by the check, not left out here.
        assertThat(CatalogueProposals.withoutActions(empty, proposals, SCHEMA).said()).isEmpty();
        assertThat(CatalogueProposals.withoutActions(empty, proposals, null).proposals()).isEqualTo(proposals);
    }

    // Chat 211: a basis written as a note was refused with "Input should be 'draft', 'agent_knowledge', ...", and
    // the agent needed two rounds to send one of them.
    @Test
    void aBasisWrittenAsANoteIsRefusedPlainlyNamingEachBasisAndWhatItIsFor() {
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> proposal = new LinkedHashMap<>();
        proposal.put("op", "add");
        proposal.put("type_id", "Send-Email");
        proposal.put("event_detail", "Send");
        proposal.put("recognised_by", List.of(way("Send")));
        proposal.put("basis", "Audit records with Operation Send");

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(empty, List.of(proposal));

        assertThat(applied.refused()).singleElement().extracting(CatalogueProposals.Refused::why).asString()
                .isEqualTo("basis: 'Audit records with Operation Send' is no basis: a basis says only where the "
                           + "event type comes from, and is one of draft (the draft's seed, as the evidence lists "
                           + "it), agent_knowledge (what you know of the product), documentation (the vendor's "
                           + "documentation), user_named (the user named this type in the chat), user_confirmed "
                           + "(the user's, given only by their form, or with a drop "
                           + "they asked for) or existing_pipeline (read back from a pipeline the build started "
                           + "from). What the records are goes in description, a doubt in doubt")
                .doesNotContain("Input should be");
        // Each basis is still read, and none given is the agent's knowledge.
        proposal.put("basis", "documentation");
        assertThat(CatalogueProposals.apply(empty, List.of(proposal)).catalogue().eventTypes().getFirst().basis())
                .isEqualTo("documentation");
        proposal.remove("basis");
        assertThat(CatalogueProposals.apply(empty, List.of(proposal)).catalogue().eventTypes().getFirst().basis())
                .isEqualTo("agent_knowledge");
    }

    @Test
    void documentationAsABasisIsRefusedWhereTheBuildKeepsNone() {
        // Decided by the user 2026-12-05 (eval case 56 on Haiku): agent_knowledge, or the documentation recorded first.
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> proposal = new LinkedHashMap<>();
        proposal.put("op", "add");
        proposal.put("type_id", "Send-Email");
        proposal.put("event_detail", "Send");
        proposal.put("recognised_by", List.of(way("Send")));
        proposal.put("basis", "documentation");

        final CatalogueProposals.Applied none = CatalogueProposals.apply(empty, List.of(proposal), Set.of(),
                List.of(), false);
        final CatalogueProposals.Applied kept = CatalogueProposals.apply(empty, List.of(proposal), Set.of(),
                List.of(), true);

        assertThat(none.catalogue().eventTypes()).isEmpty();
        assertThat(none.refused()).singleElement().extracting(CatalogueProposals.Refused::why).asString()
                .startsWith("basis documentation is for event types from documentation the build keeps or "
                            + "references");
        assertThat(kept.refused()).isEmpty();
        assertThat(kept.catalogue().eventTypes()).singleElement().extracting(EventType::basis)
                .isEqualTo("documentation");
        // Another basis, or a change giving none, is as before.
        proposal.put("basis", "agent_knowledge");
        assertThat(CatalogueProposals.apply(empty, List.of(proposal), Set.of(), List.of(), false).refused()).isEmpty();
    }

    // Eval case 109 on Haiku (2026-12-08): the agent proposed roles for vpn-login and vpn-logout, which the
    // schema's table settles (Authenticate Logon and Logoff); each proposal displaced the schema's role, and the
    // user's Accept replaced it. Decided by the user 2026-12-08: refused, unless the user asked for that role.
    @Test
    void aRoleProposedForAnEventTypeTheSchemaSettlesIsRefusedUnlessTheUserAskedForIt() {
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> logon = new LinkedHashMap<>();
        logon.put("op", "add");
        logon.put("type_id", "Logon-Vpn");
        logon.put("title", "VPN sign-in");
        logon.put("description", "A user signed in to the VPN.");
        logon.put("event_detail", "Authenticate");
        logon.put("action", "Logon");
        logon.put("recognised_by", List.of(way("login")));
        logon.put("basis", "agent_knowledge");
        logon.put("confidence", "high");
        final Catalogue catalogue = CatalogueProposals.apply(empty, List.of(logon)).catalogue();
        final Map<String, Object> proposal = new LinkedHashMap<>(Map.of("op", "change", "type_id", "Logon-Vpn",
                "timeline_role", "period_start", "timeline_period", "remote_session"));

        final CatalogueProposals.Applied refused = CatalogueProposals.apply(catalogue, List.of(proposal));

        assertThat(refused.refused()).singleElement().satisfies(one -> assertThat(one.why())
                .contains("the schema settles its timeline role (Authenticate Logon: user active from here)")
                .contains("role_said_by_user: true"));
        assertThat(refused.catalogue().eventType("Logon-Vpn").timelineRole()).isNull();

        // The user asked for it: proposed, for them to accept in the set's form; the marker itself not kept.
        proposal.put("role_said_by_user", true);
        final CatalogueProposals.Applied asked = CatalogueProposals.apply(catalogue, List.of(proposal));
        assertThat(asked.refused()).isEmpty();
        final EventType kept = asked.catalogue().eventType("Logon-Vpn");
        assertThat(kept.timelineRole()).isEqualTo("period_start");
        assertThat(kept.timelineRoleFrom()).isEqualTo("proposed");
        assertThat(kept.toJson()).doesNotContainKey("role_said_by_user");

        // An add giving a role the schema settles is refused alike.
        final Map<String, Object> added = new LinkedHashMap<>(logon);
        added.put("type_id", "Logoff-Vpn");
        added.put("action", "Logoff");
        added.put("timeline_role", "focus");
        assertThat(CatalogueProposals.apply(catalogue, List.of(added)).refused()).singleElement()
                .satisfies(one -> assertThat(one.why()).contains("Authenticate Logoff: user idle from here"));
    }

    @Test
    void ignoreIsProposedOverARoleTheSchemaSettlesWithoutTheUsersMark() {
        // Decided by the user 2026-12-08: operational noise and alerts the schema settles as an action were left on
        // the timeline, the agent's ignore refused.
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> health = new LinkedHashMap<>();
        health.put("op", "add");
        health.put("type_id", "Alert-Health");
        health.put("title", "Health check");
        health.put("description", "The gateway reported its health.");
        health.put("event_detail", "Alert");
        health.put("recognised_by", List.of(way("health")));
        health.put("basis", "agent_knowledge");
        health.put("confidence", "high");
        health.put("timeline_role", "ignore");

        final CatalogueProposals.Applied applied = CatalogueProposals.apply(empty, List.of(health));

        assertThat(applied.refused()).isEmpty();
        final EventType kept = applied.catalogue().eventType("Alert-Health");
        assertThat(kept.timelineRole()).isEqualTo("ignore");
        assertThat(kept.timelineRoleFrom()).isEqualTo("proposed");

        // Another role over the schema's is still refused, the refusal naming ignore as the one allowed.
        final Map<String, Object> asFocus = new LinkedHashMap<>(Map.of("op", "change", "type_id", "Alert-Health",
                "timeline_role", "focus"));
        assertThat(CatalogueProposals.apply(applied.catalogue(), List.of(asFocus)).refused()).singleElement()
                .satisfies(one -> assertThat(one.why()).contains("the schema settles its timeline role (Alert: "
                                                                 + "something the user does (alert))")
                        .contains("ignore"));
    }

    // A catalogue of one Send-Email event type with the placements and kept_as_data given.
    private static Catalogue sendType(final List<Map<String, Object>> placements, final Map<String, String> kept) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", "Send-Email");
        type.put("title", "Send email");
        type.put("description", "A user sent an email.");
        type.put("event_detail", "Send");
        type.put("recognised_by", List.of(way("Send")));
        type.put("basis", "agent_knowledge");
        type.put("confidence", "high");
        type.put("placements", placements);
        type.put("kept_as_data", kept);
        final Catalogue empty = Catalogue.fromJson(Map.of("event_types", List.of()));
        final Map<String, Object> add = new LinkedHashMap<>(type);
        add.put("op", "add");
        final CatalogueProposals.Applied applied = CatalogueProposals.apply(empty, List.of(add));
        assertThat(applied.refused()).isEmpty();
        return applied.catalogue();
    }

    private static EventSchema schema() {
        try (final InputStream in = TestConfirmedEventTypes.class.getResourceAsStream("event-logging-v4.1.0.xsd")) {
            return EventSchema.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, Object> way(final String action) {
        return Map.of("when", List.of(Map.of("field", "action", "equals", action)), "names", List.of());
    }
}
