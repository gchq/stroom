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

import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemasWorld;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The catalogue's checks that need no records.
class TestCatalogueValidation {

    private static final EventSchema SCHEMA = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);

    @Test
    void aGoodCatalogueHasNoProblems() {
        final Catalogue catalogue = catalogue(null,
                type("Update-Password", "Password change", way(equalsTo("event.eventType", "Password change"))),
                type("Authenticate-Logon", "Logon", way(equalsTo("event.eventType", "Logon")),
                        way(startsWith("message", "Login:"))));

        assertThat(CatalogueValidation.problems(catalogue, SCHEMA)).isEmpty();
    }

    @Test
    void typeIdsAreVerbObjectAndUniqueAndTitlesUnique() {
        final Catalogue catalogue = catalogue(null,
                type("Update-Password", "Password change", way(equalsTo("a", "1"))),
                type("Update-Password", "password change", way(equalsTo("a", "2"))),
                type("Logon", "Logon", way(equalsTo("a", "3"))));

        assertThat(said(catalogue)).containsExactly(
                "Update-Password: type_id 'Update-Password' is given to two event types: each has its own",
                "Update-Password: title 'password change' is Update-Password's too: each event type has its own",
                "Logon: type_id 'Logon' isn't Verb-Object: a verb and what it acts on, each starting with a capital "
                + "letter, letters and digits only, joined by '-' (Update-Password, Process-SOAPRequest)");
    }

    @Test
    void onlyASoleEventTypeIsRecognisedByEveryRecord() {
        assertThat(said(catalogue(null, type("Process-Request", "Request")))).isEmpty();
        assertThat(said(catalogue(null, type("Process-Request", "Request", new Way(List.of(), List.of())))))
                .isEmpty();

        assertThat(said(catalogue(null, type("Process-Request", "Request"),
                type("Process-Response", "Response", new Way(List.of(), List.of()), way(equalsTo("a", "1"))))))
                .containsExactly("Process-Request: recognised_by is empty: only an event type that is its source's "
                                 + "only one is recognised by every record; give the conditions its records meet"
                                 + ", e.g. recognised_by: [{\"when\": [{\"field\": \"a\", \"equals\": "
                                 + "\"<a value its records have>\"}]}]",
                        "Process-Response#0: this way of recognising it has no conditions: only a sole event type is "
                        + "recognised by every record");
    }

    @Test
    void aDropRuleNeedsConditionsEvenAlone() {
        // Seen in a PEGA chat (2026-12-03): a lone drop rule with no conditions was recorded, dropping every record.
        final EventType none = EventType.builder()
                .typeId("Operational")
                .title("Operational")
                .drop(true)
                .basis(EventType.USER_CONFIRMED)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType emptyWay = EventType.builder()
                .typeId("Heartbeats")
                .title("Heartbeats")
                .recognisedBy(List.of(new Way(List.of(), List.of())))
                .drop(true)
                .basis(EventType.USER_CONFIRMED)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        assertThat(said(catalogue(null, none))).containsExactly("Operational: recognised_by is empty: a drop rule "
                                                                + "with no conditions drops every record, so nothing "
                                                                + "would be translated; give the conditions its "
                                                                + "records meet, e.g. recognised_by: [{\"when\": "
                                                                + "[{\"field\": \"<field>\", \"equals\": \"<a "
                                                                + "value its records have>\"}]}]");
        assertThat(said(catalogue(null, emptyWay))).containsExactly("Heartbeats#0: this way of recognising it has no "
                                                                    + "conditions: a drop rule with none drops every "
                                                                    + "record");
    }

    @ParameterizedTest
    @ValueSource(strings = {"event.log_type", "event/log_type", "event//log_type", "event/Log/log_type",
            "event>log_type", "system"})
    void noConditionIsOnTheSourceTypeFieldInAnyOfItsSpellings(final String field) {
        final Catalogue catalogue = catalogue("system + event>log_type | event>xml:@type",
                type("Process-Request", "Request", way(equalsTo(field, "Integration"), equalsTo("a", "1"))),
                type("Process-Response", "Response", way(equalsTo("a", "2"))));

        // The field named, and where it was recorded and how it is changed (seen in testing: the refusal didn't say
        // which field the build had recorded).
        assertThat(said(catalogue)).singleElement().asString().startsWith("Process-Request#0: condition on " + field
                                                                          + ": it ")
                .contains("the build's source type field (system + event>log_type | event>xml:@type, recorded by "
                          + "the survey; survey_feed source_type_field= changes it");
        assertThat(CatalogueValidation.onSourceTypeField("system + event>log_type | event>xml:@type",
                "event//@type")).isTrue();
        assertThat(CatalogueValidation.onSourceTypeField("event>log_type", "event.level")).isFalse();
        assertThat(CatalogueValidation.onSourceTypeField("event>log_type", "log_type")).isFalse();
        assertThat(CatalogueValidation.onSourceTypeField(null, "event.log_type")).isFalse();
    }

    @Test
    void aConditionOnTheSourceTypeFieldIsAllowedInAGroupOfSeveralSourceTypes() {
        // Decided 2026-12-04: within a group of several source types the source type field tells the group's records
        // apart; in a group of one it can't (every record holds the one value), so it is still refused there.
        final EventType byType = type("Process-Request", "Request", way(equalsTo("event.log_type", "Integration"),
                equalsTo("a", "1")));
        final Catalogue several = new Catalogue(List.of(byType), null, new Catalogue.Scope("event>log_type",
                List.of("Integration", "Security")));
        final Catalogue one = new Catalogue(List.of(byType), null, new Catalogue.Scope("event>log_type",
                List.of("Integration")));

        assertThat(said(several)).isEmpty();
        assertThat(said(one)).singleElement().asString().startsWith("Process-Request#0: condition on event.log_type: "
                                                                    + "it reads the build's source type field");
    }

    @Test
    void captureNamesAreOneARegexGroupAndUniqueInTheBuild() {
        final Catalogue catalogue = catalogue(null,
                type("Process-Request", "Request", new Way(List.of(matches("message", "^Request: (\\w+) (\\S+)")),
                        List.of("method", "path"))),
                type("Process-Response", "Response", new Way(List.of(matches("message", "^Response: (\\d+)")),
                        List.of("status", "path"))),
                type("Process-Fault", "Fault", new Way(List.of(equalsTo("level", "ERROR")), List.of("code"))));

        assertThat(said(catalogue)).containsExactly(
                "Process-Response#0: names has 2 name(s) for the regex's 1 capture group(s): one name a group",
                "Process-Response#0: name 'path' is Process-Request's too: capture names are unique in the build",
                "Process-Fault#0: names name a matches condition's capture groups: this way has 0 matches "
                + "conditions, not one: remove names, or give it exactly one matches condition with named groups");
    }

    @Test
    void regexesAreXPathsAndShort() {
        final Catalogue catalogue = catalogue(null,
                type("Process-Request", "Request", way(matches("message", "^(?<m>\\w+)"))),
                type("Process-Response", "Response", way(matches("message", "x".repeat(501)))));

        final List<String> said = said(catalogue);
        assertThat(said.getFirst()).startsWith("Process-Request#0: the regex of message XPath regular expressions "
                                               + "have no named groups and no lookaround");
        assertThat(said.get(1)).startsWith("Process-Response#0: the regex of message is 501 characters long, at "
                                           + "most 500");
    }

    @Test
    void droppingIsTheUsersWordAndTheSeedIsNeverConfirmedButByTheUser() {
        final EventType noise = EventType.builder()
                .typeId("Process-Heartbeat")
                .title("Heartbeat")
                .recognisedBy(List.of(way(equalsTo("a", "hb"))))
                .drop(true)
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType seed = EventType.builder()
                .typeId("Update-Password")
                .title("Password")
                .eventDetail("Update")
                .recognisedBy(List.of(way(equalsTo("a", "pw"))))
                .basis(EventType.DRAFT)
                .confidence("high")
                .status(EventType.CONFIRMED)
                .build();

        assertThat(said(catalogue(null, noise, seed))).containsExactly(
                "Process-Heartbeat: drop is the user's word only: a drop rule is made when the user says so in the "
                + "form (basis user_confirmed)",
                "Update-Password: basis draft is the draft's seed, never confirmed but by the user in the form");
        assertThat(said(catalogue(null, noise.droppedByUser(), seed.confirmedByUser()))).isEmpty();
    }

    // Seen in testing: "How is Drop-PEGAOperational an event type, sounds like a rule": a drop rule writes no event,
    // so its TypeId is a plain label, never Verb-Object.
    @Test
    void aDropRulesTypeIdIsAPlainLabelStillUnique() {
        final EventType operational = EventType.builder()
                .typeId("PEGA operational logging")
                .title("Operational")
                .recognisedBy(List.of(way(equalsTo("a", "op"))))
                .drop(true)
                .basis(EventType.USER_CONFIRMED)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType again = EventType.builder()
                .typeId("PEGA operational logging")
                .title("Operational again")
                .recognisedBy(List.of(way(equalsTo("a", "op2"))))
                .drop(true)
                .basis(EventType.USER_CONFIRMED)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType notADrop = EventType.builder()
                .typeId("PEGA operational logging")
                .title("Kept")
                .eventDetail("Process")
                .recognisedBy(List.of(way(equalsTo("a", "kept"))))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        assertThat(said(catalogue(null, operational))).isEmpty();
        assertThat(said(catalogue(null, operational, again))).containsExactly("PEGA operational logging: type_id "
                                                                              + "'PEGA operational logging' is given "
                                                                              + "to two event types: each has its "
                                                                              + "own");
        assertThat(said(catalogue(null, notADrop))).singleElement().asString().contains("isn't Verb-Object");
    }

    @Test
    void whatItMeansIsCheckedAgainstTheSchema() {
        final EventType alert = EventType.builder()
                .typeId("Alert-Intrusion")
                .title("Intrusion")
                .eventDetail("Alert")
                .action("Modify")
                .success("true")
                .recognisedBy(List.of(way(equalsTo("a", "1"))))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType authorise = EventType.builder()
                .typeId("Authorise-Role")
                .title("Role")
                .eventDetail("Authorise")
                .action("Delete")
                .affectedAs("Mailbox")
                .recognisedBy(List.of(way(equalsTo("a", "2"))))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType nonsense = EventType.builder()
                .typeId("Frobnicate-Thing")
                .title("Thing")
                .eventDetail("Frobnicate")
                .recognisedBy(List.of(way(equalsTo("a", "3"))))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        final List<String> said = said(catalogue(null, alert, authorise, nonsense));

        assertThat(said).anySatisfy(problem -> assertThat(problem).isEqualTo("Alert-Intrusion: event type "
                                                                             + "Alert-Intrusion: EventDetail/Alert has "
                                                                             + "no Outcome, so leave success out"));
        assertThat(said).anySatisfy(problem -> assertThat(problem).contains("Authorise-Role: event type "
                                                                            + "Authorise-Role: EventDetail/Authorise/"
                                                                            + "Action takes only"));
        assertThat(said).anySatisfy(problem -> assertThat(problem).contains("affected_as 'Mailbox' isn't under "
                                                                            + "Authorise"));
        assertThat(said).anySatisfy(problem -> assertThat(problem).startsWith("Frobnicate-Thing: event type "
                                                                              + "Frobnicate-Thing: 'Frobnicate' is "
                                                                              + "not an EventDetail action element"));
        // No schema, no meaning checks.
        assertThat(CatalogueValidation.problems(catalogue(null, alert, authorise, nonsense), null)).isEmpty();
    }

    @Test
    void anActionThatIsAnActionElementOfItsOwnIsSaidToBeOne() {
        // Seen in eval case 56 on Haiku (2026-11-20): mail moved to Deleted Items proposed as Update with the action
        // Move, told only to leave action out, kept as Update: Move is an action element of its own.
        final EventType moved = EventType.builder()
                .typeId("Move-ToDeletedItems")
                .title("Moved")
                .eventDetail("Update")
                .action("Move")
                .recognisedBy(List.of(way(equalsTo("a", "1"))))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType other = EventType.builder()
                .typeId("Update-Thing")
                .title("Thing")
                .eventDetail("Update")
                .action("Frobnicate")
                .recognisedBy(List.of(way(equalsTo("a", "2"))))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        assertThat(said(catalogue(null, moved, other))).containsExactly(
                "Move-ToDeletedItems: event type Move-ToDeletedItems: EventDetail/Update has no Action, so leave "
                + "action out; Move is an action element of its own: event_detail Move, if that is what the records "
                + "are",
                "Update-Thing: event type Update-Thing: EventDetail/Update has no Action, so leave action out");
    }

    @Test
    void anEventTypeItsConditionsSingleOutNamesItsActionElement() {
        // Seen in eval case 56 on Haiku (2026-11-20): seven event types proposed with an action but no event_detail,
        // confirmed by the user as "Unknown", then every save refused ("writes EventDetail/Unknown ... yet its
        // conditions single these records out"), and the build stuck between the two.
        final EventType none = EventType.builder()
                .typeId("Read-Mail")
                .title("Mail read")
                .action("Read")
                .recognisedBy(List.of(way(equalsTo("Operation", "MailItemsAccessed"))))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType unknown = EventType.builder()
                .typeId("Send-Mail")
                .title("Mail sent")
                .eventDetail("Unknown")
                .recognisedBy(List.of(way(equalsTo("Operation", "Send"))))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        assertThat(said(catalogue(null, none, unknown))).containsExactly(
                "Read-Mail: event type Read-Mail: no event_detail, so its records would be translated as Unknown, "
                + "which the translation refuses for records its conditions single out: give the action element "
                + "that describes them (Authenticate, View, Create, Update, Delete, Send, Network/Permit...)",
                "Send-Mail: event type Send-Mail: no event_detail, so its records would be translated as Unknown, "
                + "which the translation refuses for records its conditions single out: give the action element "
                + "that describes them (Authenticate, View, Create, Update, Delete, Send, Network/Permit...)");
        // A sole event type recognised by every record, and one dropped, need none.
        final EventType sole = EventType.builder()
                .typeId("Process-Line")
                .title("Line")
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        assertThat(said(catalogue(null, sole))).isEmpty();
        final EventType dropped = EventType.builder()
                .typeId("Process-Heartbeat")
                .title("Heartbeat")
                .recognisedBy(List.of(way(equalsTo("Operation", "Ping"))))
                .drop(true)
                .basis(EventType.USER_CONFIRMED)
                .confidence("high")
                .status(EventType.CONFIRMED)
                .build();
        assertThat(said(catalogue(null, dropped, type("Process-Request", "Request", way(equalsTo("Operation",
                "Run")))))).isEmpty();
    }

    // Seen in a SAP onboarding test (2026-12-11): a way's two conditions on one field with different values, meant
    // as either, recognised no record.
    @Test
    void aWayWhoseConditionsCanNeverHoldTogetherIsRefused() {
        assertThat(said(catalogue(null,
                type("Process-Request", "Request", way(equalsTo("col1", "A"), equalsTo("col1", "B"))),
                type("Process-Response", "Response", way(equalsTo("col1", "C"))))))
                .containsExactly("Process-Request#0: this way never matches: col1 can't both be 'A' and be 'B'. A "
                                 + "way's conditions must all hold: for records with either, give each its own way, "
                                 + "or one condition (one_of for several values)");
    }

    private static List<String> said(final Catalogue catalogue) {
        final List<String> out = new ArrayList<>();
        CatalogueValidation.problems(catalogue, SCHEMA).forEach(problem -> out.add(problem.typeId()
                                                                                  + (problem.way() >= 0
                ? "#" + problem.way()
                : "") + ": " + problem.problem()));
        return out;
    }

    private static Catalogue catalogue(final String sourceTypeField, final EventType... types) {
        return new Catalogue(List.of(types), null, new Catalogue.Scope(sourceTypeField, List.of()));
    }

    private static EventType type(final String typeId, final String title, final Way... ways) {
        return EventType.builder()
                .typeId(typeId)
                .title(title)
                .eventDetail("Process")
                .recognisedBy(List.of(ways))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
    }

    private static Way way(final Condition... conditions) {
        return new Way(List.of(conditions), List.of());
    }

    private static Condition equalsTo(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "equals", value));
    }

    private static Condition startsWith(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "starts_with", value));
    }

    private static Condition matches(final String field, final String regex) {
        return Condition.fromJson(Map.of("field", field, "matches", regex));
    }
}
