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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.catalogue.CatalogueValidation.Problem;
import stroom.ai.impl.tools.draft.LocalCheck;
import stroom.ai.impl.tools.generation.MappingFacts;
import stroom.ai.impl.tools.generation.ModelReader;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemasWorld;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// Typed placements checked in the catalogue's check: the path the schema's below the action element, the field one the
/// records hold, repetition that fits, values the element takes once converted; the elements the schema requires that
/// nothing is placed at refuse confirmation; a high share of Data is only worth a look. The records are shaped as
/// Microsoft 365's audit log's: JSON whose `event` holds the audit record.
class TestPlacementCheck {

    private static final EventSchema SCHEMA = EventSchema.parse(HeldSchemasWorld.XSD_4_1_0);
    private static final TranslationMapping READING = CatalogueSample.reading("json", null, null, null, null, null,
            null);

    @Test
    void placementsThatFitAreAcceptedWithTheirFillRates() {
        final EventType send = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                Map.of("path", "Destination/User", "for_each", Map.of("array", "event.Recipients"),
                        "fields", List.of(Map.of("path", "EmailAddress", "item", true))),
                placement("Payload/Email/Subject", "event.Subject")));

        final CatalogueCheckResult check = check(send);

        assertThat(check.problems()).isEmpty();
        assertThat(check.unplaced()).isEmpty();
        assertThat(check.refused()).isFalse();
        assertThat(check.typing().get("Send-Mail").fill()).containsEntry("event.UserId", "3 of 3")
                .containsEntry("event.Subject", "3 of 3");
        assertThat(check.typing().get("Send-Mail").typed()).isEqualTo(3);
        // Each field's distinct values, placed and Data, for a value map to cover; never in the JSON.
        assertThat(check.typing().get("Send-Mail").values())
                .containsEntry("event.Subject", List.of("Report 0", "Report 1", "Report 2"))
                .containsEntry("event.ResultStatus", List.of("Succeeded"));
        assertThat(typingJson(check, "Send-Mail")).doesNotContainKey("values");
    }

    @Test
    void aPlacementWhoseFieldNoneOfItsRecordsFillIsRefused() {
        // A field other event types' records hold, empty in all of this one's, writes nothing.
        final EventType send = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                placement("Payload/Email/Subject", "event.Subject")));
        final EventType withDefault = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                withKeys(placementMap("Payload/Email/Subject", "event.Size"), "default", "(none)")));

        assertThat(said(check(send).problems())).isEmpty();
        final EventType empty = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                placement("Payload/Email/Subject", "event.Size")));
        assertThat(said(check(empty).problems())).singleElement().asString()
                .contains("placement 'Payload/Email/Subject'", "event.Size", "0 of its 3 records");
        assertThat(said(check(withDefault).problems())).as("its default written instead").isEmpty();
    }

    @Test
    void aPlacementWhoseFieldItsRecordsHoldEmptyOrAnUnseenWayMayHoldIsNotRefused() {
        // A reason only failures give, empty in every sampled record of the type. And a type recognised two ways, one
        // no sampled record takes, whose records hold the field the other's don't.
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            lines.add(line("Disable", "UserId", "jo@acme.com", "Reason", ""));
        }
        lines.add(line("Enable", "UserId", "jo@acme.com", "Reason", "Insufficient privileges"));
        final CatalogueSample sample = CatalogueSample.read(READING, String.join("\n", lines), null,
                LocalCheck.JSON_PARSER_CUT, null);
        final EventType disable = type("Update-Account", "Update", "Disable", List.of(
                placement("After/User/Id", "event.UserId"), placement("Outcome/Description", "event.Reason")));
        final EventType twoWays = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                placement("Payload/Email/Subject", "event.Size"))).copy()
                .recognisedBy(List.of(way("Send"), way("SendAs"))).build();

        assertThat(said(CatalogueCheck.check(catalogue(disable), sample, SCHEMA).problems())).isEmpty();
        assertThat(said(check(twoWays).problems())).isEmpty();
    }

    @Test
    void aSearchsQueryWhoseAdvancedTermsHoldThemselvesIsCheckedWithoutEndlessExamples() {
        // A search's advanced query holds And, Or and Not, which hold themselves and need nothing more: the example
        // of where a value goes below Query mustn't recurse without end (a StackOverflowError).
        // A search event type with Data fields to account for is told the elements its action element has, Query's
        // children among them.
        final EventType search = type("Search-Mail", "Search", "MailItemsAccessed", List.of(
                placement("Query/Raw", "event.Subject")));

        assertThat(check(search).typing().get("Search-Mail").toAccount().elements())
                .anySatisfy(line -> assertThat(line).startsWith("Query: "));
    }

    @Test
    void aPathTheSchemaHasntBelowTheActionElementIsRefusedSayingWhatItAllows() {
        final EventType view = type("View-MailItems", "View", "MailItemsAccessed", List.of(
                placement("Email/Topic", "event.Subject")));

        assertThat(said(check(view).problems())).singleElement().asString()
                .contains("placement 'Email/Topic'", "has no child 'Topic'", "Subject");
    }

    @Test
    void aPathToAnElementHoldingOthersOrToDataIsRefused() {
        final EventType view = type("View-MailItems", "View", "MailItemsAccessed", List.of(
                placement("Email/From", "event.UserId"),
                placement("Data", "event.Subject")));

        assertThat(said(check(view).problems())).satisfiesExactlyInAnyOrder(
                problem -> assertThat(problem).contains("Email/From holds elements, not a value",
                        "Email/From/EmailAddress"),
                problem -> assertThat(problem).contains("Data is Data", "kept as Data anyway"));
    }

    @Test
    void aFieldTheRecordsHaventIsRefusedNamingTheNearestRecordField() {
        // Affected given as MailboxOwnerUPN, the records' field event.MailboxOwnerUPN.
        final EventType view = EventType.builder()
                .typeId("View-MailItems")
                .title("View mail")
                .eventDetail("View")
                .affected("MailboxOwnerUPN")
                .affectedAs("User/Id")
                .recognisedBy(List.of(way("MailItemsAccessed")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final EventType misspelt = type("View-Folder", "View", "FolderBind", List.of(
                placement("Email/Subject", "event.Subjet")));

        assertThat(said(check(view, misspelt).problems())).satisfiesExactlyInAnyOrder(
                problem -> assertThat(problem).contains("affected MailboxOwnerUPN",
                        "no record has the field MailboxOwnerUPN", "event.MailboxOwnerUPN"),
                problem -> assertThat(problem).contains("no record has the field event.Subjet", "event.Subject"));
    }

    @Test
    void anActorTheRecordsHaventIsRefusedNamingTheFieldsItMayHaveMeant() {
        // An actor given as initiatedBy.user, an object of the records rather than a field; recorded unchecked, the
        // draft would then write the common user in its place and only note why (an actor must be a field of the
        // records, as classify_kinds refuses others).
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            lines.add(ToolJson.dumps(Map.of("event", Map.of("Operation", "Update user.", "Initiator",
                    Map.of("Id", "g-" + n, "Upn", "jo@acme.com"), "Targets", List.of(Map.of("Id", "t-" + n))))));
        }
        final CatalogueSample sample = CatalogueSample.read(READING, String.join("\n", lines), null,
                LocalCheck.JSON_PARSER_CUT, null);
        final EventType anObject = EventType.builder()
                .typeId("Update-User")
                .title("Update user")
                .eventDetail("Update")
                .actor("event.Initiator")
                .recognisedBy(List.of(way("Update user.")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .placements(List.of(placement(placement("After/User/Id", "event.Initiator.Upn"))))
                .build();
        final EventType misspelt = anObject.copy().actor("event.Initiator.Upm").build();
        final EventType aField = anObject.copy().actor("event.Initiator.Upn").build();
        final EventType aList = anObject.copy().actor("event.Targets").build();

        final CatalogueCheckResult refused = CatalogueCheck.check(catalogue(anObject), sample, SCHEMA);
        assertThat(refused.refused()).isTrue();
        assertThat(said(refused.problems())).singleElement().asString()
                .contains("Update-User", "actor 'event.Initiator' holds fields of its own", "event.Initiator.Id",
                        "event.Initiator.Upn");
        assertThat(said(CatalogueCheck.check(catalogue(misspelt), sample, SCHEMA).problems())).singleElement()
                .asString().contains("actor 'event.Initiator.Upm'", "no record has the field event.Initiator.Upm",
                        "event.Initiator.Upn");
        assertThat(said(CatalogueCheck.check(catalogue(aList), sample, SCHEMA).problems())).singleElement()
                .asString().contains("actor 'event.Targets' holds items with fields of their own");
        assertThat(said(CatalogueCheck.check(catalogue(aField), sample, SCHEMA).problems())).isEmpty();
    }

    @Test
    void anActorOfAnEventTypeWithNoSampledRecordIsLeftUnchecked() {
        // One from the documentation: its actor may be a field this sample never holds.
        final EventType documented = type("Delete-Mail", "Delete", "HardDelete", List.of(
                placement("Email/Subject", "event.Subject"))).copy().actor("event.Deleter").build();

        assertThat(said(check(documented).problems())).isEmpty();
    }

    @Test
    void anEventTypeWithNoSampledRecordHasItsFieldsLeftUncheckedButItsPathsChecked() {
        // One from the documentation: its fields may be ones this sample never holds.
        final EventType documented = type("Delete-Mail", "Delete", "HardDelete", List.of(
                placement("Email/Subject", "event.HardDeletedSubject")));
        final EventType badPath = type("Delete-Folder", "Delete", "FolderDelete", List.of(
                placement("Folder/Heading", "event.FolderName")));

        assertThat(said(check(documented, badPath).problems())).singleElement().asString()
                .contains("Delete-Folder", "has no child 'Heading'");
    }

    @Test
    void severalValuesWhereTheElementTakesOneAreRefusedWithForEachSuggested() {
        final EventType one = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                placement("Destination/User/EmailAddress", "event.Recipients"),
                placement("Payload/Email/From/EmailAddress", "event.Recipients")));

        assertThat(said(check(one).problems())).satisfiesExactlyInAnyOrder(
                // Destination's User repeats: the first only, without repeat.
                problem -> assertThat(problem).contains("Destination/User/EmailAddress", "holds several values",
                        "repeat: true"),
                problem -> assertThat(problem).contains("Payload/Email/From/EmailAddress", "takes one",
                        "for_each"));
    }

    @Test
    void aForEachOnAnElementTheSchemaHasOnceIsRefused() {
        final EventType send = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                placement("Destination/User/EmailAddress", "event.UserId"),
                Map.of("path", "Payload/Email/From", "for_each", Map.of("array", "event.Recipients"),
                        "fields", List.of(Map.of("path", "EmailAddress", "item", true)))));

        assertThat(said(check(send).problems())).singleElement().asString()
                .contains("for_each writes Payload/Email/From once per item", "an element that repeats");
    }

    @Test
    void valuesTheElementRefusesAreNamedWithTheFixAndPassOnceConverted() {
        final EventType bad = type("View-Folder", "View", "FolderBind", List.of(
                placement("Folder/Size", "event.Size"),
                placement("Folder/Created", "event.Created")));

        assertThat(said(check(bad).problems())).satisfiesExactlyInAnyOrder(
                problem -> assertThat(problem).contains("Folder/Size", "an xs:nonNegativeInteger", "'12 KB'",
                        "transform: digits", "or leave the field as Data"),
                problem -> assertThat(problem).contains("Folder/Created", "an xs:dateTime", "'01/11/2026 10:00'",
                        "time_format"));

        final EventType converted = type("View-Folder", "View", "FolderBind", List.of(
                withKeys(placement("Folder/Size", "event.Size"), "transform", "digits"),
                withKeys(placement("Folder/Created", "event.Created"), "time_format", "dd/MM/yyyy HH:mm")));
        assertThat(check(converted).problems()).isEmpty();
    }

    @Test
    void addressesWithPortsPlacedAtAnIpAddressAreGivenTheExtractThatSplitsThem() {
        // '203.0.113.10:443' refused at Destination/Device/IPAddress needs a word of splitting it into the address
        // and the port.
        final List<String> lines = List.of(
                line("Connect", "UserId", "jo@acme.com", "Vserver", "203.0.113.10:443"),
                line("Connect", "UserId", "jo@acme.com", "Vserver", "203.0.113.11:8443"));
        final CatalogueSample sample = CatalogueSample.read(READING, String.join("\n", lines), null,
                LocalCheck.JSON_PARSER_CUT, null);
        final EventType connect = type("Connect-Session", "Network/Connect", "Connect", List.of(
                placement("Source/Device/HostName", "event.UserId"),
                placement("Destination/Device/IPAddress", "event.Vserver")));

        final List<String> said = said(CatalogueCheck.check(catalogue(connect), sample, SCHEMA).problems());

        assertThat(said).singleElement().asString()
                .contains("Destination/Device/IPAddress", "'203.0.113.10:443'")
                .contains("its values are an address and a port: split them with an extract in the reading ("
                          + "{field: 'event.Vserver', regex: '^(.+):(\\d+)$', names: ['event.Vserver.address', "
                          + "'event.Vserver.port']}), then place event.Vserver.address at Destination/Device/IPAddress "
                          + "and event.Vserver.port at Destination/Device/Port");
    }

    @Test
    void aValueOutsideAnEnumerationIsRefusedWithAMapSuggested() {
        final EventType logon = EventType.builder()
                .typeId("Authenticate-Logon")
                .title("Logon")
                .eventDetail("Authenticate")
                .action("Logon")
                .actor("event.UserId")
                .recognisedBy(List.of(way("UserLoggedIn")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .placements(List.of(placement(placementMap("LogonType", "event.LogonType"))))
                .build();

        assertThat(said(check(logon).problems())).singleElement().asString()
                .contains("LogonType", "one of", "'Web'", "give map:");
    }

    @Test
    void anElementTheSchemaRequiresThatNothingIsPlacedAtRefusesConfirmationOnly() {
        final EventType update = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of());
        final EventType send = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId")));
        final EventType view = type("View-MailItems", "View", "MailItemsAccessed", List.of());

        final CatalogueCheckResult check = check(update, send, view);

        assertThat(check.problems()).isEmpty();
        // Only the sets these are in are refused: the catalogue's other sets can still be confirmed.
        assertThat(check.refused()).isFalse();
        assertThat(check.unplacedOf(List.of("send-mail"))).singleElement()
                .satisfies(problem -> assertThat(problem.typeId()).isEqualTo("Send-Mail"));
        assertThat(said(check.unplaced())).satisfiesExactlyInAnyOrder(
                problem -> assertThat(problem).contains("event type Update-InboxRule",
                        "EventDetail/Update/After is required by the schema", "give a placement"),
                problem -> assertThat(problem).contains("event type Send-Mail",
                        "EventDetail/Send/Destination is required by the schema",
                        // What it takes, every one: no example to copy.
                        "Destination: User/Id, Device/Id", "{path: 'Destination/<that element>'"),
                problem -> assertThat(problem).contains("event type View-MailItems",
                        "EventDetail/View needs one of", "Email"));
        assertThat(check.toJson()).containsKey("unplaced");

        final EventType placedUpdate = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of(
                placement("After/Object/Name", "event.Subject")));
        final EventType placedSend = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                withKeys(placement("Destination/User/EmailAddress", "event.Recipients"), "repeat", true)));
        final EventType placedView = type("View-MailItems", "View", "MailItemsAccessed", List.of(
                placement("Email/Subject", "event.Subject")));
        final CatalogueCheckResult placed = check(placedUpdate, placedSend, placedView);
        assertThat(placed.unplaced()).isEmpty();
        assertThat(placed.unplacedOf(List.of("Update-InboxRule", "Send-Mail", "View-MailItems"))).isEmpty();
    }

    @Test
    void anElementBelowOnePlacedIsRequiredTooAndTheActionAndActorCount() {
        // Authenticate's Action and its user, written from action and actor, need no placement.
        final EventType logon = EventType.builder()
                .typeId("Authenticate-Logon")
                .title("Logon")
                .eventDetail("Authenticate")
                .action("Logon")
                .actor("event.UserId")
                .recognisedBy(List.of(way("UserLoggedIn")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        assertThat(check(logon).unplaced()).isEmpty();

        final EventType noAction = EventType.builder()
                .typeId("Authenticate-Logon")
                .title("Logon")
                .eventDetail("Authenticate")
                .recognisedBy(List.of(way("UserLoggedIn")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        assertThat(said(check(noAction).unplaced())).satisfiesExactlyInAnyOrder(
                problem -> assertThat(problem).contains("EventDetail/Authenticate/Action is required"),
                problem -> assertThat(problem).contains("EventDetail/Authenticate needs one of User, Device, Group"));
    }

    @Test
    void anElementRequiredBelowAChoiceTheCatalogueTookNamesTheOtherChoicesThere() {
        // A Move's folder placed through Association, whose required Objects would otherwise be said to be empty one
        // level deeper each round, round after round, when Move/Source offers Folder itself.
        final EventType move = type("Move-Folder", "Move", "FolderBind", List.of(
                placement("Source/Association/Objects/Association/Name", "event.Subject"),
                placement("Destination/Folder/Path", "event.Subject")));

        final List<String> unplaced = said(check(move).unplaced());

        assertThat(unplaced).singleElement().asString()
                .contains("EventDetail/Move/Source/Association/Objects/Association/Objects is required by the "
                          + "schema")
                .contains("Source takes one of: Association, Banner, Chat, Configuration, Criteria, Document, "
                          + "Email, File, Folder,")
                .contains("Resource; a placement there may go straight to the one the value is (e.g. "
                          + "Source/<that element>/Id), not through Association")
                .doesNotContain("Source/Banner");
        // The message stays short: the choices capped.
        assertThat(unplaced.getFirst()).hasSizeLessThan(1_200);

        // A placement one level up: the same choices named, those of the shallowest choice the placements took.
        final EventType deeper = type("Move-Folder", "Move", "FolderBind", List.of(
                placement("Source/Association/Name", "event.Subject"),
                placement("Destination/Folder/Path", "event.Subject")));
        assertThat(said(check(deeper).unplaced())).singleElement().asString()
                .contains("Source/Association/Objects", "Source takes one of: Association,");

        // A placement straight to the object: nothing required is left.
        final EventType direct = type("Move-Folder", "Move", "FolderBind", List.of(
                placement("Source/Folder/Path", "event.Subject"),
                placement("Destination/Folder/Path", "event.Subject")));
        assertThat(check(direct).unplaced()).isEmpty();
    }

    @Test
    void aChoiceBranchOfSeveralMembersIsNeededWholeAndListedAsOne() {
        // A schema (4.1.0, changed) whose Authenticate holds one of [User, Device] (User required within the branch,
        // Device not) or Group, as event-logging 3.x's EventSource holds one of [Device, Client, Server] or Door.
        final String authenticate = "name=\"AuthenticateComplexType\"";
        final String xsd = wrapped(HeldSchemasWorld.XSD_4_1_0, authenticate, "User", "Device");
        final int deviceAt = xsd.indexOf("<xs:element name=\"Device\"", xsd.indexOf(authenticate));
        final EventSchema branched = EventSchema.parse(xsd.substring(0, deviceAt) + xsd.substring(deviceAt)
                .replaceFirst("minOccurs=\"1\"", "minOccurs=\"0\""));

        final EventType nothing = logonType(List.of());
        assertThat(said(CatalogueCheck.check(catalogue(nothing), sample(), branched).unplaced()))
                .singleElement().asString()
                .contains("EventDetail/Authenticate needs one of [User, Device], Group");

        // Device given: its branch is taken, and User, required within it, is said by itself.
        final EventType device = logonType(List.of(placement("Device/Id", "event.UserId")));
        assertThat(said(CatalogueCheck.check(catalogue(device), sample(), branched).unplaced()))
                .singleElement().asString()
                .contains("EventDetail/Authenticate/User is required by the schema beside Device")
                .doesNotContain("needs one of");

        // Both members of the branch go together.
        final EventType both = logonType(List.of(placement("User/Id", "event.UserId"),
                placement("Device/Id", "event.UserId")));
        assertThat(CatalogueCheck.check(catalogue(both), sample(), branched).unplaced()).isEmpty();
    }

    @Test
    void theOtherChoicesNamedBelowATakenMemberListABranchOfSeveralAsOne() {
        // 4.1.0 changed: MultiObjectGroup's Association and Banner in one branch of its choice.
        final EventSchema branched = EventSchema.parse(wrapped(HeldSchemasWorld.XSD_4_1_0,
                "<xs:group name=\"MultiObjectGroup\">", "Association", "Banner"));
        final EventType move = type("Move-Folder", "Move", "FolderBind", List.of(
                placement("Source/Association/Objects/Association/Name", "event.Subject"),
                placement("Destination/Folder/Path", "event.Subject")));

        // Banner is required within the branch too (minOccurs 1), and said so; the hint is on the empty Objects.
        assertThat(said(CatalogueCheck.check(catalogue(move), sample(), branched).unplaced()))
                .filteredOn(problem -> problem.contains("Association/Objects is required"))
                .singleElement().asString()
                .contains("Source takes one of: [Association, Banner], Chat, Configuration,")
                .contains("not through Association");
    }

    @Test
    void aNestedElementsLeavesAreAllListedNotOnlyItsFirst() {
        // `Source/Device/Id` alone in the schema's elements would hide Device's IPAddress, and the addresses be
        // placed in Device/Id.
        final EventType permit = type("Permit-Traffic", "Network/Permit", "Send", List.of());

        final List<String> elements = check(permit).typing().get("Permit-Traffic").toAccount().elements();

        // One line a child of the action element, Device's leaves all listed in Source's and Destination's.
        assertThat(elements).as(String.join("\n", elements))
                .anySatisfy(line -> assertThat(line).startsWith("Source (required): Application, ")
                        .contains("Device/{Id, Name, HostName, IPAddress, MACAddress, Port}"))
                .anySatisfy(line -> assertThat(line).startsWith("Destination")
                        .contains("Device/{Id, Name, HostName, IPAddress, MACAddress, Port}"))
                .noneMatch(line -> line.contains("Device/Id"));
        // Bounded: it goes to the model once for each action element a check's event types have.
        assertThat(String.join("; ", elements).length()).isLessThan(1_200);
    }

    @Test
    void aRequiredElementHoldingOthersIsExampledByWhatItTakesNotItsFirstLeaf() {
        // An example such as {path: 'Source/Device/Id', ...} gets copied, and the addresses placed in Device/Id.
        final EventType permit = type("Permit-Traffic", "Network/Permit", "Send", List.of());

        final List<String> unplaced = said(check(permit).unplaced());

        assertThat(unplaced).anySatisfy(problem -> assertThat(problem)
                .contains("EventDetail/Network/Permit/Source is required by the schema",
                        "Source/Device: Id, Name, HostName, IPAddress, MACAddress, Port")
                .doesNotContain("{path: 'Source/Device/Id'"));
        // A required leaf is still exampled by itself.
        final EventType logon = EventType.builder()
                .typeId("Authenticate-Logon")
                .title("Logon")
                .eventDetail("Authenticate")
                .actor("event.UserId")
                .recognisedBy(List.of(way("UserLoggedIn")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        assertThat(said(check(logon).unplaced())).anySatisfy(problem -> assertThat(problem)
                .contains("EventDetail/Authenticate/Action is required", "{path: 'Action'"));
    }

    @Test
    void anElementTheDraftsCommonEntriesWriteBelowTheActionElementCounts() {
        // The user authenticating written in common, for every Authenticate event.
        final EventType logon = EventType.builder()
                .typeId("Authenticate-Logon")
                .title("Logon")
                .eventDetail("Authenticate")
                .action("Logon")
                .recognisedBy(List.of(way("UserLoggedIn")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();
        final CatalogueCheck.Drafted inCommon = CatalogueCheck.Drafted.of(Map.of("common", List.of(
                Map.of("path", "EventDetail/Authenticate/User/Id", "field", "event.UserId"))));

        assertThat(said(check(logon).unplaced())).singleElement().asString()
                .contains("EventDetail/Authenticate needs one of User, Device, Group");
        assertThat(inCommon.commonPaths()).containsExactly("EventDetail/Authenticate/User/Id");
        assertThat(CatalogueCheck.check(catalogue(logon), sample(), SCHEMA, inCommon).unplaced()).isEmpty();
    }

    @Test
    void dataFieldsToAccountForRefuseNothing() {
        // Listed for the agent to account for, never refused, nothing said to the user.
        final EventType view = type("View-MailItems", "View", "MailItemsAccessed", List.of(
                placement("Email/Subject", "event.Subject")));

        final CatalogueCheckResult check = check(view);

        assertThat(check.refused()).isFalse();
        final CatalogueCheckResult.Typing typing = check.typing().get("View-MailItems");
        // Who acted and the subject.
        assertThat(typing.typed()).isEqualTo(2);
        assertThat(typing.data()).isGreaterThanOrEqualTo(5);
        assertThat(typing.toAccount()).isNotNull();
        assertThat(check.worthALookOf("View-MailItems")).isEmpty();
    }

    @Test
    void anEventTypesDataFieldsAreListedWithTheSchemasElements() {
        // Otherwise only what the schema requires is placed, the rest kept as Data, as nothing tells the agent which
        // elements the schema has.
        final EventType view = type("View-MailItems", "View", "MailItemsAccessed", List.of(
                placement("Email/Subject", "event.Subject")));

        final Map<String, Object> toAccount = toAccount(check(view), "View-MailItems");
        // Small: it goes to the model with every check (EventSource's elements among them).
        assertThat(ToolJson.dumps(toAccount).length()).as(ToolJson.dumps(toAccount)).isLessThan(1_200);

        assertThat(strings(toAccount.get("data")))
                .contains("event.MailboxOwnerUPN (1/1, e.g. 'al@acme.com')", "event.ClientIP (1/1, e.g. '10.0.0.9')")
                // The vendor code recognising it, the field placed and who acted aren't listed.
                .noneMatch(field -> field.startsWith("event.Operation ") || field.startsWith("event.Subject ")
                                    || field.startsWith("event.UserId "));
        // The event type's own fields first, those most records hold alike last (otherwise the list begins with the
        // fields every audit record carries, and the ones the schema has homes for are cut off).
        final List<String> named = strings(toAccount.get("data")).stream()
                .map(field -> field.substring(0, field.indexOf(' ')))
                .toList();
        assertThat(named.getFirst()).isEqualTo("event.MailboxOwnerUPN");
        assertThat(named.indexOf("event.LogonType")).isLessThan(named.indexOf("event.ClientIP"))
                .isLessThan(named.indexOf("event.OrganizationId"));
        // Its action element's children, one line each, said once for the check: the objects named, each one's own
        // leaves said once too, and a boolean leaf with the values it takes.
        assertThat(String.valueOf(toAccount.get("event_detail")))
                .isEqualTo("View (its elements: check.elements_by_detail.View)");
        final CatalogueCheckResult.DataToAccount account = check(view).typing().get("View-MailItems").toAccount();
        assertThat(account.elements())
                .anySatisfy(line -> assertThat(line).startsWith("one of the objects ").contains("Email, File"))
                .anySatisfy(line -> assertThat(line).startsWith("Outcome: Success{true|false}, Permitted{true|false}"))
                .noneMatch(line -> line.startsWith("Data") || line.startsWith("Meta"));
        assertThat(account.objects()).containsKeys("(every object)", "Email", "File");
        assertThat(account.objects().get("Email")).contains("Subject", "From (a User)");
        assertThat(account.objects().get("(every object)")).startsWith("Type, Id, Name, Description");
    }

    @Test
    void theDataFieldsToAccountForAreCappedInTheResultShownOnly() {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("Operation", "FolderBind");
        event.put("UserId", "jo@acme.com");
        for (int i = 0; i < 30; i++) {
            event.put("Field" + i, "a value long enough to be shortened in the example " + i);
        }
        final EventType view = type("View-Folder", "View", "FolderBind", List.of());
        final CatalogueSample sample = CatalogueSample.read(READING, ToolJson.dumps(Map.of("event", event)), null,
                LocalCheck.JSON_PARSER_CUT, null);

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(view), sample, SCHEMA);
        final Map<String, Object> toAccount = toAccount(check, "View-Folder");

        final List<String> data = strings(toAccount.get("data"));
        assertThat(data).hasSize(13);
        assertThat(data.getLast()).startsWith("… 18 more: the saved listing");
        assertThat(data.getFirst()).endsWith("…')");
        assertThat(ToolJson.dumps(toAccount).length()).isLessThan(1_700);
        // The listing saved whole lists every one.
        assertThat(check.typing().get("View-Folder").toAccount().data()).hasSize(30);
    }

    @Test
    void dataFieldsKeptWithWhyAreAccountedForWhateverTheirShare() {
        // A share-of-fields note would be a false alarm, and one under the share would say nothing. Every Data field
        // is listed until accounted for: placed, or kept as Data with why.
        final List<Map<String, Object>> placements = List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                Map.of("path", "Destination/User", "for_each", Map.of("array", "event.Recipients"),
                        "fields", List.of(Map.of("path", "EmailAddress", "item", true))),
                placement("Payload/Email/Subject", "event.Subject"));
        final EventType send = type("Send-Mail", "Send", "Send", placements);
        final Map<String, String> why = new LinkedHashMap<>();
        for (final String field : List.of("event.Workload", "event.ResultStatus", "event.OrganizationId",
                "event.RecordType", "event.Version")) {
            why.put(field, "the audit log's own bookkeeping: no element means it");
        }
        final EventType mostKept = send.copy().keptAsData(why).build();
        final Map<String, String> all = new LinkedHashMap<>(why);
        all.put("event.ClientIP", "kept beside the common client address");
        final EventType allKept = send.copy().keptAsData(all).build();

        assertThat(strings(toAccount(check(send), "Send-Mail").get("data"))).hasSize(6);
        final Map<String, Object> some = typingJson(check(mostKept), "Send-Mail");
        assertThat(strings(JsonValues.mapOrEmpty(some.get(CatalogueCheckResult.TO_ACCOUNT)).get("data")))
                .singleElement().asString().startsWith("event.ClientIP (3/3, e.g. '10.0.0.");
        assertThat(some).containsEntry("kept_as_data", 5);
        final Map<String, Object> none = typingJson(check(allKept), "Send-Mail");
        assertThat(none).doesNotContainKey(CatalogueCheckResult.TO_ACCOUNT).containsEntry("kept_as_data", 6);
        assertThat(check(allKept).refused()).isFalse();
    }

    @Test
    void aFieldKeptAsDataThatNoRecordHasIsRefusedAndOneWithoutWhyDoesNotRead() {
        final EventType send = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                placement("Payload/Email/Subject", "event.Subject")));

        assertThat(said(check(send.copy().keptAsData(Map.of("event.ClientIp", "kept")).build()).problems()))
                .singleElement().asString().contains("kept_as_data 'event.ClientIp': no record has the field "
                                                     + "event.ClientIp", "event.ClientIP");
        final ModelReader reader = new ModelReader();
        final Map<String, Object> json = new LinkedHashMap<>(send.toJson());
        json.put(EventType.KEPT_AS_DATA, Map.of("event.ClientIP", " "));
        assertThat(EventType.read(reader, json, List.of())).isNull();
        assertThat(reader.errors().toString()).contains("kept_as_data 'event.ClientIP' needs why it is kept as Data");
        json.put(EventType.KEPT_AS_DATA, List.of("event.ClientIP"));
        assertThat(EventType.read(new ModelReader(), json, List.of())).isNull();
        json.put(EventType.KEPT_AS_DATA, Map.of("event.ClientIP", "kept beside the common address"));
        assertThat(EventType.read(new ModelReader(), json, List.of()).toJson().get(EventType.KEPT_AS_DATA))
                .isEqualTo(Map.of("event.ClientIP", "kept beside the common address"));
    }

    @Test
    void valuesAreTransformedAsTheXsltTransformsThem() {
        assertThat(PlacementCheck.transformed("strip_domain", "ACME\\jo")).isEqualTo("jo");
        assertThat(PlacementCheck.transformed("strip_domain", "jo@acme.com")).isEqualTo("jo");
        assertThat(PlacementCheck.transformed("domain", "jo@acme.com")).isEqualTo("acme.com");
        assertThat(PlacementCheck.transformed("domain", "ACME\\jo")).isEqualTo("ACME");
        assertThat(PlacementCheck.transformed("digits", "12 KB")).isEqualTo("12");
        assertThat(PlacementCheck.transformed("trim", "  a   b ")).isEqualTo("a b");
        assertThat(PlacementCheck.transformed(null, "As is")).isEqualTo("As is");
    }

    @Test
    void aPlacementIsReadInTheMappingsFormAndOtherKeysAreRefused() {
        final ModelReader reader = new ModelReader();
        assertThat(Placement.read(reader, Map.of("path", "Email/Subject", "field", "a", "data_name", "Subject"),
                List.of())).isNull();
        assertThat(reader.errors()).singleElement().satisfies(error -> assertThat(error.message())
                .contains("not data_name"));

        final ModelReader twoInputs = new ModelReader();
        assertThat(Placement.read(twoInputs, Map.of("path", "Email/Subject", "field", "a", "value", "b"),
                List.of())).isNull();

        final Placement read = Placement.read(new ModelReader(), Map.of("path", "EventDetail/Send/Payload/Email/To",
                "for_each", Map.of("split", "to", "on", ";"), "fields", List.of(Map.of("path", "EmailAddress",
                        "item", true)), "also_data", true), List.of());
        assertThat(read.pathBelow("Send")).isEqualTo("Payload/Email/To");
        assertThat(read.pathBelow("View")).isNull();
        assertThat(read.writes("Send")).containsExactly("Payload/Email/To/EmailAddress");
        assertThat(read.inputs()).containsExactly("to");
        assertThat(read.alsoData()).isTrue();
        assertThat(read.mappingEntry("Send")).containsEntry("path", "EventDetail/Send/Payload/Email/To")
                .doesNotContainKey("also_data");
    }

    @Test
    void aRequiredElementReadByAnXpathIsPlacedWithItsValuesSaidAsNotChecked() {
        // The inbox rule's Name read by an xpath out of the Parameters array.
        final Map<String, Object> byXpath = new LinkedHashMap<>();
        byXpath.put("path", "After/Object/Name");
        byXpath.put("xpath", "*[@key='event']/*[@key='Subject']");
        final EventType update = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of(byXpath));

        final CatalogueCheckResult check = check(update);

        assertThat(check.problems()).isEmpty();
        assertThat(check.unplaced()).isEmpty();
        assertThat(said(check.notChecked())).singleElement().asString()
                .contains("placement 'After/Object/Name'", "values aren't checked here", "xpath");
        assertThat(update.placements().getFirst().said()).startsWith("xpath *[@key='event']");
        assertThat(update.placements().getFirst().mappingEntry("Update"))
                .containsEntry("path", "EventDetail/Update/After/Object/Name")
                .containsEntry("xpath", "*[@key='event']/*[@key='Subject']");
    }

    @Test
    void anXpathPlacementsPathIsStillChecked() {
        final Map<String, Object> byXpath = new LinkedHashMap<>();
        byXpath.put("path", "After/Object/Heading");
        byXpath.put("xpath", "*[@key='event']/*[@key='Subject']");
        final Map<String, Object> toData = new LinkedHashMap<>();
        toData.put("path", "After/Object/Data");
        toData.put("xpath", "*[@key='event']/*[@key='Subject']");

        final CatalogueCheckResult check = check(type("Update-InboxRule", "Update", "UpdateInboxRules",
                List.of(byXpath, toData)));

        assertThat(said(check.problems())).satisfiesExactlyInAnyOrder(
                problem -> assertThat(problem).contains("After/Object/Heading", "has no child 'Heading'"),
                problem -> assertThat(problem).contains("After/Object/Data is Data"));
        assertThat(check.notChecked()).isEmpty();
    }

    @Test
    void aLookupPlacementHasItsKeyFieldCheckedAndItsValuesSaidAsNotChecked() {
        final EventType send = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                Map.of("path", "Destination/User/Id", "lookup", Map.of("map", "USER_TO_ID", "field",
                        "event.UserId"))));
        final EventType misspelt = type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                Map.of("path", "Destination/User/Id", "lookup", Map.of("map", "USER_TO_ID", "field",
                        "event.UsrId"))));

        final CatalogueCheckResult check = check(send);
        assertThat(check.problems()).isEmpty();
        assertThat(check.unplaced()).isEmpty();
        assertThat(said(check.notChecked())).singleElement().asString()
                .contains("placement 'Destination/User/Id'", "values aren't checked here");
        assertThat(send.placements().get(1).inputs()).containsExactly("event.UserId");

        assertThat(said(check(misspelt).problems())).singleElement().asString()
                .contains("no record has the field event.UsrId", "event.UserId");
    }

    @Test
    void anXpathOrALookupIsOneInputAmongTheOthers() {
        final ModelReader both = new ModelReader();
        assertThat(Placement.read(both, Map.of("path", "Email/Subject", "field", "a", "xpath", "b"), List.of()))
                .isNull();
        assertThat(both.errors()).singleElement().satisfies(error -> assertThat(error.message())
                .contains("give one of", "xpath, lookup, pair (one pair of a name/value list, by its name) or "
                          + "change"));

        final ModelReader badLookup = new ModelReader();
        final Placement noMap = Placement.read(badLookup, Map.of("path", "Destination/User/Id", "lookup",
                Map.of("field", "event.UserId")), List.of());
        // Read as a placement; the mapping's own reading of it refuses the lookup without a map in the check.
        assertThat(noMap).isNotNull();
        assertThat(said(check(type("Send-Mail", "Send", "Send", List.of(
                placement("Source/User/EmailAddress", "event.UserId"),
                Map.of("path", "Destination/User/Id", "lookup", Map.of("field", "event.UserId"))))).problems()))
                .singleElement().asString().contains("placement 'Destination/User/Id'", "map");
    }

    @Test
    void anEventTypeWrittenBeforePlacementsReadsAndWritesAsItDid() {
        final Map<String, Object> old = new LinkedHashMap<>(EventType.builder()
                .typeId("Delete-Records")
                .title("Delete records")
                .eventDetail("Delete")
                .affected("record")
                .affectedAs("Document/Id")
                .recognisedBy(List.of(way("purge")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build().toJson());

        assertThat(old).doesNotContainKey(EventType.PLACEMENTS);
        final EventType read = EventType.read(new ModelReader(), old, List.of());
        assertThat(read.placements()).isEmpty();
        assertThat(read.allPlacements()).singleElement().satisfies(placement -> {
            assertThat(placement.path()).isEqualTo("Document/Id");
            assertThat(placement.field()).isEqualTo("record");
        });
    }


    @Test
    void aPlacementInEventSourceIsCheckedAsTheOthersAre() {
        // event.ClientInfoString ("Client=OWA") names the client application, which belongs at EventSource/Client
        // rather than kept as Data.
        final EventType logon = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId"),
                placement("EventSource/Client/Name", "event.ClientInfoString")));
        final EventType misspelt = type("View-Folder", "View", "FolderBind", List.of(
                placement("EventSource/Client/Nmae", "event.ClientInfoString")));

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(logon, misspelt), clientSample(), SCHEMA);

        assertThat(said(check.problems())).singleElement().asString()
                .contains("View-Folder", "placement 'EventSource/Client/Nmae'", "has no child 'Nmae'");
        assertThat(check.typing().get("Authenticate-Logon").fill()).containsEntry("event.ClientInfoString",
                "1 of 1");
    }

    // A code naming the component that wrote the record goes to a Data of EventSource's System (a logger's class) or
    // Device (an appliance's module), placed by the agent.
    @Test
    void aFieldPlacedAtADataOfEventSourceIsAcceptedWhereTheSchemaHasIt() {
        final EventType logon = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId"),
                placement("EventSource/System/Data", "event.ClientInfoString"),
                placement("EventSource/Device/Data", "event.ClientIP")));
        final CatalogueCheck.Drafted inCommon = CatalogueCheck.Drafted.of(Map.of("common", List.of(
                Map.of("path", "EventSource/System/Data", "data_name", "env_code", "field", "event.UserId"))));

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(logon), clientSample(), SCHEMA, inCommon);

        assertThat(check.problems()).isEmpty();
        assertThat(check.typing().get("Authenticate-Logon").fill()).containsEntry("event.ClientInfoString",
                "1 of 1").containsEntry("event.ClientIP", "1 of 1");

        // 3.5.2's System has no Data; its EventSource and Device have.
        final EventSchema schema352 = EventSchema.parse(resource(
                "/stroom/ai/impl/tools/generation/event-logging-v3.5.2.xsd"));
        assertThat(said(CatalogueCheck.check(catalogue(logon), clientSample(), schema352).problems()))
                .singleElement().asString().contains("placement 'EventSource/System/Data'", "has no child 'Data'");
        final EventType in352 = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId"),
                placement("EventSource/Data", "event.ClientInfoString"),
                placement("EventSource/Device/Data", "event.ClientIP")));
        assertThat(CatalogueCheck.check(catalogue(in352), clientSample(), schema352).problems()).isEmpty();
    }

    @Test
    void aDataOfEventSourceReadsOneFieldAndIsNoDataInsideAData() {
        final EventType constant = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId"),
                Map.of("path", "EventSource/System/Data", "value", "Pega")));
        final EventType nested = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId"),
                placement("EventSource/System/Data/Data", "event.ClientInfoString")));
        final EventType misspelt = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId"),
                placement("EventSource/System/Data", "event.ClientInfoStrng")));

        assertThat(said(CatalogueCheck.check(catalogue(constant), clientSample(), SCHEMA).problems()))
                .singleElement().asString().contains("keeps one field of the records", "give field");
        assertThat(said(CatalogueCheck.check(catalogue(nested), clientSample(), SCHEMA).problems()))
                .singleElement().asString().contains("is inside a Data");
        assertThat(said(CatalogueCheck.check(catalogue(misspelt), clientSample(), SCHEMA).problems()))
                .singleElement().asString().contains("event.ClientInfoString");
    }

    @Test
    void anEventSourcePlacementOfWhatTheCommonEntriesWriteIsRefused() {
        final EventType logon = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId"),
                placement("EventSource/Client/IPAddress", "event.ClientIP")));
        final CatalogueCheck.Drafted inCommon = CatalogueCheck.Drafted.of(Map.of("common", List.of(
                Map.of("path", "EventSource/Client/IPAddress", "field", "event.ClientIP"))));

        assertThat(said(CatalogueCheck.check(catalogue(logon), clientSample(), SCHEMA, inCommon).problems()))
                .singleElement().asString()
                .contains("placement 'EventSource/Client/IPAddress'", "common entries", "every event");
    }

    @Test
    void anEventSourcePlacementOfWhatTheCommonEntriesWriteIsKeptForATypeNoSampledRecordHas() {
        // Kept from the documentation, not seen yet: its own reading there is its rule's, in place of the common one.
        final EventType cleared = type("Clear-AuditLog", "Delete", "AuditLogCleared", List.of(
                Map.of("path", "Object/Type", "value", "Event log"),
                placement("EventSource/Client/IPAddress", "event.ClearedFrom")));
        final CatalogueCheck.Drafted inCommon = CatalogueCheck.Drafted.of(Map.of("common", List.of(
                Map.of("path", "EventSource/Client/IPAddress", "field", "event.ClientIP"))));

        assertThat(said(CatalogueCheck.check(catalogue(cleared), clientSample(), SCHEMA, inCommon).problems()))
                .noneSatisfy(problem -> assertThat(problem).contains("common entries"));
    }

    @Test
    void aFieldTheFeedsCommonModuleReadsIsNotToBeAccountedFor() {
        // A source type group's own mapping holds only its own common entries: the event time and the like are read
        // by the feed's common module it imports, so they aren't Data left without a reason.
        final EventType logon = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId")));
        final CatalogueCheck.Drafted ownOnly = CatalogueCheck.Drafted.of(Map.of("common", List.of(
                Map.of("path", "EventSource/User/Id", "field", "event.UserId"))));

        final List<String> before = CatalogueCheck.check(catalogue(logon), clientSample(), SCHEMA, ownOnly).typing()
                .get("Authenticate-Logon").toAccount().data();
        final CatalogueCheckResult.DataToAccount after = CatalogueCheck.check(catalogue(logon), clientSample(),
                SCHEMA, ownOnly.withCommonFields(Set.of("event.ClientIP"))).typing().get("Authenticate-Logon")
                .toAccount();

        assertThat(before).anySatisfy(line -> assertThat(line).startsWith("event.ClientIP ("));
        assertThat(after == null
                ? List.<String>of()
                : after.data()).noneSatisfy(line -> assertThat(line).startsWith("event.ClientIP ("));
    }

    @Test
    void anEventSourcePlacementOutsideEventSourceOrAtItsRootIsRefused() {
        final EventType logon = type("Authenticate-Logon", "Authenticate", "UserLoggedIn", List.of(
                placement("User/Id", "event.UserId"),
                placement("EventSource/Client", "event.ClientInfoString")));

        assertThat(said(CatalogueCheck.check(catalogue(logon), clientSample(), SCHEMA).problems()))
                .singleElement().asString().contains("EventSource/Client holds elements, not a value",
                        "EventSource/Client/Name");
    }

    @Test
    void whatCouldBeTypedListsEventSourcesElementsNothingWritesYet() {
        final EventType view = type("View-MailItems", "View", "MailItemsAccessed", List.of(
                placement("Email/Subject", "event.Subject")));
        final CatalogueCheck.Drafted inCommon = CatalogueCheck.Drafted.of(Map.of("common", List.of(
                Map.of("path", "EventSource/Client/IPAddress", "field", "event.ClientIP"),
                Map.of("path", "EventSource/System/Name", "value", "M365"))));

        final Map<String, Object> toAccount = toAccount(CatalogueCheck.check(catalogue(view), sample(), SCHEMA,
                inCommon), "View-MailItems");

        final List<String> schema = List.of(String.valueOf(toAccount.get("schema")).split("; "));
        assertThat(schema).anySatisfy(line -> assertThat(line).startsWith("EventSource/Client: ")
                .contains("Name").doesNotContain("IPAddress"));
        assertThat(schema).anySatisfy(line -> assertThat(line).startsWith("EventSource/"));
        assertThat(String.join("\n", schema)).as(String.valueOf(toAccount.get("schema")))
                .doesNotContain("System: Name", "System: Environment, Name");
        assertThat(ToolJson.dumps(toAccount).length()).isLessThan(1_500);
    }

    @Test
    void anArrayOfObjectsPlacedInALeafIsRefusedWithAGroupOrAnXpathSuggested() {
        // event.Parameters, an array of {Name, Value}, placed at Configuration/Name with repeat: each event would
        // get <Name>NameFW to personal</Name>, an item's key and value run together.
        final EventType rule = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of(
                withKeys(placement("After/Configuration/Name", "event.Parameters"), "repeat", true)));

        assertThat(said(CatalogueCheck.check(catalogue(rule), clientSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("event.Parameters", "fields of their own (Name, Value)", "for_each",
                        "{array: 'event.Parameters'}", "xpath",
                        "*[normalize-space(@key)='event']/*[normalize-space(@key)='Parameters']/*[*[normalize-spac"
                                + "e(@key)='Name'] = 'Name']/*[normalize-space(@key)='Value']");
    }

    @Test
    void aGroupWritingItsItemsWholeWhereTheyHaveFieldsOfTheirOwnIsRefusedWithAKeySuggested() {
        // After the leaf placement is refused, the agent may read each {Name, Value} item whole with item: true, and
        // Configuration/Name would get "NameFW to personal" again.
        final EventType rule = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of(
                Map.of("path", "After/Configuration", "for_each", Map.of("array", "event.Parameters"),
                        "fields", List.of(Map.of("path", "Name", "item", true)))));

        assertThat(said(CatalogueCheck.check(catalogue(rule), clientSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("event.Parameters's items have fields of their own (Name, Value)",
                        "{path: 'Name', item: true} writes each item whole at After/Configuration/Name",
                        "{path: 'Name', field: 'Name'}");
    }

    @Test
    void aGroupWritingItsItemsWholeIsAcceptedWhereTheItemsAreValues() {
        final EventType rule = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of(
                Map.of("path", "After/Configuration", "for_each", Map.of("array", "event.Names"),
                        "fields", List.of(Map.of("path", "Name", "item", true)))));
        final CatalogueSample names = CatalogueSample.read(READING, line("UpdateInboxRules", "UserId", "jo@acme.com",
                "Names", List.of("FW to personal", "Archive")), null, LocalCheck.JSON_PARSER_CUT, null);

        assertThat(said(CatalogueCheck.check(catalogue(rule), names, SCHEMA).problems()))
                .noneMatch(problem -> problem.contains("fields of their own"));
    }

    @Test
    void whatCouldBeTypedListsTheArraysOfObjectsKeptAsDataWithTheirKeys() {
        // TeamMemberAdded's members, each with UPN and DisplayName, would stay Data if nothing said a for_each group
        // could type them.
        final EventType added = type("Update-TeamMember", "Update", "MemberAdded", List.of());
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 2; n++) {
            lines.add(line("MemberAdded", "UserId", "jo@acme.com", "TeamName", "Sales " + n, "ClientIP", "10.0.0.9",
                    "Workload", "MicrosoftTeams", "OrganizationId", "o1", "CommunicationType", "Team", "Members",
                    List.of(member("al@acme.com", "Al"), member("bo@acme.com", "Bo")), "Tags", List.of("a", "b")));
        }
        final CatalogueSample members = CatalogueSample.read(READING, String.join("\n", lines), null,
                LocalCheck.JSON_PARSER_CUT, null);

        final Map<String, Object> toAccount = toAccount(CatalogueCheck.check(catalogue(added), members, SCHEMA),
                "Update-TeamMember");

        // A list of plain values (event.Tags) isn't one.
        assertThat(strings(toAccount.get("arrays"))).as(ToolJson.dumps(toAccount)).containsExactly(
                "event.Members: items with UPN, DisplayName, Role — a for_each group on an element the schema "
                + "repeats types each");
    }

    @Test
    void aGroupsItemsValuesAreKeptByKeyForTheVetting() {
        // Otherwise the vetting of a group placement is shown only the array's values, each item's keys run together,
        // and doubts it for that ("values combine folder path, GUID and item id").
        final EventType added = type("Update-TeamMember", "Update", "MemberAdded", List.of());
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 2; n++) {
            lines.add(line("MemberAdded", "UserId", "jo@acme.com", "Members",
                    List.of(member("al" + n + "@acme.com", "Al " + n), member("bo@acme.com", "Bo"))));
        }
        final CatalogueSample members = CatalogueSample.read(READING, String.join("\n", lines), null,
                LocalCheck.JSON_PARSER_CUT, null);

        final Map<String, List<String>> values = CatalogueCheck.check(catalogue(added), members, SCHEMA).typing()
                .get("Update-TeamMember").values();

        assertThat(values.get(CatalogueCheckResult.Typing.itemKey("event.Members", "UPN")))
                .containsExactly("al0@acme.com", "bo@acme.com", "al1@acme.com");
        assertThat(values.get(CatalogueCheckResult.Typing.itemKey("event.Members", "DisplayName")))
                .containsExactly("Al 0", "Bo", "Al 1");
        assertThat(values.get(CatalogueCheckResult.Typing.itemKey("event.Members", "Role")))
                .containsExactly("Member");
    }

    @Test
    void anOldNewListsPropertiesNewValuesAreKeptByPairForTheVetting() {
        // Otherwise the vetting of a pair on an old/new list (an Authorise adding a role reads the role's name from
        // it) is shown only the list's values, each property's name and values run together, and rejects it for that.
        final EventType update = type("Update-User", "Update", "Update user.", List.of());

        final Map<String, List<String>> values = CatalogueCheck.check(catalogue(update), userSample(), SCHEMA).typing()
                .get("Update-User").values();

        assertThat(values.get(CatalogueCheckResult.Typing.pairKey("event.ModifiedProperties", "DisplayName")))
                .containsExactly("User Name 0", "User Name 1", "User Name 2", "User Name 3");
        assertThat(values.get(CatalogueCheckResult.Typing.pairKey("event.ModifiedProperties", "JobTitle")))
                .containsExactly("Analyst", "Lead");
        assertThat(values.get(CatalogueCheckResult.Typing.pairKey("event.ModifiedProperties", "Department")))
                .containsExactly("Finance");
        // The user's answer of which key holds the old value is followed.
        final CatalogueCheck.Drafted answered = CatalogueCheck.Drafted.NONE.withChangeSides(Map.of(
                "event.ModifiedProperties", "NewValue"));
        assertThat(CatalogueCheck.check(catalogue(update), userSample(), SCHEMA, answered).typing().get("Update-User")
                .values().get(CatalogueCheckResult.Typing.pairKey("event.ModifiedProperties", "Department")))
                .containsExactly("Ops");
    }

    @Test
    void anArrayOfObjectsReadByAGroupIsAccepted() {
        final EventType ok = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of(
                Map.of("path", "After/Configuration", "for_each", Map.of("array", "event.Parameters"),
                        "fields", List.of(Map.of("path", "Name", "field", "Name"),
                                Map.of("path", "Description", "field", "Value")))));

        assertThat(said(CatalogueCheck.check(catalogue(ok), clientSample(), SCHEMA).problems()))
                .noneMatch(problem -> problem.contains("fields of their own"));
    }

    @Test
    void whatCouldBeTypedListsANameValueListApartWithItsPairsNames() {
        // Each {Name, Value} pair of event.Parameters would be typed as an object, its value in a Description, if the
        // group suggestion said each item could be typed.
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of());

        final Map<String, Object> toAccount = toAccount(CatalogueCheck.check(catalogue(rule), ruleSample(), SCHEMA),
                "Create-InboxRule");

        assertThat(strings(toAccount.get("arrays"))).as(ToolJson.dumps(toAccount)).containsExactly(
                "event.Members: items with UPN, DisplayName, Role — a for_each group on an element the schema "
                + "repeats types each",
                "event.Parameters: a name/value list; names: Name (4), From (4), MoveToFolder (2) — its pairs are "
                + "Data, each named by its pair's name; a pair whose name means an element goes there by name, "
                + "e.g. {path: 'Configuration/Name', pair: {list: '<list>', name: '<name>'}}");
    }

    @Test
    void aPairReadByItsNameIsAcceptedItsValuesCheckedAndItsNameNoLongerListed() {
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of(Map.of(
                "path", "Configuration/Name", "pair", Map.of("list", "event.Parameters", "name", "Name"))));

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(rule), ruleSample(), SCHEMA);

        assertThat(said(check.problems())).isEmpty();
        assertThat(strings(toAccount(check, "Create-InboxRule").get("arrays")))
                .anyMatch(line -> line.startsWith("event.Parameters: a name/value list; names: From (4), "
                                                  + "MoveToFolder (2) —"));
    }

    @Test
    void aPairsAndAGroupsFillAreCountedByTheRecordsHoldingThem() {
        // Otherwise only a field's fill is known, and a pair placed at an element the schema requires (MoveToFolder,
        // in only the rules that move mail) is taken as filling it in every record.
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of(
                Map.of("path", "Configuration/Name", "pair", Map.of("list", "event.Parameters", "name", "Name")),
                Map.of("path", "Folder/Path", "pair", Map.of("list", "event.Parameters", "name", "MoveToFolder"))));

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(rule), ruleSample(), SCHEMA);

        assertThat(check.typing().get("Create-InboxRule").fill())
                .containsEntry("event.Parameters (Name)", "4 of 4")
                .containsEntry("event.Parameters (MoveToFolder)", "2 of 4");
    }

    @Test
    void aNameValueListsPairsValuesAreKeptByPairForTheVetting() {
        // Otherwise the vetting of a pair placement is shown only the list's values, each pair's name and value run
        // together, and doubts a rule's name placed at its Name.
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of());

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(rule), ruleSample(), SCHEMA);

        assertThat(check.typing().get("Create-InboxRule").values())
                .containsKey("event.Parameters (Name)")
                .containsKey("event.Parameters (MoveToFolder)");
        assertThat(check.typing().get("Create-InboxRule").values().get("event.Parameters (Name)"))
                .containsExactly("Rule 0", "Rule 1", "Rule 2", "Rule 3");
        assertThat(check.typing().get("Create-InboxRule").values().get("event.Parameters (MoveToFolder)"))
                .containsExactly("Folder 0", "Folder 2");
    }

    @Test
    void aPairIsReadByItsNameWhereTheSampleIsTooSmallToTellTheListByShape() {
        // One inbox rule in the sample: its list read as the pair's name says.
        final EventType rule = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of(Map.of(
                "path", "After/Configuration/Name", "pair", Map.of("list", "event.Parameters", "name", "Name"))));
        final EventType missing = type("Update-InboxRule", "Update", "UpdateInboxRules", List.of(Map.of(
                "path", "After/Configuration/Name", "pair", Map.of("list", "event.Parameters", "name", "Title"))));

        assertThat(said(CatalogueCheck.check(catalogue(rule), clientSample(), SCHEMA).problems())).isEmpty();
        assertThat(said(CatalogueCheck.check(catalogue(missing), clientSample(), SCHEMA).problems()))
                .singleElement().asString().contains("isn't a name/value list holding a pair named 'Title'");
    }

    @Test
    void aPairOfAnEventTypeWithNoSampledRecordHasOnlyItsFormChecked() {
        // A later build's scope holding no inbox rule, its catalogue's pair placement kept from an earlier build.
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of(Map.of(
                "path", "Configuration/Name", "pair", Map.of("list", "event.Parameters", "name", "Name"))));
        final EventType badPath = type("Create-InboxRule", "Create", "New-InboxRule", List.of(Map.of(
                "path", "Configuration/Nom", "pair", Map.of("list", "event.Parameters", "name", "Name"))));

        assertThat(said(check(rule).problems())).isEmpty();
        assertThat(said(check(badPath).problems())).singleElement().asString().contains("Nom");
    }

    @Test
    void aPairTheListHasntOrAListOfThingsIsRefusedNamingWhatItHas() {
        final EventType unknownName = type("Create-InboxRule", "Create", "New-InboxRule", List.of(Map.of(
                "path", "Configuration/Name", "pair", Map.of("list", "event.Parameters", "name", "RuleName"))));
        final EventType things = type("Create-InboxRule", "Create", "New-InboxRule", List.of(Map.of(
                "path", "Configuration/Name", "pair", Map.of("list", "event.Members", "name", "Al"))));
        final EventType wrongKeys = type("Create-InboxRule", "Create", "New-InboxRule", List.of(Map.of(
                "path", "Configuration/Name", "pair", Map.of("list", "event.Parameters", "name", "Name",
                        "name_key", "Value", "value_key", "Name"))));

        assertThat(said(CatalogueCheck.check(catalogue(unknownName), ruleSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("event.Parameters has no pair named 'RuleName'", "Name (4), From (4), MoveToFolder (2)");
        assertThat(said(CatalogueCheck.check(catalogue(things), ruleSample(), SCHEMA).problems()))
                .singleElement().asString().contains("event.Members isn't a name/value list");
        assertThat(said(CatalogueCheck.check(catalogue(wrongKeys), ruleSample(), SCHEMA).problems()))
                .singleElement().asString().contains("named by Name and hold their values in Value");
    }

    @Test
    void aFieldBelowANameValueListIsRefusedWithThePairFormNotForEach() {
        // 'event.Parameters.ForwardTo' mustn't be refused with "holds a list ... place it with for_each": a pair is
        // Data named by its name, or placed by name.
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of(
                placement("Configuration/Name", "event.Parameters.Name")));
        final EventType member = type("Create-InboxRule", "Create", "New-InboxRule", List.of(
                placement("Configuration/Name", "event.Members.UPN")));

        assertThat(said(CatalogueCheck.check(catalogue(rule), ruleSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("no record has the field event.Parameters.Name: event.Parameters is a name/value list",
                        "pair: {list: 'event.Parameters', name: 'Name'}",
                        "kept_as_data 'event.Parameters' (every pair) or 'event.Parameters.Name' (that one)")
                .doesNotContain("for_each");
        // A list of objects is still read by a group.
        assertThat(said(CatalogueCheck.check(catalogue(member), ruleSample(), SCHEMA).problems()))
                .singleElement().asString().contains("for_each: {array: 'event.Members'}");
    }

    @Test
    void aPairKeptAsDataByItsNameIsAcceptedAndTheListAccountedForOnceEveryPairIs() {
        // Each pair of event.Parameters kept as Data by its name ('event.Parameters.ForwardTo'), one placed by the pair
        // form: the same as the list kept, its pairs Data named by their names.
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of(Map.of(
                "path", "Configuration/Name", "pair", Map.of("list", "event.Parameters", "name", "Name"))));
        final EventType some = rule.copy().keptAsData(Map.of("event.Parameters.From", "who the rule is for")).build();
        final Map<String, String> both = new LinkedHashMap<>();
        both.put("event.Parameters.From", "who the rule is for");
        both.put("event.Parameters.MoveToFolder", "where it moves mail");
        final EventType every = rule.copy().keptAsData(both).build();
        final EventType unknown = rule.copy().keptAsData(Map.of("event.Parameters.ForwardTo", "where it forwards"))
                .build();

        final CatalogueCheckResult someChecked = CatalogueCheck.check(catalogue(some), ruleSample(), SCHEMA);
        assertThat(said(someChecked.problems())).isEmpty();
        assertThat(strings(toAccount(someChecked, "Create-InboxRule").get("arrays")))
                .anyMatch(line -> line.startsWith("event.Parameters: a name/value list; names: MoveToFolder (2) —"));
        final CatalogueCheckResult everyChecked = CatalogueCheck.check(catalogue(every), ruleSample(), SCHEMA);
        assertThat(said(everyChecked.problems())).isEmpty();
        final Map<String, Object> accounted = toAccount(everyChecked, "Create-InboxRule");
        assertThat(strings(accounted.get("arrays"))).noneMatch(line -> line.startsWith("event.Parameters"));
        assertThat(strings(accounted.get("data"))).noneMatch(line -> line.startsWith("event.Parameters"));
        // A pair the list hasn't: refused, naming those it has.
        assertThat(said(CatalogueCheck.check(catalogue(unknown), ruleSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("kept_as_data 'event.Parameters.ForwardTo': event.Parameters is a name/value list with no "
                          + "pair named 'ForwardTo'", "Name (4), From (4), MoveToFolder (2)");
    }

    @Test
    void aGroupOverANameValueListIsRefusedWithThePairFormSuggested() {
        // {path: 'Object', for_each: {array: OperationProperties}, fields: [Name <- Name, Description <- Value]}: a
        // setting's value written as an object's description.
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of(
                Map.of("path", "Object", "for_each", Map.of("array", "event.Parameters"),
                        "fields", List.of(Map.of("path", "Name", "field", "Name"),
                                Map.of("path", "Description", "field", "Value")))));

        assertThat(said(CatalogueCheck.check(catalogue(rule), ruleSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("event.Parameters is a name/value list", "element meaning something else",
                        "pair: {list: 'event.Parameters', name: 'Name'}");
    }

    @Test
    void aNameValueListPlacedAtALeafIsRefusedWithThePairFormSuggested() {
        final EventType rule = type("Create-InboxRule", "Create", "New-InboxRule", List.of(
                placement("Configuration/Name", "event.Parameters")));

        assertThat(said(CatalogueCheck.check(catalogue(rule), ruleSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("event.Parameters is a name/value list",
                        "{path: 'Configuration/Name', pair: {list: 'event.Parameters', name: 'Name'}}");
    }

    @Test
    void whatCouldBeTypedListsAnOldNewListApartWithItsPropertiesAndTheChangeForm() {
        // An Update's old/new list is written as Before and After snapshots, each property Data of the object, a
        // property whose name means an element placed by name for both.
        final EventType update = type("Update-User", "Update", "Update user.", List.of());

        final Map<String, Object> toAccount = toAccount(CatalogueCheck.check(catalogue(update), userSample(), SCHEMA),
                "Update-User");

        assertThat(strings(toAccount.get("arrays"))).as(ToolJson.dumps(toAccount)).contains(
                "event.ModifiedProperties: an old/new list (old values in OldValue, new in NewValue, by the keys' "
                + "names, else the items' order: give old_key and new_key where the values say otherwise); "
                + "properties: DisplayName (4), "
                + "JobTitle (2), Department (2) — written as Before and After snapshots, each property Data of the "
                + "object; a property whose name means an element goes there in both by name, e.g. {path: "
                + "'User/Name', change: {list: 'event.ModifiedProperties', name: 'DisplayName'}}");
    }

    @Test
    void theUsersAnswerOfWhichKeyHoldsTheOldValueIsFollowedOverTheItemsOrder() {
        // The build's answer (kept by the draft's tool) wins over the key order.
        final EventType update = type("Update-User", "Update", "Update user.", List.of());
        final CatalogueCheck.Drafted answered = CatalogueCheck.Drafted.NONE.withChangeSides(Map.of(
                "event.ModifiedProperties", "NewValue"));

        final Map<String, Object> toAccount = toAccount(CatalogueCheck.check(catalogue(update), userSample(), SCHEMA,
                answered), "Update-User");

        assertThat(strings(toAccount.get("arrays"))).anyMatch(line -> line.startsWith(
                "event.ModifiedProperties: an old/new list (old values in NewValue, new in OldValue, as the user "
                + "said); properties:"));
    }

    @Test
    void aChangeReadByItsNameIsAcceptedInBothSnapshotsAndItsNameNoLongerListed() {
        final EventType update = type("Update-User", "Update", "Update user.", List.of(Map.of(
                "path", "User/Name", "change", Map.of("list", "event.ModifiedProperties", "name", "DisplayName"))));

        final CatalogueCheckResult check = CatalogueCheck.check(catalogue(update), userSample(), SCHEMA);

        assertThat(said(check.problems())).isEmpty();
        assertThat(strings(toAccount(check, "Update-User").get("arrays")))
                .anyMatch(line -> line.contains("properties: JobTitle (2), Department (2) —"));
        // The keys swapped where the order says otherwise: kept as given.
        final EventType swapped = type("Update-User", "Update", "Update user.", List.of(Map.of(
                "path", "User/Name", "change", Map.of("list", "event.ModifiedProperties", "name", "DisplayName",
                        "old_key", "NewValue", "new_key", "OldValue"))));
        assertThat(said(CatalogueCheck.check(catalogue(swapped), userSample(), SCHEMA).problems())).isEmpty();
    }

    @Test
    void aChangeWhereTheActionElementHasNoSnapshotsIsRefusedWithAPairOfOneSideSuggested() {
        final EventType authorise = type("Add-RoleMember", "Authorise", "Update user.", List.of(Map.of(
                "path", "AddGroups/Group/Name", "change", Map.of("list", "event.ModifiedProperties", "name",
                        "DisplayName"))));
        final EventType pair = type("Add-RoleMember", "Authorise", "Update user.", List.of(Map.of(
                "path", "AddGroups/Group/Name", "pair", Map.of("list", "event.ModifiedProperties", "name",
                        "DisplayName", "value_key", "NewValue"))));

        assertThat(said(CatalogueCheck.check(catalogue(authorise), userSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("change writes the Before and After snapshots of an Update, which Authorise hasn't",
                        "value_key");
        assertThat(said(CatalogueCheck.check(catalogue(pair), userSample(), SCHEMA).problems())).isEmpty();
    }

    @Test
    void aChangeOfAListThatIsntOneOrOfANameItHasntIsRefusedNamingWhatItHas() {
        final EventType things = type("Update-User", "Update", "Update user.", List.of(Map.of(
                "path", "User/Name", "change", Map.of("list", "event.Members", "name", "Al"))));
        final EventType unknownName = type("Update-User", "Update", "Update user.", List.of(Map.of(
                "path", "User/Name", "change", Map.of("list", "event.ModifiedProperties", "name", "DisplayNme"))));
        final EventType wrongKeys = type("Update-User", "Update", "Update user.", List.of(Map.of(
                "path", "User/Name", "change", Map.of("list", "event.ModifiedProperties", "name", "DisplayName",
                        "old_key", "Before"))));
        final EventType leaf = type("Update-User", "Update", "Update user.", List.of(Map.of(
                "path", "User", "change", Map.of("list", "event.ModifiedProperties", "name", "DisplayName"))));

        assertThat(said(CatalogueCheck.check(catalogue(things), userSample(), SCHEMA).problems()))
                .singleElement().asString().contains("event.Members isn't an old/new list");
        assertThat(said(CatalogueCheck.check(catalogue(unknownName), userSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("has no property named 'DisplayNme'", "did you mean DisplayName?");
        assertThat(said(CatalogueCheck.check(catalogue(wrongKeys), userSample(), SCHEMA).problems()))
                .singleElement().asString().contains("give those as name_key, old_key and new_key");
        assertThat(said(CatalogueCheck.check(catalogue(leaf), userSample(), SCHEMA).problems()))
                .singleElement().asString().contains("Before/User holds elements, not a value");
    }

    @Test
    void aGroupOrALeafOverAnOldNewListIsRefusedWithTheChangeFormSuggested() {
        final EventType group = type("Update-User", "Update", "Update user.", List.of(
                Map.of("path", "After/Object", "for_each", Map.of("array", "event.ModifiedProperties"),
                        "fields", List.of(Map.of("path", "Name", "field", "Name")))));
        final EventType leaf = type("Update-User", "Update", "Update user.", List.of(
                placement("After/User/Name", "event.ModifiedProperties")));

        assertThat(said(CatalogueCheck.check(catalogue(group), userSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("event.ModifiedProperties is an old/new list",
                        "change: {list: 'event.ModifiedProperties', name: 'DisplayName'}");
        assertThat(said(CatalogueCheck.check(catalogue(leaf), userSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("event.ModifiedProperties is an old/new list",
                        "change: {list: 'event.ModifiedProperties', name: 'DisplayName'}");
    }

    @Test
    void aGroupOverTargetsReadsEachTargetsOldNewListByNameAndIsSaidOfTheTargets() {
        final EventType none = type("Update-User", "Update", "Update user.", List.of());
        final EventType group = type("Update-User", "Update", "Update user.", List.of(
                Map.of("path", "User", "for_each", Map.of("array", "event.Targets"),
                        "fields", List.of(Map.of("path", "Id", "field", "id"),
                                Map.of("path", "Name", "change", Map.of("list", "modifiedProperties", "name",
                                        "DisplayName"))))));
        final EventType missing = type("Update-User", "Update", "Update user.", List.of(
                Map.of("path", "User", "for_each", Map.of("array", "event.Targets"),
                        "fields", List.of(Map.of("path", "Name", "change", Map.of("list", "modifiedProperties",
                                "name", "Title"))))));

        assertThat(strings(toAccount(CatalogueCheck.check(catalogue(none), targetSample(), SCHEMA), "Update-User")
                .get("arrays"))).anyMatch(line -> line.startsWith("event.Targets: items with id, type, "
                                                                  + "modifiedProperties")
                                                  && line.contains("each item's modifiedProperties is an old/new "
                                                                   + "list"));
        assertThat(said(CatalogueCheck.check(catalogue(group), targetSample(), SCHEMA).problems())).isEmpty();
        assertThat(said(CatalogueCheck.check(catalogue(missing), targetSample(), SCHEMA).problems()))
                .singleElement().asString().contains("modifiedProperties has no property named 'Title'");
    }

    @Test
    void aGroupsFieldWritingEachTargetsOldNewListWholeAtATypedElementIsRefusedWithTheChangeForm() {
        // Each target's list is written as a Data per property of its object in both snapshots; written whole at a
        // typed element its properties' names and values would run together.
        final EventType leaf = type("Update-User", "Update", "Update user.", List.of(
                Map.of("path", "After/User", "for_each", Map.of("array", "event.Targets"),
                        "fields", List.of(Map.of("path", "Id", "field", "id"),
                                Map.of("path", "Name", "field", "modifiedProperties")))));

        assertThat(said(CatalogueCheck.check(catalogue(leaf), targetSample(), SCHEMA).problems()))
                .singleElement().asString()
                .contains("each item's modifiedProperties is an old/new list",
                        "After/User/Name takes one value",
                        "written as Data of each item's object in Before and After",
                        "{path: 'Name', change: {list: 'modifiedProperties', name: '");
    }

    // The list a pair placement reads, inside JSON a field holds, is read as the generator reads it
    // ([stroom.ai.impl.tools.generation.ListItems]), whatever the list's key holds (a dot: `msg['rule.params']`),
    // not refused as not a list of a JSON input's records.
    @Test
    void aPairOfAListInHeldJsonIsReadWhateverTheListsKeyHolds() {
        final CatalogueSample sample = heldListSample();
        final EventType plain = heldListType("Create", Map.of("path", "Configuration/Name", "pair",
                Map.of("list", "msg.params", "name", "Name")));
        final EventType dotted = heldListType("Create", Map.of("path", "Configuration/Name", "pair",
                Map.of("list", "msg['rule.params']", "name", "Name")));
        final EventType missing = heldListType("Create", Map.of("path", "Configuration/Name", "pair",
                Map.of("list", "msg.params", "name", "Title")));
        assertThat(MappingFacts.heldJsonField(List.of("msg"), "msg['rule.params']")).as("held, as the generator "
                                                                                        + "tells it")
                .isEqualTo("msg");

        assertThat(said(CatalogueCheck.check(catalogue(plain), sample, SCHEMA).problems())).isEmpty();
        assertThat(said(CatalogueCheck.check(catalogue(dotted), sample, SCHEMA).problems())).isEmpty();
        assertThat(said(CatalogueCheck.check(catalogue(missing), sample, SCHEMA).problems())).singleElement()
                .asString().contains("msg.params has no pair named 'Title'", "Name", "From");
    }

    // The old/new list a change placement reads, inside JSON a field holds, is read as a pair's is, whatever the
    // list's key holds.
    @Test
    void aChangeOfAListInHeldJsonIsReadWhateverTheListsKeyHolds() {
        final CatalogueSample sample = heldListSample();
        final EventType plain = heldListType("Update", Map.of("path", "Configuration/Name", "change",
                Map.of("list", "msg.changes", "name", "Name")));
        final EventType dotted = heldListType("Update", Map.of("path", "Configuration/Name", "change",
                Map.of("list", "msg['rule.changes']", "name", "Name")));

        assertThat(said(CatalogueCheck.check(catalogue(plain), sample, SCHEMA).problems())).isEmpty();
        assertThat(said(CatalogueCheck.check(catalogue(dotted), sample, SCHEMA).problems())).isEmpty();
    }

    // Entra audit logs in Log Analytics: TargetResources is a column holding a JSON array as text (json_fields), each
    // target with its properties changed (an old/new list). A group over the targets reading each one's list by the
    // change form is read as the generator reads it; a field through the array's items
    // (TargetResources.userPrincipalName) is no field of the records, as the generator reads nothing there.
    @Test
    void aGroupOverAHeldArrayOfTargetsReadsEachTargetsOldNewList() {
        final CatalogueSample sample = heldTargetSample();
        final EventType group = heldTargetType("Update", List.of(Map.of("path", "After/User", "for_each",
                Map.of("array", "TargetResources"), "fields", List.of(Map.of("path", "Id", "field",
                        "userPrincipalName"), Map.of("path", "Name", "change", Map.of("list", "modifiedProperties",
                        "name", "DisplayName", "name_key", "displayName", "old_key", "oldValue", "new_key",
                        "newValue"))))));
        final EventType missing = heldTargetType("Update", List.of(Map.of("path", "After/User", "for_each",
                Map.of("array", "TargetResources"), "fields", List.of(Map.of("path", "Name", "change",
                        Map.of("list", "modifiedProperties", "name", "Title"))))));
        final EventType throughItems = heldTargetType("Create", List.of(placement("User/Id",
                "TargetResources.userPrincipalName")));

        assertThat(said(CatalogueCheck.check(catalogue(group), sample, SCHEMA).problems())).isEmpty();
        assertThat(said(CatalogueCheck.check(catalogue(missing), sample, SCHEMA).problems())).singleElement()
                .asString().contains("modifiedProperties has no property named 'Title'");
        assertThat(said(CatalogueCheck.check(catalogue(throughItems), sample, SCHEMA).problems())).singleElement()
                .asString().contains("no record has the field TargetResources.userPrincipalName");
    }

    // Four users updated, each with the properties changed (an old/new list, a name's old and new values) and the
    // members told (a list of things), and fields enough kept as Data for what could be typed to be said.
    private static CatalogueSample userSample() {
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            final List<Object> changes = new ArrayList<>(List.of(change("DisplayName", "User " + n,
                    "User Name " + n)));
            if (n % 2 == 0) {
                changes.add(change("JobTitle", n == 0
                        ? ""
                        : "Analyst", n == 0
                        ? "Analyst"
                        : "Lead"));
            } else {
                changes.add(change("Department", "Ops", "Finance"));
            }
            lines.add(line("Update user.", "UserId", "jo@acme.com", "ClientIP", "10.0.0." + n, "Workload",
                    "Directory", "OrganizationId", "o1", "ResultStatus", "Success", "RecordType", "8",
                    "ModifiedProperties", changes, "Members", List.of(member("al" + n + "@acme.com", "Al " + n))));
        }
        return CatalogueSample.read(READING, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    // Three users updated as a directory's API writes them: targets, each with its properties changed.
    private static CatalogueSample targetSample() {
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            final Map<String, Object> target = new LinkedHashMap<>();
            target.put("id", "u-" + n);
            target.put("type", "User");
            target.put("modifiedProperties", List.of(change("DisplayName", "[\"U" + n + "\"]", "[\"User " + n
                                                                                             + "\"]"),
                    change("AccountEnabled", n % 2 == 0
                            ? "[true]"
                            : "[false]", n % 2 == 0
                            ? "[false]"
                            : "[true]")));
            lines.add(line("Update user.", "UserId", "jo@acme.com", "ClientIP", "10.0.0." + n, "Workload",
                    "Directory", "OrganizationId", "o1", "ResultStatus", "Success", "RecordType", "8",
                    "Targets", List.of(target)));
        }
        return CatalogueSample.read(READING, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    // A property changed, its keys in that order (its name, then its old and new values).
    private static Map<String, Object> change(final String name, final String old, final String now) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("Name", name);
        out.put("OldValue", old);
        out.put("NewValue", now);
        return out;
    }

    // Four inbox rules created, each with its parameters (a name/value list) and the members told (a list of things),
    // and fields enough kept as Data for what could be typed to be said.
    private static CatalogueSample ruleSample() {
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 4; n++) {
            final List<Object> parameters = new ArrayList<>(List.of(parameter("Name", "Rule " + n),
                    parameter("From", "boss" + n + "@acme.com")));
            if (n % 2 == 0) {
                parameters.add(parameter("MoveToFolder", "Folder " + n));
            }
            lines.add(line("New-InboxRule", "UserId", "jo@acme.com", "ClientIP", "10.0.0." + n, "Workload",
                    "Exchange", "OrganizationId", "o1", "ResultStatus", "True", "RecordType", "1", "Parameters",
                    parameters, "Members", List.of(member("al" + n + "@acme.com", "Al " + n))));
        }
        return CatalogueSample.read(READING, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    // --------------------------------------------------------------------------------


    // Three Send, a MailItemsAccessed, a FolderBind, an UpdateInboxRules and a UserLoggedIn, as M365's audit
    // log writes them (their fields nested under event).
    private static List<String> records() {
        final List<String> out = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            out.add(line("Send", "UserId", "jo@acme.com", "Subject", "Report " + i, "Recipients",
                    List.of("al@acme.com", "bo@acme.com"), "ClientIP", "10.0.0." + i, "Workload", "Exchange",
                    "ResultStatus", "Succeeded", "OrganizationId", "org", "RecordType", "2", "Version", "1"));
        }
        out.add(line("MailItemsAccessed", "UserId", "jo@acme.com", "MailboxOwnerUPN", "al@acme.com", "Subject",
                "Hello", "ClientIP", "10.0.0.9", "Workload", "Exchange", "ResultStatus", "Succeeded",
                "OrganizationId", "org", "RecordType", "50", "Version", "1", "LogonType", "Web"));
        out.add(line("FolderBind", "UserId", "jo@acme.com", "Size", "12 KB", "Created", "01/11/2026 10:00",
                "Subject", "x"));
        out.add(line("UpdateInboxRules", "UserId", "jo@acme.com", "Subject", "Rule 1"));
        out.add(line("UserLoggedIn", "UserId", "jo@acme.com", "LogonType", "Web"));
        return out;
    }

    private static String line(final String operation, final Object... keysAndValues) {
        final Map<String, Object> event = new LinkedHashMap<>();
        event.put("Operation", operation);
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            event.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return ToolJson.dumps(Map.of("event", event));
    }

    private static Map<String, Object> typingJson(final CatalogueCheckResult check, final String typeId) {
        final Map<String, Object> typing = JsonValues.mapOrEmpty(check.toJson().get("typing"));
        return JsonValues.mapOrEmpty(typing.get(typeId));
    }

    private static Map<String, Object> toAccount(final CatalogueCheckResult check, final String typeId) {
        final Map<String, Object> toAccount = JsonValues.mapOrEmpty(typingJson(check, typeId).get(
                CatalogueCheckResult.TO_ACCOUNT));
        assertThat(toAccount).as(CatalogueCheckResult.TO_ACCOUNT + " of " + typeId).isNotEmpty();
        return toAccount;
    }

    private static List<String> strings(final Object value) {
        return JsonValues.strings(value);
    }

    @Test
    void aTypeIdWhoseVerbIsAnotherActionElementIsWorthALookNeverRefused() {
        // Move-MailToDeletedItems written as Update is worth a look. Update-InboxRule for a rule created is the
        // source's word, written as its verb says, so it is left alone.
        final EventType moved = type("Move-MailToDeletedItems", "Update", "MoveToDeletedItems", List.of());
        final EventType rule = type("Update-InboxRule", "Update", "New-InboxRule", List.of());
        final EventType moveAsMove = type("Move-Mail", "Move", "Move", List.of());
        final EventType notAnElement = type("Unlock-Mailbox", "Update", "Unlock", List.of());
        final EventType network = type("Network-Blocked", "Alert", "Blocked", List.of());

        final CatalogueCheckResult check = check(moved, rule, moveAsMove, notAnElement, network);

        assertThat(check.worthALookOf("move-maildeleteditems")).isEmpty();
        assertThat(check.worthALookOf("Move-MailToDeletedItems")).containsExactly("named Move, written as Update: "
                                                                                + "accept, or type "
                                                                                + "'Move-MailToDeletedItems as Move'");
        // Read from the schema, not a list of verbs: Network is one of EventDetail's action elements too.
        assertThat(check.worthALookOf("Network-Blocked")).singleElement().asString().contains("named Network",
                "written as Alert");
        assertThat(check.worthALookOf("Update-InboxRule")).isEmpty();
        assertThat(check.worthALookOf("Move-Mail")).isEmpty();
        assertThat(check.worthALookOf("Unlock-Mailbox")).isEmpty();
        assertThat(check.problems()).noneMatch(problem -> CatalogueCheck.isNamedOtherwise(problem.problem()));
        assertThat(check.toJson()).containsKey("worth_a_look");
        // An action element written with a path below it (Network/Permit) is compared by its first step.
        assertThat(CatalogueCheck.verbsOtherThanWritten(List.of(type("Network-Allowed", "Network/Permit", "Allowed",
                List.of())), SCHEMA)).isEmpty();
    }

    @Test
    void aTypeIdNamingAnotherActionElementInAnyWordIsWorthALook() {
        // Object-first TypeIds (Account-Create, Service-Install) aren't read by their first word only, or an account
        // created written as Authorise would go unremarked.
        final EventType account = type("Account-Create", "Authorise", "Create", List.of());
        final EventType service = type("Service-Install", "Process", "Install", List.of());
        // A word naming the element it is written as is fine, whatever else it names.
        final EventType process = type("Process-Create", "Process", "Create", List.of());
        final EventType permit = type("Network-Connection-Permit", "Network/Permit", "Permit", List.of());
        final EventType plain = type("Account-Lockout", "Authenticate", "Lockout", List.of());

        final List<Problem> notes = CatalogueCheck.verbsOtherThanWritten(List.of(account, service, process, permit,
                plain), SCHEMA);

        assertThat(notes).extracting(Problem::typeId).containsExactly("Account-Create", "Service-Install");
        assertThat(notes.getFirst().problem()).isEqualTo("named Create, written as Authorise: accept, or type "
                                                         + "'Account-Create as Create'");
        assertThat(notes.get(1).problem()).contains("named Install", "written as Process");
        // A TypeId of one word is read too.
        assertThat(CatalogueCheck.verbsOtherThanWritten(List.of(type("Create", "Authorise", "Create", List.of())),
                SCHEMA)).singleElement().extracting(Problem::problem).asString().contains("named Create");
    }

    // A logon naming its client application, and an inbox rule updated with its parameters (name/value objects).
    private static CatalogueSample clientSample() {
        final List<String> lines = List.of(
                line("UserLoggedIn", "UserId", "jo@acme.com", "ClientIP", "10.0.0.9", "ClientInfoString",
                        "Client=OWA"),
                line("FolderBind", "UserId", "jo@acme.com", "ClientInfoString", "Client=REST;Outlook"),
                line("UpdateInboxRules", "UserId", "jo@acme.com", "Parameters", List.of(
                        parameter("Name", "FW to personal"), parameter("Enabled", "True"))));
        return CatalogueSample.read(READING, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    // A team member, its keys in that order.
    private static Map<String, Object> member(final String upn, final String name) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("UPN", upn);
        out.put("DisplayName", name);
        out.put("Role", "Member");
        return out;
    }

    // A name/value item, its keys in that order.
    private static Map<String, Object> parameter(final String name, final String value) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("Name", name);
        out.put("Value", value);
        return out;
    }

    // An Authenticate whose action is given and actor is not, with the given placements.
    private static EventType logonType(final List<Map<String, Object>> placements) {
        return EventType.builder()
                .typeId("Authenticate-Logon")
                .title("Logon")
                .eventDetail("Authenticate")
                .action("Logon")
                .recognisedBy(List.of(way("UserLoggedIn")))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .placements(placements.stream().map(TestPlacementCheck::placement).toList())
                .build();
    }

    // The XSD with the elements from the first named to the last (inclusive), after `after`, wrapped in a sequence:
    // a branch of several members where they are in a choice.
    private static String wrapped(final String xsd, final String after, final String first, final String last) {
        final int from = xsd.indexOf("<xs:element name=\"" + first + "\"", xsd.indexOf(after));
        final int lastAt = xsd.indexOf("<xs:element name=\"" + last + "\"", from);
        final int to = xsd.indexOf("</xs:element>", lastAt) + "</xs:element>".length();
        assertThat(from).isPositive();
        assertThat(lastAt).isGreaterThanOrEqualTo(from);
        return xsd.substring(0, from) + "<xs:sequence>" + xsd.substring(from, to) + "</xs:sequence>"
               + xsd.substring(to);
    }

    private static String resource(final String name) {
        try (final InputStream in = TestPlacementCheck.class.getResourceAsStream(name)) {
            assertThat(in).as(name).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static CatalogueCheckResult check(final EventType... types) {
        return CatalogueCheck.check(catalogue(types), sample(), SCHEMA);
    }

    private static Catalogue catalogue(final EventType... types) {
        return new Catalogue(List.of(types), Catalogue.CatchAll.PROPOSED, Catalogue.Scope.NONE);
    }

    private static CatalogueSample sample() {
        return CatalogueSample.read(READING, String.join("\n", records()), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    private static List<String> said(final List<Problem> problems) {
        return problems.stream().map(Problem::problem).toList();
    }

    private static EventType type(final String typeId,
                                  final String detail,
                                  final String operation,
                                  final List<Map<String, Object>> placements) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId.replace('-', ' '))
                .eventDetail(detail)
                .actor("event.UserId")
                .recognisedBy(List.of(way(operation)))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .placements(placements.stream().map(TestPlacementCheck::placement).toList())
                .build();
    }

    private static Placement placement(final Map<String, Object> entry) {
        final ModelReader reader = new ModelReader();
        final Placement read = Placement.read(reader, entry, List.of());
        assertThat(reader.errors()).isEmpty();
        return read;
    }

    private static Map<String, Object> placement(final String path, final String field) {
        return placementMap(path, field);
    }

    private static Map<String, Object> placementMap(final String path, final String field) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("path", path);
        out.put("field", field);
        return out;
    }

    private static Map<String, Object> withKeys(final Map<String, Object> entry, final Object... keysAndValues) {
        final Map<String, Object> out = new LinkedHashMap<>(entry);
        for (int i = 0; i + 1 < keysAndValues.length; i += 2) {
            out.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return out;
    }

    private static Way way(final String operation) {
        return Way.read(new ModelReader(), Map.of("when", List.of(Map.of("field", "event.Operation", "equals",
                operation))), List.of());
    }

    // Inbox rules, each with its parameters (a name/value list) and its changes (an old/new list) held as JSON text
    // in msg, twice: by a key with a dot and by one without.
    private static CatalogueSample heldListSample() {
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            final List<Object> parameters = List.of(parameter("Name", "Rule " + n), parameter("From", "b" + n));
            final List<Object> changes = List.of(Map.of("Name", "Name", "OldValue", "Rule " + n, "NewValue",
                    "Rule " + (n + 1)));
            final Map<String, Object> held = new LinkedHashMap<>();
            held.put("params", parameters);
            held.put("rule.params", parameters);
            held.put("changes", changes);
            held.put("rule.changes", changes);
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("Operation", "New-InboxRule");
            record.put("UserId", "jo@acme.com");
            record.put("msg", ToolJson.dumps(held));
            lines.add(ToolJson.dumps(record));
        }
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, List.of("msg"), null, null,
                null);
        return CatalogueSample.read(reading, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    // Users updated as Log Analytics holds Entra's audit log: TargetResources a column of JSON text, an array of
    // targets, each with its properties changed.
    private static CatalogueSample heldTargetSample() {
        final List<String> lines = new ArrayList<>();
        for (int n = 0; n < 3; n++) {
            final Map<String, Object> target = new LinkedHashMap<>();
            target.put("id", "u-" + n);
            target.put("type", "User");
            target.put("userPrincipalName", "user" + n + "@example.org");
            target.put("modifiedProperties", List.of(Map.of("displayName", "DisplayName", "oldValue",
                    "[\"U" + n + "\"]", "newValue", "[\"User " + n + "\"]"), Map.of("displayName",
                    "AccountEnabled", "oldValue", n % 2 == 0
                    ? "[true]"
                    : "[false]", "newValue", n % 2 == 0
                    ? "[false]"
                    : "[true]")));
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("OperationName", "Update user");
            record.put("Identity", "Admin " + n);
            record.put("TargetResources", ToolJson.dumps(List.of(target)));
            lines.add(ToolJson.dumps(record));
        }
        final TranslationMapping reading = CatalogueSample.reading("json", null, null, List.of("TargetResources"),
                null, null, null);
        return CatalogueSample.read(reading, String.join("\n", lines), null, LocalCheck.JSON_PARSER_CUT, null);
    }

    private static EventType heldTargetType(final String detail, final List<Map<String, Object>> placements) {
        final Way way = Way.read(new ModelReader(), Map.of("when", List.of(Map.of("field", "OperationName",
                "equals", "Update user"))), List.of());
        return EventType.builder()
                .typeId(detail + "-User")
                .title(detail + " user")
                .eventDetail(detail)
                .actor("Identity")
                .recognisedBy(List.of(way))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .placements(placements.stream().map(TestPlacementCheck::placement).toList())
                .build();
    }

    private static EventType heldListType(final String detail, final Map<String, Object> placement) {
        final Way way = Way.read(new ModelReader(), Map.of("when", List.of(Map.of("field", "Operation", "equals",
                "New-InboxRule"))), List.of());
        return EventType.builder()
                .typeId(detail + "-InboxRule")
                .title(detail + " inbox rule")
                .eventDetail(detail)
                .actor("UserId")
                .recognisedBy(List.of(way))
                .basis(EventType.AGENT_KNOWLEDGE)
                .confidence("high")
                .status(EventType.PROPOSED)
                .placements(List.of(placement(placement)))
                .build();
    }
}
