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
import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// record_source_notes, and what `TestE2eSourceDocs` (stroom-app) expects of it.
class TestRecordSourceNotesTool {

    private static final String FIELDS = "[{\"field\": \"evt\", \"meaning\": \"Event id\"}, {\"field\": \"usr\", "
                                         + "\"meaning\": \"Account name\", \"event_logging_path\": "
                                         + "\"EventSource/User/Id\"}]";
    private final BuildWorld world = new BuildWorld();
    private final HeldSchemas heldSchemas = Mockito.mock(HeldSchemas.class);
    private final FakeBuildFacts facts = new FakeBuildFacts();
    private final BuildPlan plan = new BuildPlan(facts, world.guard(),
            new Consent(() -> Mockito.mock(AiAuditLog.class)), new BuildMemory());
    private final EventVersions eventVersions = new EventVersions(heldSchemas, new Consent(
            () -> Mockito.mock(AiAuditLog.class)), new BuildMemory(),
            world::guard, world::records, () -> Mockito.mock(EventsTargetInference.class));
    private final RecordSourceNotesTool tool = new RecordSourceNotesTool(world.guard(), world.documentAccess,
            new DocumentWrites(world.documentAccess), eventVersions, plan);

    @BeforeEach
    void setUp() {
        // The build's feed, which its shared docs are named for.
        facts.sources = List.of("ACME");
        Mockito.when(heldSchemas.eventVersions()).thenReturn(List.of("4.1.0", "3.5.2"));
        Mockito.when(heldSchemas.eventSchema("4.1.0")).thenReturn(schema());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPathTheSchemaDoesntHaveIsLeftOutAndSaysWhatIsAllowed() {
        // Seen: EventSource/Client/Device/IpAddress taken as given into the draft, and each wrong path then cost
        // schema lookups to put right.
        final Map<String, Object> noted = json(call("{\"build\": \"acme\", \"source\": \"Acme proxy\", "
                                                    + "\"fields\": [{\"field\": \"usr\", \"meaning\": \"Account\", "
                                                    + "\"event_logging_path\": \"EventSource/User/Id\"}, {\"field\": "
                                                    + "\"cip\", \"meaning\": \"Client address\", "
                                                    + "\"event_logging_path\": "
                                                    + "\"EventSource/Client/Device/IpAddress\"}]}"));

        assertThat((List<Map<String, Object>>) noted.get("path_problems")).singleElement().satisfies(problem -> {
            assertThat(problem).containsEntry("field", "cip")
                    .containsEntry("event_logging_path", "EventSource/Client/Device/IpAddress");
            assertThat((String) problem.get("problem")).contains("Allowed here");
        });
        assertThat((String) noted.get("hint")).startsWith("1 event_logging_path(s) aren't in the event-logging "
                                                          + "schema and were left out");
        final String text = world.body(String.valueOf(noted.get("uuid")));
        assertThat(text).contains("| usr | Account |  |  | EventSource/User/Id |")
                .doesNotContain("Device/IpAddress");
    }

    @Test
    void theFeedsPromotedNotesAreCarriedInBeforeTheBuildsFirstNotesAreRecorded() {
        // A later source type group's build adds to the feed's one notes doc, its source-wide notes shared.
        final CatalogueNotes catalogueNotes = Mockito.mock(CatalogueNotes.class);
        tool.setCatalogueNotes(() -> catalogueNotes);

        json(call("{\"build\": \"acme\", \"source\": \"Acme\", \"fields\": " + FIELDS + "}"));

        Mockito.verify(catalogueNotes).carryBesideFeeds("acme", plan.worksFrom("acme"));
    }

    @Test
    void theDocumentationAndTheNotesFromItAreKeptInTheBuild() {
        final Map<String, Object> noted = json(call("{\"build\": \"acme\", \"source\": \"Acme directory\", "
                                                    + "\"summary\": \"The directory audit log.\", \"fields\": "
                                                    + FIELDS + ", \"references\": "
                                                    + "[\"https://acme.example/audit\"], \"documents\": "
                                                    + "[{\"title\": \"audit log reference\", \"text\": \"| 4625 | "
                                                    + "An account failed to log on |\\n\", \"source\": "
                                                    + "\"audit.md\"}]}"));

        final List<?> kept = (List<?>) noted.get("documents_kept");
        assertThat(kept).hasSize(1);
        final Map<?, ?> reference = (Map<?, ?>) kept.getFirst();
        assertThat(reference.get("name")).isEqualTo("ACME - Reference - audit log reference");
        // The reference kept verbatim in Stroom, its tables as the vendor wrote them.
        assertThat(world.body(String.valueOf(reference.get("uuid")))).isEqualTo("# audit log reference\n\nSource: "
                                                                                 + "audit.md\n\n| 4625 | An account "
                                                                                 + "failed to log on |\n");
        assertThat(noted).containsEntry("type", "Documentation").containsEntry("name", "ACME - Source notes")
                .containsEntry("fields", 2).containsKey("next");
        assertThat(noted.get("hint")).isEqualTo("draft_translation_mapping with build= drafts from these notes. The "
                                                + "event types the documentation describes go through "
                                                + "catalogue_event_types (basis documentation): checked against the "
                                                + "records and confirmed by the user.");
        final String text = world.body(String.valueOf(noted.get("uuid")));
        assertThat(text).startsWith("# Acme directory source notes\n\nThe directory audit log.\n\n## Field dictionary")
                .contains("| usr | Account name |  |  | EventSource/User/Id | documentation |")
                .contains("## Sources\n\n- https://acme.example/audit\n- `ACME - Reference - audit log "
                          + "reference` (kept in Stroom)");
        final Map<String, Object> notes = SourceNotes.readNotes(text);
        assertThat(notes.get("source")).isEqualTo("Acme directory");
        // Each note as the tools write it: its defaults left out.
        assertThat(notes.get("fields")).isEqualTo(List.of(Map.of("field", "evt", "meaning", "Event id"),
                Map.of("field", "usr", "meaning", "Account name", "event_logging_path", "EventSource/User/Id")));
        // No catalogue until catalogue_event_types makes one.
        assertThat(SourceNotes.catalogue(notes)).isNull();
        assertThat(notes.get("documents")).isEqualTo(List.of("ACME - Reference - audit log reference"));
        assertThat(notes.get("references")).isEqualTo(List.of("https://acme.example/audit"));
    }

    @Test
    void notesRecordedAgainForASourceAreMergedIntoItsOneDoc() {
        // Seen in e2e: a long manual sent a part at a time; the second call made the notes doc again, which the
        // build refused (one doc per name).
        json(call("{\"build\": \"acme\", \"source\": \"Acme directory\", \"summary\": \"Summary.\", \"fields\": "
                  + FIELDS + ", \"documents\": [{\"title\": \"part 1\", \"text\": "
                  + "\"The manual.\"}]}"));
        final String first = world.created.toString();

        final Map<String, Object> again = json(call("{\"build\": \"acme\", \"source\": \"Acme directory\", "
                                                    + "\"summary\": \"Summary.\", \"fields\": [{\"field\": \"usr\", "
                                                    + "\"meaning\": \"The account\", \"event_logging_path\": "
                                                    + "\"EventSource/User/Id\"}], \"documents\": [{\"title\": "
                                                    + "\"part 2\", \"text\": \"More of the manual.\"}]}"));

        // The doc already there, written again: not a second one.
        assertThat(world.created.stream().filter(made -> made.startsWith("Documentation:")))
                .containsExactly("Documentation:ACME - Reference - part 1",
                        "Documentation:ACME - Source notes", "Documentation:ACME - Reference - part 2");
        assertThat(first).doesNotContain("part 2");
        final Map<String, Object> notes = SourceNotes.readNotes(world.body(String.valueOf(again.get("uuid"))));
        // usr given again: the new one.
        assertThat(((List<?>) notes.get("fields")).stream()
                .map(field -> String.valueOf(((Map<?, ?>) field).get("field"))))
                .containsExactly("evt", "usr");
        assertThat((List<?>) notes.get("fields")).anyMatch(field -> "The account".equals(((Map<?, ?>) field)
                .get("meaning")));
        assertThat(notes.get("documents")).isEqualTo(List.of("ACME - Reference - part 1",
                "ACME - Reference - part 2"));
        assertThat(again).containsEntry("fields", 2);
    }

    @Test
    void eventTypesGoThroughTheCatalogueNotTheNotes() {
        // stroom-ai/DESIGN.md, Event type catalogue: documented event types are proposed through
        // catalogue_event_types (basis documentation), checked against the records; the notes keep fields and
        // documents only.
        final ToolResult refused = call("{\"build\": \"fw\", \"source\": \"Firewall\", \"summary\": \"s\", "
                                        + "\"events\": [{\"event\": \"A\", \"description\": \"a\"}]}");

        assertThat(refused.text()).startsWith("Nothing recorded: record_source_notes keeps fields and documents "
                                              + "only.").contains("catalogue_event_types build=fw", "basis: "
                                                                                                   + "documentation");
        assertThat(world.created).isEmpty();
    }

    @Test
    void aDocumentAlreadyInStroomIsNamedWhereItIs() {
        final DocRef table = world.add(DocumentationDoc.TYPE, "status codes", world.folder("System/Docs").uuid,
                null).docRef();

        final Map<String, Object> noted = json(call("{\"build\": \"acme\", \"source\": \"Acme directory\", "
                                                    + "\"summary\": \"s\", \"documents\": [{\"title\": \"status "
                                                    + "codes\", \"uuid\": \"" + table.getUuid() + "\"}]}"));

        assertThat(noted.get("documents_kept")).isEqualTo(List.of(Map.of("uuid", table.getUuid(), "name",
                "status codes", "already_in_stroom", true)));
        assertThat(world.created).doesNotContain("Documentation:ACME - Reference - status codes");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                        + "\"t\", \"uuid\": \"nope\"}]}").text())
                .startsWith("No Documentation doc 'nope' in this Stroom.");
    }

    @Test
    void theAgentsOwnKnowledgeIsKeptAsSuchAndItsLeastSureNotesPutToTheUserFirst() {
        // Asked for by the user (work package E7): what the agent knows of a source, said as such, beside the user's
        // documentation; the notes it is least sure of reviewed first.
        final Map<String, Object> noted = json(call("{\"build\": \"acme\", \"source\": \"Acme directory\", "
                                                    + "\"summary\": \"The directory audit log.\", \"fields\": ["
                                                    + "{\"field\": \"evt\", \"meaning\": \"Event id\", "
                                                    + "\"basis\": \"agent_knowledge\", \"confidence\": \"high\"}, "
                                                    + "{\"field\": \"obj\", \"meaning\": \"An object\", "
                                                    + "\"basis\": \"agent_knowledge\", \"confidence\": \"low\"}, "
                                                    + "{\"field\": \"usr\", \"meaning\": \"Account\"}]}"));
        assertThat(noted.get("to_review")).isEqualTo(List.of("obj"));
        final String text = world.body(String.valueOf(noted.get("uuid")));
        assertThat(text).contains("| evt | Event id |  |  |  | agent knowledge (high) |")
                .contains("| obj | An object |  |  |  | agent knowledge (low) |")
                .contains("| usr | Account |  |  |  | documentation |");
        // The documentation's notes carry no basis: it is the default.
        assertThat(((List<?>) SourceNotes.readNotes(text).get("fields")).get(2))
                .isEqualTo(Map.of("field", "usr", "meaning", "Account"));
    }

    @Test
    void aNoteFromTheAgentsKnowledgeSaysHowSureItIs() {
        final String start = "{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"fields\": [{\"field\": "
                             + "\"x\", \"meaning\": \"m\", ";
        assertThat(call(start + "\"basis\": \"agent_knowledge\"}]}").text())
                .isEqualTo("fields[0]: a note from your own knowledge needs confidence 'high', 'medium' or 'low'");
        assertThat(call(start + "\"basis\": \"guess\"}]}").text())
                .isEqualTo("fields[0].basis is 'documentation' or 'agent_knowledge', not 'guess'");
        assertThat(world.created).isEmpty();
    }

    @Test
    void aFieldsColumnIsKeptForTheDraftToNameAPositionByIt() {
        // Decided by the user 2026-12-02: a positional Data Splitter's columns named from the documentation's list.
        final Map<String, Object> noted = json(call("{\"build\": \"acme\", \"source\": \"ERP\", "
                                                    + "\"summary\": \"s\", \"fields\": [{\"field\": \"user\", "
                                                    + "\"meaning\": \"User\", \"column\": 3}, {\"field\": "
                                                    + "\"host\", \"meaning\": \"Host\", \"column\": \"2\"}, "
                                                    + "{\"field\": \"msg\", \"meaning\": \"M\"}]}"));
        final Map<String, Object> notes = SourceNotes.readNotes(world.body(String.valueOf(noted.get("uuid"))));

        assertThat(SourceNotes.columnNames(notes)).isEqualTo(Map.of(3, "user", 2, "host"));
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"fields\": [{\"field\": "
                        + "\"x\", \"meaning\": \"m\", \"column\": 0}]}").text())
                .isEqualTo("fields[0].column is the field's column, a whole number from 1, not '0'");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"fields\": [{\"field\": "
                        + "\"x\", \"meaning\": \"m\", \"column\": \"third\"}]}").text())
                .isEqualTo("fields[0].column is the field's column, a whole number from 1, not 'third'");
    }

    @Test
    void whatCantBeKeptIsRefusedSayingWhy() {
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                        + "\"t\", \"text\": \"x\", \"uuid\": \"u\"}]}").text())
                .isEqualTo("documents[0]: give the document's text, or the uuid of the Documentation doc holding "
                           + "it, not both");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                        + "\"t\"}]}").text()).startsWith("documents[0]: give the document's text");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"fields\": [{\"field\": "
                        + "\"x\"}]}").text()).isEqualTo("fields[0].meaning is required");
        assertThat(call("{\"build\": \"acme\", \"summary\": \"s\"}").text()).isEqualTo("Give source");
        assertThat(world.created).isEmpty();
    }

    @Test
    void theNotesAndReferencesAreNamedForTheBuildsFeedNotTheSourceGiven() {
        // External test note 2 (2026-12-01): the notes were named '<source> source notes' from the free text given
        // (or the build's kebab-case name), not for the feed as the survey is.
        facts.sources = List.of("ACME-DOOR");

        final Map<String, Object> noted = json(call("{\"build\": \"onboard-acme-door\", \"source\": \"Acme door "
                                                    + "controller\", \"summary\": \"s\", \"documents\": [{\"title\": "
                                                    + "\"Event codes\", \"text\": \"x\"}]}"));

        assertThat(noted).containsEntry("name", "ACME-DOOR - Source notes");
        assertThat(world.created).filteredOn(made -> made.startsWith("Documentation:"))
                .containsExactly("Documentation:ACME-DOOR - Reference - Event codes",
                "Documentation:ACME-DOOR - Source notes");
        assertThat(tool.notesDoc("onboard-acme-door").getName()).isEqualTo("ACME-DOOR - Source notes");
    }

    @Test
    void aBuildWithNoFeedYetIsRefusedAndNothingIsMade() {
        // Decided by the user 2026-12-06 (Haiku eval case 20: notes recorded before create_feed were named the bare
        // 'Source notes', and its reference documents 'Reference - <title>'): the notes and kept documents are named
        // for the build's feed, so the feed comes first.
        facts.sources = List.of();

        final ToolResult refused = call("{\"build\": \"acme\", \"source\": \"Acme\", \"summary\": \"s\", "
                                        + "\"fields\": " + FIELDS + ", \"documents\": [{\"title\": \"Event "
                                        + "codes\", \"text\": \"x\"}]}");

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("Nothing recorded: build acme has no feed yet")
                .contains("create_feed build=acme", "start_build build=acme feeds=[<feed>]");
        assertThat(world.created).isEmpty();
    }

    @Test
    void notesMadeBeforeTheBuildHadAFeedAreStillFoundWithoutALeadingSpaceOrDash() {
        // Probe 2026-12-01: a blank source gave ' source notes'. Builds from before 2026-12-06 may hold the bare
        // 'Source notes'; the catalogue's writes still find it.
        assertThat(RecordSourceNotesTool.notesName(Map.of(), "")).isEqualTo("Source notes");
        final Map<String, WriteGuard.BuildDoc> contents = new LinkedHashMap<>();
        contents.put(DocumentationDoc.TYPE + "\nSource notes", new WriteGuard.BuildDoc(DocumentationDoc.TYPE,
                "uuid-notes", "Source notes", List.of(), "", null));

        assertThat(RecordSourceNotesTool.notesName(contents, "ACME")).isEqualTo("Source notes");
    }

    @Test
    void aReferenceDocWhoseTitleEndsAsTheNotesDoIsNotTheNotesDoc() {
        // Probe 2026-12-01: a kept vendor document titled '... source notes' was taken for the build's notes, which
        // would then have been written over it.
        final String reference = FeedDocNames.reference("ACME", "Vendor - Source notes");
        final Map<String, WriteGuard.BuildDoc> contents = new LinkedHashMap<>();
        contents.put(DocumentationDoc.TYPE + "\n" + reference, new WriteGuard.BuildDoc(DocumentationDoc.TYPE,
                "uuid-reference", reference, List.of(), "", null));

        assertThat(RecordSourceNotesTool.notesName(contents, "ACME")).isEqualTo("ACME - Source notes");
    }

    @Test
    void itIsAWriteThatStaysInItsBuild() {
        assertThat(tool.isReadOnly()).isFalse();
        assertThat(tool.confirmsItself()).isFalse();
        assertThat(tool.changesOnlyItsBuild()).isTrue();
        assertThat(tool.category().name()).isEqualTo("CONTENT");
    }

    private ToolResult call(final String arguments) {
        return ShownFirst.execute(tool, BuildToolCalls.call(RecordSourceNotesTool.NAME, arguments),
                BuildToolCalls.context());
    }

    private static Map<String, Object> json(final ToolResult result) {
        assertThat(result.isError()).as(result.text()).isFalse();
        return BuildToolCalls.json(result.text());
    }

    private static EventSchema schema() {
        try (final InputStream in = TestRecordSourceNotesTool.class.getResourceAsStream("event-logging-v4.1.0.xsd")) {
            return EventSchema.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
