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
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SplitterSpec;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The documented event types laid beside the confirmed ones: exact matches after normalising, the layout for the
/// agent, and a documented example checked as a record of the feed.
class TestDocumentedReconcile {

    // The vendor's example of a 1102 as an agent copied it from the documentation: one event on one line.
    private static final String WINDOWS_1102 =
            "<Event xmlns=\"http://schemas.microsoft.com/win/2004/08/events/event\"><System><Provider Name=\""
            + "Microsoft-Windows-Eventlog\" Guid=\"{fc65ddd8-d6ef-4962-83d5-6e5cfe9ce148}\" /><EventID>1102</Ev"
            + "entID><Level>4</Level><Task>104</Task><Channel>Security</Channel><Computer>WIN-R9H529RIO4Y</Comp"
            + "uter><Security /></System><UserData><LogFileCleared xmlns=\"http://manifests.microsoft.com/win/2"
            + "004/08/windows/eventlog\"><SubjectUserSid>S-1-5-21-1004336348-1177238915-682003330-500</SubjectU"
            + "serSid><SubjectUserName>Administrator</SubjectUserName><SubjectDomainName>WIN-R9H529RIO4Y</Subje"
            + "ctDomainName><SubjectLogonId>0x169e9</SubjectLogonId></LogFileCleared></UserData></Event>";
    private static final TranslationMapping JSON = CatalogueSample.reading("json", null, null, List.of(), null,
            null, null);

    @Test
    void normalisingSetsAsideCaseSpacesPunctuationAndCamelCase() {
        assertThat(DocumentedReconcile.normalised("Open Document")).isEqualTo("opendocument");
        assertThat(DocumentedReconcile.normalised("OpenDocument")).isEqualTo("opendocument");
        assertThat(DocumentedReconcile.normalised("open-document")).isEqualTo("opendocument");
        assertThat(DocumentedReconcile.normalised(null)).isEmpty();
    }

    @Test
    void aDocumentedValueLoggedInAnotherSpellingIsTheConfirmedType() {
        final CatalogueSample sample = sample("{\"Operation\":\"OpenDocument\",\"user\":\"alice\"}",
                "{\"Operation\":\"CloseDocument\",\"user\":\"bob\"}");
        final EventType open = type("View-Document", EventType.USER_CONFIRMED, equalsTo("Operation", "OpenDocument"));
        final EventType close = type("Close-Document", EventType.USER_CONFIRMED,
                equalsTo("Operation", "CloseDocument"));
        final EventType documented = type("Open-Document", EventType.DOCUMENTATION,
                equalsTo("Operation", "Open Document"));
        final EventType other = type("Delete-Document", EventType.DOCUMENTATION,
                equalsTo("Operation", "Delete Document"));

        final List<DocumentedReconcile.Match> matches = DocumentedReconcile.exactMatches(List.of(documented, other),
                List.of(open, close), sample);

        assertThat(matches).singleElement().satisfies(match -> {
            assertThat(match.documented()).isEqualTo("Open-Document");
            assertThat(match.sampled()).isEqualTo("View-Document");
            assertThat(match.logged()).isEqualTo("OpenDocument");
            assertThat(match.said()).contains("documented 'Open Document', logged 'OpenDocument'");
        });
    }

    @Test
    void aDocumentedValueWithATrailingFullStopOrSpacesIsTheConfirmedTypeLoggedWithout() {
        final CatalogueSample sample = sample("{\"Operation\":\"NewGroup\"}", "{\"Operation\":\"AddMember\"}");
        final EventType group = type("Create-Group", EventType.USER_CONFIRMED, equalsTo("Operation", "NewGroup"));
        final EventType member = type("Update-Member", EventType.USER_CONFIRMED, equalsTo("Operation", "AddMember"));

        final List<DocumentedReconcile.Match> matches = DocumentedReconcile.exactMatches(List.of(
                type("Create-NewGroup", EventType.DOCUMENTATION, equalsTo("Operation", "NewGroup.")),
                type("Add-Member", EventType.DOCUMENTATION, equalsTo("Operation", "add member"))), List.of(group,
                member), sample);

        assertThat(matches).extracting(DocumentedReconcile.Match::documented, DocumentedReconcile.Match::sampled)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("Create-NewGroup", "Create-Group"),
                        org.assertj.core.groups.Tuple.tuple("Add-Member", "Update-Member"));
    }

    @Test
    void aValueTheSampleHoldsAsDocumentedOrNoConfirmedTypeTakesIsNoMatch() {
        final CatalogueSample sample = sample("{\"Operation\":\"OpenDocument\"}", "{\"Operation\":\"Open_Document\"}");
        final EventType documented = type("Open-Document", EventType.DOCUMENTATION,
                equalsTo("Operation", "Open Document"));
        // Two spellings logged: not certain which is the documented one.
        final EventType open = type("View-Document", EventType.USER_CONFIRMED, oneOf("Operation", "OpenDocument",
                "Open_Document"));

        assertThat(DocumentedReconcile.exactMatches(List.of(documented), List.of(open), sample)).isEmpty();
        // No confirmed type recognises the records holding it.
        assertThat(DocumentedReconcile.exactMatches(List.of(documented), List.of(type("Other", EventType.USER_CONFIRMED,
                equalsTo("Operation", "x"))), sample("{\"Operation\":\"OpenDocument\"}"))).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theLayoutGivesClosestValuesWithTheirConfirmedTypeAndTheRecordFields() {
        final CatalogueSample sample = sample("{\"EventID\":\"4672\",\"SubjectUserName\":\"alice\"}");
        final EventType special = type("Authenticate-SpecialPrivileges", EventType.USER_CONFIRMED,
                equalsTo("EventID", "4672"));
        final EventType documented = type("Special-Logon", EventType.DOCUMENTATION, equalsTo("EventID", "4964"));

        final Map<String, Object> layout = DocumentedReconcile.layout(List.of(documented), List.of(special), sample);

        assertThat((List<?>) layout.get("documented")).singleElement().asString()
                .startsWith("Special-Logon (Special-Logon): EventID (equals '4964'): closest '4672'")
                .endsWith("(confirmed as Authenticate-SpecialPrivileges)");
        assertThat((List<Object>) layout.get("record_fields"))
                .containsExactly("EventID: 4672", "SubjectUserName: alice");
    }

    @Test
    void aPristineExampleIsCheckedAgainstItsTypesConditionAndPlacements() {
        final EventType documented = EventType.builder()
                .typeId("Clear-AuditLog")
                .title("Audit log cleared")
                .eventDetail("Delete")
                .recognisedBy(List.of(new Way(List.of(equalsTo("EventID", "1102")), List.of())))
                .placements(List.of(new Placement(Map.of("path", "EventSource/User/Id", "field", "SubjectUserName")),
                        new Placement(Map.of("path", "EventSource/User/Domain", "field", "Domain"))))
                .basis(EventType.DOCUMENTATION)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        final DocumentedReconcile.ExampleCheck pristine = DocumentedReconcile.checkExample(documented,
                sample("{\"EventID\":\"1102\",\"SubjectUserName\":\"dadmin\"}"));
        final DocumentedReconcile.ExampleCheck notRecognised = DocumentedReconcile.checkExample(documented,
                sample("{\"EventID\":\"1100\",\"SubjectUserName\":\"dadmin\"}"));
        final DocumentedReconcile.ExampleCheck unread = DocumentedReconcile.checkExample(documented, null);

        assertThat(pristine.pristine()).isTrue();
        assertThat(pristine.recognised()).isTrue();
        assertThat(pristine.missingFields()).containsExactly("Domain");
        assertThat(pristine.fields()).contains("SubjectUserName");
        assertThat(notRecognised.recognised()).isFalse();
        assertThat(unread.pristine()).isFalse();
    }

    @Test
    void aSingleCompleteEventIsOneRecordOfAnXmlFragmentsFeedSoItsExampleIsPristine() {
        final TranslationMapping fragments = CatalogueSample.reading("xml_fragments", "Event",
                "http://schemas.microsoft.com/win/2004/08/events/event", null, null, null, null);
        final EventType cleared = EventType.builder()
                .typeId("Clear-AuditLog")
                .title("Audit log cleared")
                .eventDetail("Delete")
                .recognisedBy(List.of(new Way(List.of(equalsTo("System/EventID", "1102")), List.of())))
                .basis(EventType.DOCUMENTATION)
                .confidence("high")
                .status(EventType.PROPOSED)
                .build();

        final DocumentedReconcile.ExampleCheck checked = DocumentedReconcile.checkExample(cleared,
                CatalogueSample.read(fragments, WINDOWS_1102 + "\n", null, 0, null));

        assertThat(checked.pristine()).as("pristine").isTrue();
        assertThat(checked.recognised()).as("recognised").isTrue();
        // Not complete: not one record.
        assertThat(DocumentedReconcile.checkExample(cleared, CatalogueSample.read(fragments,
                WINDOWS_1102.substring(0, 200) + "\n", null, 0, null)).pristine()).isFalse();
    }

    @Test
    void anExampleKeptWholeByTheSplittersCatchAllIsNotPristine() {
        final TranslationMapping text = CatalogueSample.reading("data_splitter", null, null, null, null, null, null);
        final SplitterSpec keyValues = SplitterSpec.builder("key_value").catchAll(true).build();
        final EventType deleted = type("Delete-File", EventType.DOCUMENTATION, equalsTo("act", "file_delete"));

        final DocumentedReconcile.ExampleCheck read = DocumentedReconcile.checkExample(deleted,
                CatalogueSample.read(text, "act=file_delete usr=dave path=/a.txt\n", keyValues, 0, null));
        final DocumentedReconcile.ExampleCheck prose = DocumentedReconcile.checkExample(deleted,
                CatalogueSample.read(text, "A user deleted a file from a vault.\n", keyValues, 0, null));

        assertThat(read.pristine()).isTrue();
        assertThat(prose.pristine()).isFalse();
    }

    @Test
    void theDescriptionComesFromTheRecordsMessageConstantOrVaryingElseTheTypesOwnText() {
        final CatalogueSample sample = sample(
                "{\"op\":\"login\",\"message\":\"Logon OK\"}",
                "{\"op\":\"login\",\"message\":\"Logon  ok\"}",
                "{\"op\":\"logout\",\"message\":\"alice left\"}",
                "{\"op\":\"logout\",\"message\":\"bob left\"}",
                "{\"op\":\"scan\"}",
                "{\"op\":\"close\",\"comment\":\"fixed the printer\"}");
        final Map<String, Object> common = Map.of("common", List.of(Map.of("path", "EventDetail/Description", "field",
                "message")));
        final EventType login = type("Authenticate-Logon", EventType.USER_CONFIRMED, equalsTo("op", "login"));
        final EventType logout = type("Authenticate-Logoff", EventType.USER_CONFIRMED, equalsTo("op", "logout"));
        final EventType scan = type("Alert-Scan", EventType.USER_CONFIRMED, equalsTo("op", "scan"));
        final EventType close = type("Update-Ticket", EventType.USER_CONFIRMED, equalsTo("op", "close"));

        // The same message in every record, as logged (not normalised).
        assertThat(DocumentedReconcile.descriptionSource(login, sample, common))
                .isEqualTo(new DocumentedReconcile.DescriptionSource("message", null, true));
        assertThat(DocumentedReconcile.descriptionSource(login, sample("{\"op\":\"login\",\"message\":\"Logon OK\"}",
                "{\"op\":\"login\",\"message\":\"Logon OK\"}"), common))
                .isEqualTo(new DocumentedReconcile.DescriptionSource("message", "Logon OK", false));
        // Messages that differ.
        assertThat(DocumentedReconcile.descriptionSource(logout, sample, common).varies()).isTrue();
        // None of its records holds the message: the type's own text, fixed.
        assertThat(DocumentedReconcile.descriptionSource(scan, sample, common).fixed()).isTrue();
        // No message in the draft: a field of free text a person wrote.
        assertThat(DocumentedReconcile.descriptionSource(close, sample, Map.of()))
                .isEqualTo(new DocumentedReconcile.DescriptionSource("comment", "fixed the printer", false));
        // Neither: fixed.
        assertThat(DocumentedReconcile.descriptionSource(login, sample, Map.of()).fixed()).isTrue();
        assertThat(DocumentedReconcile.descriptionSource(login, null, common).fixed()).isTrue();
    }

    @Test
    void theDraftsRuleTakingMostOfTheTypesRecordsSaysWhereItsMessageIs() {
        final CatalogueSample sample = sample("{\"op\":\"login\",\"text\":\"Logon OK\",\"message\":\"a\"}",
                "{\"op\":\"login\",\"text\":\"Logon OK\",\"message\":\"b\"}");
        final Map<String, Object> mapping = Map.of(
                "common", List.of(Map.of("path", "EventDetail/Description", "field", "message")),
                "events", List.of(Map.of("name", "other", "when", List.of(Map.of("field", "op", "equals", "x")),
                                "fields", List.of(Map.of("path", "EventDetail/Description", "field", "message"))),
                        Map.of("name", "login", "when", List.of(Map.of("field", "op", "equals", "login")),
                                "fields", List.of(Map.of("path", "EventDetail/Description", "field", "text")))));

        assertThat(DocumentedReconcile.descriptionSource(type("Authenticate-Logon", EventType.USER_CONFIRMED,
                equalsTo("op", "login")), sample, mapping))
                .isEqualTo(new DocumentedReconcile.DescriptionSource("text", "Logon OK", false));
    }

    private static CatalogueSample sample(final String... lines) {
        return CatalogueSample.read(JSON, String.join("\n", lines) + "\n", null, 0, null);
    }

    private static EventType type(final String typeId, final String basis, final Condition condition) {
        return EventType.builder()
                .typeId(typeId)
                .title(typeId)
                .eventDetail("Process")
                .recognisedBy(List.of(new Way(List.of(condition), List.of())))
                .basis(basis)
                .confidence("high")
                .status(EventType.USER_CONFIRMED.equals(basis)
                        ? EventType.CONFIRMED
                        : EventType.PROPOSED)
                .build();
    }

    private static Condition equalsTo(final String field, final String value) {
        return Condition.fromJson(Map.of("field", field, "equals", value));
    }

    private static Condition oneOf(final String field, final String... values) {
        return Condition.fromJson(Map.of("field", field, "one_of", List.of(values)));
    }
}
