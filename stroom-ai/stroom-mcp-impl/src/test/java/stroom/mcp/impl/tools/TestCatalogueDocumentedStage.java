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

import stroom.ai.impl.AiAuditLog;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.mcp.impl.tools.manual.DocumentedManual;
import stroom.mcp.impl.tools.manual.ExtractionEntry;
import stroom.mcp.impl.tools.manual.ManualSection;
import stroom.mcp.impl.tools.manual.SectionKind;
import stroom.util.json.JsonUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.assertj.core.api.Assertions.assertThat;

/// The documented step of catalogue_event_types: documented event types the sample has no record of wait until the
/// sampled event types and the catch-all are confirmed; then those logged under another spelling are merged without
/// asking, the rest laid out for the agent's alignment (its looser matches put to the user in one form, labels and
/// examples recorded, a pristine example checked), then searched for, kept or left out, never a form a type.
class TestCatalogueDocumentedStage {

    private static final String BUILD = "acme";
    private static final String FEED = "ACME";
    private static final long SAMPLE_STREAM = 7L;

    private final BuildWorld world = new BuildWorld();
    private final HeldSchemas heldSchemas = Mockito.mock(HeldSchemas.class);
    private final SampleStreamTexts sampleStreamTexts = SampleStreamTextsMocks.mock();
    private final Consent consent = new Consent(() -> Mockito.mock(AiAuditLog.class));
    private final FakeBuildFacts facts = new FakeBuildFacts();
    private final BuildPlan plan = new BuildPlan(facts, world.guard(), consent, new BuildMemory());
    private final EventVersions eventVersions = new EventVersions(heldSchemas, consent, new BuildMemory(),
            world::guard, world::records, () -> Mockito.mock(EventsTargetInference.class));
    private final RecordSourceNotesTool notesTool = new RecordSourceNotesTool(world.guard(), world.documentAccess,
            new DocumentWrites(world.documentAccess), eventVersions, plan);
    private final TranslationBuilds builds = Mockito.mock(TranslationBuilds.class);
    private final SourceTypeRegistries registries = Mockito.mock(SourceTypeRegistries.class);
    private final CatalogueEventTypesTool tool = new CatalogueEventTypesTool(notesTool, sampleStreamTexts, consent,
            plan, builds, world::records, () -> 1_800_000_000_000L);

    @BeforeEach
    void setUp() {
        Mockito.when(heldSchemas.eventVersions()).thenReturn(List.of("4.1.0"));
        Mockito.when(heldSchemas.eventSchema("4.1.0")).thenReturn(schema());
        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("feed", FEED)));
        Mockito.when(sampleStreamTexts.read(List.of(SAMPLE_STREAM))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample()), List.of()));
        tool.setSourceTypeRegistries(() -> registries);
        // The vendor's documentation the documented event types come from, kept in the build's source notes: without
        // it, basis documentation is refused. The build's own feed first: notes are refused for a build with no feed
        // yet.
        facts.docs.add(FakeBuildFacts.doc("Feed", "f", FEED));
        ShownFirst.execute(notesTool, BuildToolCalls.call(ToolName.RECORD_SOURCE_NOTES.id(),
                JsonUtil.writeValueAsString(Map.of(
                "build", BUILD, "source", BUILD, "summary", "A records app's audit log.", "documents", List.of(Map.of(
                        "title", "Event codes", "text", "The audit log's event codes."))), false)),
                BuildToolCalls.context());
    }

    @Test
    void theSampledEventTypesAreConfirmedBeforeTheDocumentedOnesAreRaised() {
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(Map.of(5L, kv("login", "u1"), 3L,
                kv("archive", "u3"))));
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.DOCUMENTATION, "purge"),
                kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive"),
                kvType("Delete-Backup", "Delete", EventType.DOCUMENTATION, "wipe")));
        final Answering user = new Answering((intro, options) -> options.getFirst());

        final List<String> statuses = confirmAll(user, Map.of());

        // The sampled ones and the catch-all first, every form before the documented step's.
        final int step = statuses.indexOf("documented_step");
        assertThat(step).as("statuses %s", statuses).isPositive();
        assertThat(statuses.subList(0, step)).doesNotContain("documented_searched", "documented_decided",
                "needs_documented_choice");
        final int firstDocumentedForm = firstIndex(user.asked, "documentation lists");
        assertThat(firstDocumentedForm).as("forms %s", user.asked).isPositive();
        assertThat(user.asked.subList(0, firstDocumentedForm)).allSatisfy(intro -> assertThat(intro)
                .doesNotContain("Create-Archive", "Delete-Backup"));
        final Catalogue catalogue = SourceNotes.catalogue(notes());
        assertThat(catalogue.eventTypes()).allSatisfy(type -> assertThat(type.confirmed()).isTrue());
        assertThat(catalogue.catchAll().confirmed()).isTrue();
        assertThat(map(map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY))
                .get(DocumentedTypes.DECISIONS)))
                .containsEntry("Create-Archive", DocumentedTypes.FOUND)
                .containsEntry("Delete-Backup", DocumentedTypes.KEEP);
        // The Events documentation says so of the type kept.
        assertThat(DocumentedTypes.keptUnseenSaid(notes())).containsExactly(Map.entry("Delete-Backup",
                "from the vendor documentation, not seen in the data (unverified)"));
    }

    @Test
    void aDocumentedTypeLoggedUnderAnotherSpellingIsMergedWithoutAsking() {
        final Map<String, Object> logIn = kvType("Authenticate-LogIn", "Authenticate", EventType.DOCUMENTATION,
                "Log In");
        logIn.put("description", "A user logged in (vendor)");
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"), logIn));
        final Answering user = new Answering((intro, options) -> options.getFirst());

        final List<String> statuses = confirmAll(user, Map.of());

        assertThat(statuses).contains("documented_reconciled").doesNotContain("documented_step");
        assertThat(String.valueOf(merged)).contains("Authenticate-LogIn is Authenticate-Logon",
                "documented 'Log In', logged 'login'");
        assertThat(user.asked).noneSatisfy(intro -> assertThat(intro).contains("LogIn"));
        final Catalogue catalogue = SourceNotes.catalogue(notes());
        assertThat(catalogue.eventTypes()).extracting(EventType::typeId)
                .containsExactly("Authenticate-Logon", "Delete-Records");
        // The descriptions differ: put to the user, the current one their first option where the agent suggested
        // none.
        assertThat(catalogue.eventTypes().getFirst().description()).isEqualTo("Test: Authenticate-Logon");
    }

    @Test
    void theAgentsAlignmentIsTakenItsLooserMatchesPutToTheUserInOneForm() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                kvType("Delete-Purged", "Delete", EventType.DOCUMENTATION, "records purged"),
                kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive")));
        final Answering user = new Answering((intro, options) -> options.getFirst());
        final Map<String, Object> alignment = Map.of(
                "same", List.of(Map.of("documented", "Delete-Purged", "sampled", "Delete-Records")),
                "labels", List.of(Map.of("label", "Operator", "field", "user")),
                "examples", List.of(Map.of("type_id", "Create-Archive", "text", kv("archive", "u9")),
                        Map.of("type_id", "Create-Archive", "text", "action => archive   <-- the operation")));

        final List<String> statuses = confirmAll(user, alignment);

        assertThat(statuses).contains("documented_step");
        assertThat(user.asked).filteredOn(intro -> intro.contains("under another name")).singleElement().asString()
                .contains("Delete-Purged (documented) is Delete-Records");
        final Map<String, Object> state = map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY));
        assertThat(map(state.get(DocumentedTypes.MERGED))).containsEntry("Delete-Purged", "Delete-Records");
        assertThat(list(state.get(DocumentedTypes.LABELS))).singleElement().satisfies(label -> assertThat(label)
                .containsEntry("field", "user").containsEntry("in", "records"));
        assertThat(list(map(state.get(DocumentedTypes.EXAMPLES)).get("Create-Archive")))
                .extracting(example -> example.get("pristine"), example -> example.get("recognised"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple(true, true),
                        org.assertj.core.groups.Tuple.tuple(false, false));
        assertThat(DocumentedTypes.checkedByExample(notes(), "Create-Archive")).isTrue();
        // An example is a check only: the agent is told never to upload it to the feed or step it.
        assertThat(merged.toString()).contains("a check record only (never seen data, never uploaded to the feed or "
                                               + "stepped)").contains("An example is a check only: never uploaded to "
                                                                      + "the feed or stepped");
        assertThat(DocumentedTypes.keptUnseenSaid(notes())).containsEntry("Create-Archive",
                "from the vendor documentation, not seen in the data (checked against the documentation's example)");
        assertThat(DocumentedTypes.labelFields(notes())).containsExactly("user");
        assertThat(DocumentedTypes.pristineExamples(notes())).containsExactly(kv("archive", "u9"));
        // The pristine example's fields as the feed's records are read: what an unseen type's mapping may read.
        assertThat(DocumentedTypes.pristineFields(notes())).contains("action", "user");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .containsExactly("Authenticate-Logon", "Delete-Records", "Create-Archive");
    }

    @Test
    void aLabelsBareNameEndingOneRecordFieldIsTakenAsItAndOneInNeitherIsSaidWithTheLikelyFields() {
        sampleIs(json("login", "u1") + json("logout", "u1") + json("login", "u2"));
        propose(List.of(proposal("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "code", "login",
                        "actor.name"),
                proposal("Authenticate-Logoff", "Authenticate", EventType.AGENT_KNOWLEDGE, "code", "logout",
                        "actor.name"),
                proposal("Create-Archive", "Create", EventType.DOCUMENTATION, "code", "archive", "actor.name")));
        final Answering user = new Answering((intro, options) -> options.getFirst());
        final Map<String, Object> alignment = Map.of("labels", List.of(
                Map.of("label", "Account Domain", "field", "Domain"),
                Map.of("label", "Account Name", "field", "name"),
                Map.of("label", "Workstation", "field", "WorkstationName"),
                Map.of("label", "Operation", "field", "code")));

        confirmAll(user, alignment);

        final Map<String, Object> state = map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY));
        assertThat(list(state.get(DocumentedTypes.LABELS)))
                .extracting(label -> label.get("field"), label -> label.get("in"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("actor.domain", "records"),
                        org.assertj.core.groups.Tuple.tuple("name", "neither"),
                        org.assertj.core.groups.Tuple.tuple("WorkstationName", "neither"),
                        org.assertj.core.groups.Tuple.tuple("code", "records"));
        assertThat(merged.toString())
                .contains("'Account Domain' -> Domain taken as actor.domain, the one field ending in that name")
                .contains("'Account Name' -> name is in neither the records nor a pristine example; likely one of "
                          + "actor.name, target.name")
                .contains("'Workstation' -> WorkstationName is in neither the records nor a pristine example: give "
                          + "the field as record_fields names it")
                .doesNotContain("'Operation'");
    }

    @Test
    void withoutTheDocumentedStepNoPristineFieldsAreGivenSoTheDraftChecksNothing() {
        assertThat(DocumentedTypes.pristineFields(notes())).isNull();
    }

    @Test
    void aLabelsFieldGivenAsAPathStaysAsGivenUnlessItIsTheSamePathButForNamespacePrefixes() {
        sampleIs(xml("4672", "alice") + xml("4672", "bob") + xml("4688", "carol"));
        propose(List.of(proposal("Assign-Privileges", "Authorise", EventType.AGENT_KNOWLEDGE, "System/EventID",
                        "4672", "EventData/Data[@Name='SubjectUserName']"),
                proposal("Delete-Process", "Delete", EventType.AGENT_KNOWLEDGE, "System/EventID", "4688",
                        "EventData/Data[@Name='SubjectUserName']"),
                proposal("Clear-AuditLog", "Delete", EventType.DOCUMENTATION, "System/EventID", "1102",
                        "EventData/Data[@Name='SubjectUserName']")));
        final Answering user = new Answering((intro, options) -> options.getFirst());
        final Map<String, Object> alignment = Map.of("labels", List.of(
                Map.of("label", "Account Name", "field", "UserData/LogFileCleared/SubjectUserName"),
                Map.of("label", "Logon Domain", "field", "UserData/LogonInfo/SubjectDomainName")));

        confirmAll(user, alignment);

        final Map<String, Object> state = map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY));
        assertThat(list(state.get(DocumentedTypes.LABELS)))
                .extracting(label -> label.get("field"), label -> label.get("in"))
                .containsExactly(
                        // The records' path, its namespace prefixes left out.
                        org.assertj.core.groups.Tuple.tuple("UserData/*:LogFileCleared/*:SubjectUserName", "records"),
                        // A path no field has, though one ends in its last name: as given.
                        org.assertj.core.groups.Tuple.tuple("UserData/LogonInfo/SubjectDomainName", "neither"));
        assertThat(merged.toString())
                .contains("'Account Name' -> UserData/LogFileCleared/SubjectUserName taken as "
                          + "UserData/*:LogFileCleared/*:SubjectUserName, the same path as named")
                .contains("'Logon Domain' -> UserData/LogonInfo/SubjectDomainName is in neither the records nor a "
                          + "pristine example; likely one of EventData/Data[@Name='SubjectDomainName']");
    }

    @Test
    void anExampleOfAConfirmedSampledTypeIsRefusedAsTheSamePairsAre() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive")));
        final Answering user = new Answering((intro, options) -> options.getFirst());
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 20 && !"documented_step".equals(step.get("status")); round++) {
            final Map<String, Object> args = new LinkedHashMap<>(confirm());
            args.put("catch_all", Map.of("allow_unknown", "Kept as Unknown"));
            step = call(args, user.context());
        }
        assertThat(step).containsEntry("status", "documented_step");
        final Map<String, Object> args = new LinkedHashMap<>(confirm());
        args.put(DocumentedTypes.ALIGNMENT_ARG, Map.of("examples", List.of(Map.of("type_id", "Authenticate-Logon",
                "text", kv("login", "u1")))));

        final String refused = text(args, user.context());

        assertThat(refused).contains("examples are each {type_id of a documented event type with no "
                                                     + "record in the sample, text}");
        // Nothing of the alignment kept.
        assertThat(DocumentedTypes.pristineExamples(notes())).isEmpty();
    }

    @Test
    void aDescriptionTheVendorsButForPunctuationCaseOrSpacingIsKeptWithoutAsking() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                described(kvType("Authenticate-LogIn", "Authenticate", EventType.DOCUMENTATION, "Log In"),
                        "test -- AUTHENTICATE  logon.")));
        final Answering user = new Answering((intro, options) -> options.getFirst());

        final List<String> statuses = confirmAll(user, Map.of());

        assertThat(statuses).contains("documented_reconciled").doesNotContain("documented_descriptions");
        assertThat(user.asked).noneSatisfy(intro -> assertThat(intro).contains("differs from the vendor's"));
        assertThat(String.valueOf(merged)).contains("Authenticate-Logon's description kept");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").description())
                .isEqualTo("Test: Authenticate-Logon");
    }

    @Test
    void aRecordsMessageThatVariesIsKeptNotComparedWithTheVendors() {
        sampleIs(kv("login", "u1", "u1 signed in") + kv("login", "u2", "u2 signed in") + kv("purge", "u0", null));
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                described(kvType("Authenticate-LogIn", "Authenticate", EventType.DOCUMENTATION, "Log In"),
                        "A user logged in to the console")));
        final Answering user = new Answering((intro, options) -> options.getFirst());

        final List<String> statuses = confirmAll(user, Map.of());

        assertThat(statuses).contains("documented_reconciled").doesNotContain("documented_descriptions");
        assertThat(user.asked).noneSatisfy(intro -> assertThat(intro).contains("differs from the vendor's"));
        assertThat(String.valueOf(merged)).contains("Authenticate-Logon's description is its records' own message "
                                                    + "(msg), which varies");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").description())
                .isEqualTo("Test: Authenticate-Logon");
        assertThat(fixedDescriptions()).isEmpty();
    }

    @Test
    void aConstantLoggedMessageThatDiffersIsPutToTheUserInATableTheSuggestionFirst() {
        sampleIs(kv("login", "u1", "Logon OK") + kv("login", "u2", "Logon OK") + kv("purge", "u0", null));
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                described(kvType("Authenticate-LogIn", "Authenticate", EventType.DOCUMENTATION, "Log In"),
                        "A user logged in to the console")));
        final Answering user = new Answering((intro, options) -> options.getFirst());

        final List<String> statuses = confirmAll(user, Map.of("descriptions", List.of(Map.of("type_id",
                "Authenticate-Logon", "suggested", "A user logged on to the console (Logon OK)"))));

        // The agent asked for its suggestion first, then one form, its table shown before it.
        assertThat(statuses).containsSubsequence("documented_descriptions", "documented_reconciled");
        assertThat(user.shown).filteredOn(table -> table.contains("Descriptions that differ")).singleElement()
                .asString().contains("| `Authenticate-Logon` | Logged: Logon OK | A user logged in to the console "
                                     + "| A user logged on to the console (Logon OK) |");
        assertThat(user.asked).filteredOn(intro -> intro.contains("differs from the vendor's")).hasSize(1);
        // The suggestion, the form's first option, written as fixed text in place of the message.
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").description())
                .isEqualTo("A user logged on to the console (Logon OK)");
        assertThat(fixedDescriptions()).containsExactly("Authenticate-Logon");
    }

    @Test
    void eachRowsChoiceIsAppliedTheLoggedOrConfirmedTextKeptOrReplaced() {
        sampleIs(kv("login", "u1", "Logon OK") + kv("login", "u2", "Logon OK") + kv("logout", "u1", null)
                 + kv("purge", "u0", null) + kv("view", "u3", "Report viewed"));
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Authenticate-Logoff", "Authenticate", EventType.AGENT_KNOWLEDGE, "logout"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                kvType("View-Report", "View", EventType.AGENT_KNOWLEDGE, "view"),
                described(kvType("Authenticate-LogIn", "Authenticate", EventType.DOCUMENTATION, "Log In"),
                        "A user logged in"),
                described(kvType("Authenticate-LogOut", "Authenticate", EventType.DOCUMENTATION, "Log Out"),
                        "A user logged out"),
                described(kvType("Delete-Purge", "Delete", EventType.DOCUMENTATION, "PURGE"),
                        "Records were purged"),
                described(kvType("View-Page", "View", EventType.DOCUMENTATION, "VIEW"),
                        "A report was opened")));
        final Answering user = new Answering((intro, options) -> options.getFirst());
        user.picks.put("Authenticate-Logon", "Vendor");
        user.picks.put("Authenticate-Logoff", "Current");
        user.picks.put("Delete-Records", "Suggested (recommended)");
        user.picks.put("View-Report", "Logged (current)");

        confirmAll(user, Map.of("descriptions", List.of(
                Map.of("type_id", "Authenticate-Logon", "suggested", "A user logged in (Logon OK)"),
                Map.of("type_id", "Delete-Records", "suggested", "Records were purged by an operator"))));

        // One form, a row each.
        assertThat(user.asked).filteredOn(intro -> intro.contains("differs from the vendor's")).singleElement()
                .asString().startsWith("4 merged event type(s)");
        final Catalogue catalogue = SourceNotes.catalogue(notes());
        // Vendor over a logged message: fixed text in place of the message.
        assertThat(catalogue.eventType("Authenticate-Logon").description()).isEqualTo("A user logged in");
        // Current, the confirmed text: kept.
        assertThat(catalogue.eventType("Authenticate-Logoff").description()).isEqualTo("Test: Authenticate-Logoff");
        // Suggested over the confirmed text: replaces it, nothing fixed over a message.
        assertThat(catalogue.eventType("Delete-Records").description())
                .isEqualTo("Records were purged by an operator");
        // Logged, the current message: kept, the catalogue's text as it was.
        assertThat(catalogue.eventType("View-Report").description()).isEqualTo("Test: View-Report");
        assertThat(fixedDescriptions()).containsExactly("Authenticate-Logon");
        assertThat(map(map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY))
                .get("descriptions")).keySet())
                .containsExactlyInAnyOrder("Authenticate-Logon", "Authenticate-Logoff", "Delete-Records",
                        "View-Report");
        assertThat(String.valueOf(merged)).contains("Authenticate-Logon's description: the vendor's, as the user "
                                                    + "chose, written as fixed text in place of its records' message "
                                                    + "(msg), which is kept as Data");
    }

    @Test
    void manyDifferingDescriptionsAreAskedOfInOneFormNeverOneAType() {
        final StringBuilder records = new StringBuilder(kv("login", "u1", null));
        final List<Map<String, Object>> proposals = new ArrayList<>(List.of(kvType("Authenticate-Logon",
                "Authenticate", EventType.AGENT_KNOWLEDGE, "login")));
        final List<Map<String, Object>> suggested = new ArrayList<>();
        for (int n = 0; n < 60; n++) {
            records.append(kv("code%03d".formatted(n), "u1", null));
            proposals.add(kvType("Delete-Code%03d".formatted(n), "Delete", EventType.AGENT_KNOWLEDGE,
                    "code%03d".formatted(n)));
            proposals.add(described(kvType("Delete-Vendor%03d".formatted(n), "Delete", EventType.DOCUMENTATION,
                    "CODE %03d".formatted(n)), "Vendor's words %03d".formatted(n)));
            suggested.add(Map.of("type_id", "Delete-Code%03d".formatted(n), "suggested",
                    "Suggested words %03d".formatted(n)));
        }
        sampleIs(records.toString());
        propose(proposals);
        final Answering user = new Answering((intro, options) -> options.getFirst());

        confirmAll(user, Map.of("descriptions", suggested));

        assertThat(user.asked).filteredOn(intro -> intro.contains("differs from the vendor's")).singleElement()
                .asString().startsWith("60 merged event type(s)");
        final Catalogue catalogue = SourceNotes.catalogue(notes());
        assertThat(catalogue.eventType("Delete-Code000").description()).isEqualTo("Suggested words 000");
        assertThat(catalogue.eventType("Delete-Code059").description()).isEqualTo("Suggested words 059");
        assertThat(catalogue.eventTypes()).hasSize(61);
    }

    @Test
    void withoutFormsTheDescriptionsAreAskedInTheChatAndAnsweredByDocumented() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                described(kvType("Authenticate-LogIn", "Authenticate", EventType.DOCUMENTATION, "Log In"),
                        "A user logged in (vendor)")));
        final Answering user = new Answering((intro, options) -> options.getFirst());
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 20 && !"documented_descriptions".equals(step.get("status")); round++) {
            final Map<String, Object> args = new LinkedHashMap<>(confirm());
            args.put("catch_all", Map.of("allow_unknown", "Kept as Unknown"));
            step = call(args, user.context());
        }
        assertThat(step).containsEntry("status", "documented_descriptions");
        final Map<String, Object> suggest = new LinkedHashMap<>(confirm());
        suggest.put(DocumentedTypes.ALIGNMENT_ARG, Map.of("descriptions", List.of(Map.of("type_id",
                "Authenticate-Logon", "suggested", "A user logged on"))));

        final Map<String, Object> asked = call(suggest, BuildToolCalls.context());

        assertThat(asked).containsEntry("status", "needs_documented_choice")
                .containsEntry("question", "Which description for each merged event type?");
        assertThat(String.valueOf(asked.get("hint"))).contains("A user logged in (vendor)", "A user logged on");
        final Map<String, Object> answered = call(withArg(DocumentedTypes.ARG, "Authenticate-Logon=vendor"),
                BuildToolCalls.context());
        assertThat(answered.get("status")).isNotEqualTo("needs_documented_choice");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").description())
                .isEqualTo("A user logged in (vendor)");
    }

    @Test
    void aDescriptionsAnswerInTheChatIsNotTakenForTheDocumentedTypesQuestionThatFollows() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                described(kvType("Authenticate-LogIn", "Authenticate", EventType.DOCUMENTATION, "Log In"),
                        "A user logged in (vendor)"),
                kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive")));
        final Answering user = new Answering((intro, options) -> options.getFirst());
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 20 && !"documented_step".equals(step.get("status")); round++) {
            final Map<String, Object> args = new LinkedHashMap<>(confirm());
            args.put("catch_all", Map.of("allow_unknown", "Kept as Unknown"));
            step = call(args, user.context());
        }
        assertThat(step).containsEntry("status", "documented_step");
        final Map<String, Object> aligned = new LinkedHashMap<>(confirm());
        aligned.put(DocumentedTypes.ALIGNMENT_ARG, Map.of("descriptions", List.of(Map.of("type_id",
                "Authenticate-Logon", "suggested", "A user logged on"))));
        final Map<String, Object> asked = call(aligned, BuildToolCalls.context());
        assertThat(asked).containsEntry("question", "Which description for each merged event type?");

        // The answer is the descriptions' only: the documented types' question is asked next, not answered by it.
        final Map<String, Object> answered = call(withArg(DocumentedTypes.ARG, "Authenticate-Logon=vendor"),
                BuildToolCalls.context());

        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").description())
                .isEqualTo("A user logged in (vendor)");
        assertThat(answered.get("status")).isNotEqualTo("needs_documented_choice");
        final Map<String, Object> next = call(confirm(), BuildToolCalls.context());
        assertThat(next).containsEntry("status", "needs_documented_choice");
        assertThat(String.valueOf(next.get("question"))).startsWith("Search the feed for the documented event types");
    }

    @Test
    void theSearchsResultListsTheTypesFoundAndOnlyTheFirstPageOfThoseNotFound() {
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(Map.of(5L, kv("code007", "u1"))));
        final List<Map<String, Object>> proposals = new ArrayList<>(List.of(
                kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge")));
        for (int n = 0; n < 120; n++) {
            proposals.add(kvType("Delete-Code%03d".formatted(n), "Delete", EventType.DOCUMENTATION,
                    "code%03d".formatted(n)));
        }
        propose(proposals);
        final Answering user = new Answering((intro, options) -> options.getFirst());
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 30 && !"documented_searched".equals(step.get("status")); round++) {
            final Map<String, Object> args = new LinkedHashMap<>(confirm());
            args.put("catch_all", Map.of("allow_unknown", "Kept as Unknown"));
            if ("documented_step".equals(step.get("status"))) {
                args.put(DocumentedTypes.ALIGNMENT_ARG, Map.of());
            }
            step = call(args, user.context());
        }

        assertThat(step).containsEntry("status", "documented_searched");
        // The one found, then the 50 of the first page not found; the other 69 counted.
        assertThat(list(step.get("documented"))).hasSize(51)
                .anySatisfy(entry -> assertThat(entry).containsEntry("type_id", "Delete-Code007")
                        .containsEntry("found", "in the build's source types"));
        assertThat(String.valueOf(step.get("not_found_yet"))).startsWith("119 not found yet; only the 50 of the "
                                                                          + "first page (page 1 of 3)");
        assertThat(String.valueOf(step.get("hint"))).contains("Not found yet: 119, the first page's Delete-Code000")
                .doesNotContain("Delete-Code119");
    }

    @Test
    void documentedTypesSharingAValueAreKeptUnverifiedAndNeverTranslatedByItAlone() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive"),
                kvType("Create-ArchiveCopy", "Create", EventType.DOCUMENTATION, "Archive"),
                kvType("Delete-Backup", "Delete", EventType.DOCUMENTATION, "wipe")));
        // Kept as documented, not searched for.
        final Answering user = new Answering((intro, options) -> options.get(1));

        confirmAll(user, Map.of());

        final Map<String, String> kept = DocumentedTypes.keptUnseenSaid(notes());
        assertThat(kept.get("Create-Archive")).contains("unverified: its value is shared with Create-ArchiveCopy and "
                                                        + "nothing given tells them apart");
        assertThat(kept.get("Create-ArchiveCopy")).contains("shared with Create-Archive");
        assertThat(kept.get("Delete-Backup")).isEqualTo("from the vendor documentation, not seen in the data "
                                                        + "(unverified)");
        assertThat(DocumentedTypes.sharedValues(notes())).containsExactly("Create-Archive", "Create-ArchiveCopy");
        // The user saw why before keeping them.
        assertThat(user.shown).anySatisfy(detail -> assertThat(detail).contains(
                "Create-ArchiveCopy (Create ArchiveCopy) (unverified: its value is shared with Create-Archive"));
    }

    @Test
    void theManualsExtractionFlagsAValueSharedElsewhereAndADocumentationErrorWithItsNote() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive"),
                kvType("Delete-Backup", "Delete", EventType.DOCUMENTATION, "wipe")));
        tool.setManuals((build, notes) -> new DocumentedManual(chapters(), List.of(
                new ExtractionEntry("s1", "archive", "Archive created", "", null, null, null, true, null),
                new ExtractionEntry("s2", "wipe", "Backup wiped", "", null, null, null, false,
                        "two operations run together in one cell"))));
        final Answering user = new Answering((intro, options) -> options.get(1));

        confirmAll(user, Map.of());

        final Map<String, String> kept = DocumentedTypes.keptUnseenSaid(notes());
        assertThat(kept.get("Create-Archive")).contains("unverified: the manual documents its value for other event "
                                                        + "types too");
        assertThat(kept.get("Delete-Backup")).contains("unverified: two operations run together in one cell");
        assertThat(DocumentedTypes.sharedValues(notes())).containsExactly("Create-Archive");
    }

    @Test
    void hundredsOfDocumentedTypesAreAskedOfInAFewFormsNeverOneAType() {
        final List<Map<String, Object>> proposals = new ArrayList<>(List.of(
                kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge")));
        for (int n = 0; n < 150; n++) {
            proposals.add(kvType("Delete-Code%03d".formatted(n), "Delete", EventType.DOCUMENTATION,
                    "code%03d".formatted(n)));
        }
        propose(proposals);
        final Answering user = new Answering((intro, options) -> options.getFirst());

        final List<String> statuses = confirmAll(user, Map.of());

        // Without a manual's outline, paged 50 a page: three pages laid out for the agent, three forms deciding them
        // and three settling those not found, never a form a type.
        assertThat(statuses.stream().filter("documented_step"::equals).count()).isEqualTo(3L);
        assertThat(user.asked).filteredOn(intro -> intro.contains("50 event type(s) the build's sample has no record"))
                .hasSize(3)
                .anySatisfy(intro -> assertThat(intro).contains("page 1 of 3"))
                .anySatisfy(intro -> assertThat(intro).contains("page 3 of 3"));
        assertThat(user.asked).filteredOn(intro -> intro.contains("were not found in the feed")).hasSize(3);
        assertThat(user.asked.stream().filter(intro -> intro.contains("Delete-Code")).toList()).isEmpty();
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).hasSize(152);
    }

    @Test
    void documentedTypesProposedWithoutATitleAreDecidedByTheirTypeIdAlone() {
        final Map<String, Object> untitled = kvType("Delete-Archive", "Delete", EventType.DOCUMENTATION, "archive");
        untitled.remove("title");
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.DOCUMENTATION, "purge"), untitled));
        final Answering user = new Answering((intro, options) -> options.getFirst());

        confirmAll(user, Map.of());

        // Laid out, searched for and kept by its TypeId, never failing for want of a title.
        assertThat(user.asked).anySatisfy(intro -> assertThat(intro).contains(
                "1 event type(s) the build's sample has no record of"));
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .contains("Delete-Archive");
    }

    @Test
    void theDocumentedStepIsLaidOutAPageAtATimeByTheManualsSections() {
        propose(sectioned());
        tool.setManuals((build, notes) -> twoChapters());
        final Answering user = new Answering((intro, options) -> options.getFirst());
        Map<String, Object> step = untilStatus(user, "documented_step", null);

        // The first chapter's 40 types alone: with the second's 20 they would pass a page.
        assertThat(step).containsEntry("page", "page 1 of 2 (Archive events)");
        assertThat(strings(step.get("documented"))).hasSize(40)
                .allSatisfy(line -> assertThat(line).startsWith("Create-Archive"));
        // An example of the next page's type is refused: each page aligned before the next is laid out.
        final Map<String, Object> early = new LinkedHashMap<>(confirm());
        early.put(DocumentedTypes.ALIGNMENT_ARG, Map.of("examples", List.of(Map.of("type_id", "Delete-Backup05",
                "text", kv("wipe05", "u9")))));
        assertThat(text(early, user.context())).contains("Delete-Backup05, which is not on the page 1 of 2");

        final Map<String, Object> aligned = new LinkedHashMap<>(confirm());
        aligned.put(DocumentedTypes.ALIGNMENT_ARG, Map.of("labels", List.of(Map.of("label", "Operator", "field",
                "user"))));
        step = call(aligned, user.context());

        // The next page laid out in the same call.
        assertThat(step).containsEntry("status", "documented_step")
                .containsEntry("page", "page 2 of 2 (Backup events)");
        assertThat(strings(step.get("documented"))).hasSize(20);
        final Map<String, Object> again = new LinkedHashMap<>(confirm());
        again.put(DocumentedTypes.ALIGNMENT_ARG, Map.of("labels", List.of(Map.of("label", "Operator", "field",
                "user"))));
        assertThat(call(again, user.context()).get("status")).isNotEqualTo("documented_step");
        final Map<String, Object> state = map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY));
        assertThat(strings(state.get(DocumentedTypes.ALIGNED))).hasSize(60);
        // A label given on each page is kept once.
        assertThat(list(state.get(DocumentedTypes.LABELS))).hasSize(1);
    }

    @Test
    void theKeepOrLeaveFormIsPagedByTheManualsSectionsTheSearchWaitingForTheLastPage() {
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(Map.of(5L, kv("archive00", "u1"))));
        propose(sectioned());
        tool.setManuals((build, notes) -> twoChapters());
        // The first chapter's types searched for, the second's kept as documented.
        final Answering user = new Answering((intro, options) -> intro.contains("page 2 of 2")
                ? options.get(1)
                : options.getFirst());

        final List<String> statuses = confirmAll(user, Map.of());

        assertThat(user.asked).filteredOn(intro -> intro.contains("the build's sample has no record of"))
                .extracting(intro -> intro.contains("page 1 of 2 (Archive events)"),
                        intro -> intro.contains("page 2 of 2 (Backup events)"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple(true, false),
                        org.assertj.core.groups.Tuple.tuple(false, true));
        // No search until the last page is decided.
        assertThat(statuses).containsSubsequence("documented_decided", "documented_searched");
        assertThat(statuses.subList(0, statuses.indexOf("documented_decided"))).doesNotContain(
                "documented_searched");
        final Map<String, Object> decisions = map(map(CatalogueEventTypesTool.confirming(notes())
                .get(DocumentedTypes.KEY)).get(DocumentedTypes.DECISIONS));
        assertThat(decisions).containsEntry("Create-Archive00", DocumentedTypes.FOUND)
                .containsEntry("Create-Archive39", DocumentedTypes.KEEP)
                .containsEntry("Delete-Backup00", DocumentedTypes.KEEP)
                .containsEntry("Delete-Backup19", DocumentedTypes.KEEP);
    }

    @Test
    void typesTheManualsSectionsDescribeDifferentlyArePutToTheUserInOneTable() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive"),
                kvType("Delete-Backup", "Delete", EventType.DOCUMENTATION, "wipe")));
        tool.setManuals((build, notes) -> differing());
        final Answering user = new Answering((intro, options) -> options.getFirst());
        user.picks.put("Create-Archive", "Section s2: Backup events");

        final List<String> statuses = confirmAll(user, Map.of());

        // The agent asked for its suggestion once, then one table and one form.
        assertThat(statuses).containsSubsequence("documented_step", "documented_conflicts");
        assertThat(user.shown).filteredOn(table -> table.contains("describe differently")).singleElement()
                .asString()
                .contains("| `Create-Archive` (archive) | s1: Archive events | Archive created: An archive was made. |")
                .contains("|  | s2: Backup events | Archive created: A records archive was written to cold storage. "
                          + "(labels: Operator) |");
        assertThat(user.asked).filteredOn(intro -> intro.contains("described differently")).hasSize(1);
        assertThat(SourceNotes.catalogue(notes()).eventType("Create-Archive").description())
                .isEqualTo("A records archive was written to cold storage.");
        assertThat(map(map(map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY))
                .get(DocumentedTypes.CONFLICTS)).get("Create-Archive"))).containsEntry("chosen", "s2");
        assertThat(String.valueOf(merged)).contains("Create-Archive's text: section s2's (Backup events), as the "
                                                    + "user chose");
    }

    @Test
    void theAgentsSuggestedTextIsTheFirstOptionAndAnAnswerInTheChatNamesASection() {
        propose(List.of(kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive")));
        tool.setManuals((build, notes) -> differing());
        final Answering user = new Answering((intro, options) -> options.getFirst());
        untilStatus(user, "documented_step", null);
        final Map<String, Object> step = untilStatus(user, "documented_conflicts", Map.of());
        assertThat(strings(step.get("conflicting"))).singleElement().asString()
                .startsWith("Create-Archive (archive): s1 'Archive created: An archive was made.'; s2 ");
        final Map<String, Object> suggest = new LinkedHashMap<>(confirm());
        suggest.put(DocumentedTypes.ALIGNMENT_ARG, Map.of("conflicts", List.of(Map.of("type_id", "Create-Archive",
                "suggested", "An archive was written to cold storage."))));

        final Map<String, Object> asked = call(suggest, BuildToolCalls.context());

        assertThat(asked).containsEntry("status", "needs_documented_choice")
                .containsEntry("question", DocumentedTypes.CONFLICTS_QUESTION);
        assertThat(String.valueOf(asked.get("hint"))).contains("| Suggested | An archive was written to cold "
                                                               + "storage. |");
        assertThat(text(withArg(DocumentedTypes.ARG, "Create-Archive=s9"), BuildToolCalls.context()))
                .contains("one of [first, s1, s2, suggested], not 's9'");
        assertThat(call(withArg(DocumentedTypes.ARG, "Create-Archive=S1"), BuildToolCalls.context()))
                .containsEntry("status", "documented_texts_chosen");
        assertThat(SourceNotes.catalogue(notes()).eventType("Create-Archive").description())
                .isEqualTo("An archive was made.");
    }

    // Calls confirm until the status, the alignment sent with each; the result with that status.
    private Map<String, Object> untilStatus(final Answering user,
                                            final String status,
                                            final Map<String, Object> alignment) {
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 20 && !status.equals(step.get("status")); round++) {
            final Map<String, Object> args = new LinkedHashMap<>(confirm());
            args.put("catch_all", Map.of("allow_unknown", "Kept as Unknown"));
            if (alignment != null) {
                args.put(DocumentedTypes.ALIGNMENT_ARG, alignment);
            }
            step = call(args, user.context());
        }
        assertThat(step).containsEntry("status", status);
        return step;
    }

    // The sampled types, then 40 documented in the manual's first chapter and 20 in its second, listed second
    // chapter first.
    private static List<Map<String, Object>> sectioned() {
        final List<Map<String, Object>> proposals = new ArrayList<>(List.of(
                kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge")));
        for (int n = 0; n < 20; n++) {
            proposals.add(kvType("Delete-Backup%02d".formatted(n), "Delete", EventType.DOCUMENTATION,
                    "wipe%02d".formatted(n)));
        }
        for (int n = 0; n < 40; n++) {
            proposals.add(kvType("Create-Archive%02d".formatted(n), "Create", EventType.DOCUMENTATION,
                    "archive%02d".formatted(n)));
        }
        return proposals;
    }

    // The manual of [#sectioned]: archives in its first chapter, backups in its second.
    private static DocumentedManual twoChapters() {
        final List<ExtractionEntry> entries = new ArrayList<>();
        for (int n = 0; n < 40; n++) {
            entries.add(new ExtractionEntry("s1", "archive%02d".formatted(n), "", "", null, null, null, false,
                    null));
        }
        for (int n = 0; n < 20; n++) {
            entries.add(new ExtractionEntry("s2", "wipe%02d".formatted(n), "", "", null, null, null, false, null));
        }
        return new DocumentedManual(chapters(), entries);
    }

    // A manual whose two chapters describe the archive differently, its backup alike.
    private static DocumentedManual differing() {
        return new DocumentedManual(chapters(), List.of(
                new ExtractionEntry("s1", "archive", "Archive created", "An archive was made.", null, null, null,
                        false, null),
                new ExtractionEntry("s2", "Archive", "Archive created",
                        "A records archive was written to cold storage.", null, List.of("Operator"), null, false,
                        null),
                new ExtractionEntry("s1", "wipe", "Backup wiped", "", null, null, null, false, null),
                new ExtractionEntry("s2", "WIPE", "backup wiped", "", null, null, null, false, null)));
    }

    private static List<ManualSection> chapters() {
        return List.of(new ManualSection("s1", List.of("Archive events"), 0, 10, 100, "", SectionKind.EVENT_REFERENCE),
                new ManualSection("s2", List.of("Backup events"), 10, 20, 100, "", SectionKind.EVENT_REFERENCE));
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(final Object value) {
        return (List<String>) value;
    }

    private List<Object> merged = new ArrayList<>();

    // Confirms until done: the documented step's alignment sent when asked; the statuses, in order.
    private List<String> confirmAll(final Answering user, final Map<String, Object> alignment) {
        final List<String> statuses = new ArrayList<>();
        boolean aligned = false;
        for (int round = 0; round < 60; round++) {
            final Map<String, Object> args = new LinkedHashMap<>(confirm());
            args.put("catch_all", Map.of("allow_unknown", "Kept as Unknown"));
            final String last = statuses.isEmpty()
                    ? ""
                    : statuses.getLast();
            if (!aligned && (statuses.contains("documented_step") || statuses.contains("documented_descriptions"))) {
                args.put(DocumentedTypes.ALIGNMENT_ARG, alignment);
                aligned = true;
            } else if ("documented_step".equals(last)) {
                // A later page of the documented step: nothing more aligned.
                args.put(DocumentedTypes.ALIGNMENT_ARG, Map.of());
            }
            final Map<String, Object> step = call(args, user.context());
            statuses.add(String.valueOf(step.get("status")));
            if (step.get(DocumentedTypes.MERGED) != null) {
                merged.add(step.get(DocumentedTypes.MERGED));
            }
            if ("confirmed".equals(step.get("status"))) {
                return statuses;
            }
        }
        throw new AssertionError("Never confirmed: " + statuses);
    }

    private static int firstIndex(final List<String> asked, final String part) {
        for (int n = 0; n < asked.size(); n++) {
            if (asked.get(n).contains(part)) {
                return n;
            }
        }
        return -1;
    }

    private void propose(final List<Map<String, Object>> proposals) {
        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "proposals", proposals), BuildToolCalls.context());
        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true);
        assertThat(proposed).doesNotContainKey("question");
        assertThat(proposed).doesNotContainKey("not_recorded");
    }

    private static Map<String, Object> confirm() {
        return Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "confirm", true);
    }

    private static Map<String, Object> withArg(final String name, final Object value) {
        final Map<String, Object> out = new LinkedHashMap<>(confirm());
        out.put(name, value);
        return out;
    }

    private static Map<String, Object> kvType(final String typeId,
                                              final String eventDetail,
                                              final String basis,
                                              final String action) {
        return proposal(typeId, eventDetail, basis, "action", action, "user");
    }

    private static Map<String, Object> jsonType(final String typeId,
                                                final String eventDetail,
                                                final String basis,
                                                final String code) {
        return proposal(typeId, eventDetail, basis, "code", code, "user");
    }

    private static Map<String, Object> proposal(final String typeId,
                                                final String eventDetail,
                                                final String basis,
                                                final String field,
                                                final String value,
                                                final String userField) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("op", "add");
        out.put("type_id", typeId);
        out.put("title", typeId.replace('-', ' '));
        out.put("description", "Test: " + typeId);
        out.put("event_detail", eventDetail);
        out.put("basis", basis);
        out.put("confidence", "high");
        out.put("placements", "Authenticate".equals(eventDetail)
                ? List.of(Map.of("path", "Action", "value", "Logon"), Map.of("path", "User/Id", "field", userField))
                : List.of(Map.of("path", "Object/Id", "field", userField)));
        out.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", field, "equals", value)), "names",
                List.of())));
        return out;
    }

    // Purge once, logins and logouts: the sample of the feed's newest stream.
    private static String sample() {
        return kv("login", "u1") + kv("logout", "u1") + kv("login", "u2") + kv("purge", "u0") + kv("logout", "u2");
    }

    private static String kv(final String action, final String user) {
        return "time=2026-12-01T10:00:00Z action=" + action + " user=" + user + "\n";
    }

    // A Windows event on one line: its subject in EventData, and for 4688 in a UserData element of its own namespace.
    private static String xml(final String eventId, final String user) {
        return "<Event xmlns=\"urn:win\"><System><EventID>" + eventId + "</EventID></System><EventData>"
               + "<Data Name=\"SubjectUserName\">" + user + "</Data><Data Name=\"SubjectDomainName\">CORP</Data>"
               + "</EventData>" + ("4688".equals(eventId)
                ? "<UserData><LogFileCleared xmlns=\"urn:log\"><SubjectUserName>" + user
                  + "</SubjectUserName></LogFileCleared></UserData>"
                : "") + "</Event>\n";
    }

    // A JSON line naming who acted and on whom, by a nested name each.
    private static String json(final String code, final String user) {
        return "{\"time\":\"2026-12-01T10:00:00Z\",\"code\":\"" + code + "\",\"actor\":{\"name\":\"" + user
               + "\",\"domain\":\"CORP\"},\"target\":{\"name\":\"srv1\"}}\n";
    }

    // A record with its message, or none for null.
    private static String kv(final String action, final String user, final String message) {
        return message == null
                ? kv(action, user)
                : "time=2026-12-01T10:00:00Z action=" + action + " user=" + user + " msg=\"" + message + "\"\n";
    }

    // The event types whose Description is the chosen text, fixed, in place of their records' message.
    private List<Object> fixedDescriptions() {
        final Object fixed = map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY))
                .get("fixed_descriptions");
        return fixed == null
                ? List.of()
                : new ArrayList<>((List<?>) fixed);
    }

    // The feed's newest stream holding these records.
    private void sampleIs(final String records) {
        Mockito.when(sampleStreamTexts.read(List.of(SAMPLE_STREAM))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", records), List.of()));
    }

    private static Map<String, Object> described(final Map<String, Object> proposal, final String description) {
        proposal.put("description", description);
        return proposal;
    }

    private Map<String, Object> notes() {
        return notesTool.notesOf(BUILD);
    }

    private Map<String, Object> call(final Map<String, Object> arguments, final ToolCallContext context) {
        final String text = text(arguments, context);
        assertThat(text).as("a JSON result").startsWith("{");
        return BuildToolCalls.json(text);
    }

    private String text(final Map<String, Object> arguments, final ToolCallContext context) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(arguments,
                false)), context).text();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(final Object value) {
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Object value) {
        return (Map<String, Object>) value;
    }

    private static EventSchema schema() {
        try (final InputStream in = TestCatalogueDocumentedTypes.class.getResourceAsStream(
                "event-logging-v4.1.0.xsd")) {
            return EventSchema.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }



    // --------------------------------------------------------------------------------


    // A user of Stroom AI's chat: each choice picked from its options, every other form accepted.
    private static final class Answering implements UserQuestions {

        private final BiFunction<String, List<String>, String> choose;
        private final List<String> asked = new ArrayList<>();
        private final List<String> shown = new ArrayList<>();
        // The option picked for a field by its title, before choose.
        private final Map<String, String> picks = new LinkedHashMap<>();

        private Answering(final BiFunction<String, List<String>, String> choose) {
            this.choose = choose;
        }

        private ToolCallContext context() {
            return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-3",
                            new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                    .userQuestions(this)
                    .build();
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public boolean canShow() {
            return true;
        }

        @Override
        public boolean show(final String toolName, final String callId, final String key, final String markdown) {
            shown.add(markdown);
            return true;
        }

        @Override
        @SuppressWarnings("unchecked")
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            asked.add(intro);
            final Map<String, Object> properties = (Map<String, Object>) form.getOrDefault("properties", Map.of());
            final Map<String, Object> answer = new LinkedHashMap<>();
            properties.forEach((name, field) -> {
                if (field instanceof final Map<?, ?> schema && schema.get("enum") instanceof final List<?> options) {
                    final String picked = picks.get(String.valueOf(schema.get("title")));
                    answer.put(name, picked != null
                            ? picked
                            : choose.apply(intro, options.stream().map(String::valueOf).toList()));
                }
            });
            answer.putIfAbsent("value", true);
            return new ElicitResult(ElicitResult.Action.ACCEPT, answer);
        }
    }
}
