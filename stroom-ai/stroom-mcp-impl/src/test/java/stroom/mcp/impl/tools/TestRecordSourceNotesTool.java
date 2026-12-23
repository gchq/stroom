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
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspaceException;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.docref.DocRef;
import stroom.docstore.api.DocFinder;
import stroom.documentation.shared.DocumentationDoc;
import stroom.util.concurrent.ThreadUtil;
import stroom.util.json.JsonUtil;
import stroom.util.shared.NullSafe;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// record_source_notes, and what `TestE2eSourceDocs` (stroom-app) expects of it.
class TestRecordSourceNotesTool {

    private static final String FIELDS = "[{\"field\": \"evt\", \"meaning\": \"Event id\"}, {\"field\": \"usr\", "
                                         + "\"meaning\": \"Account name\", \"event_logging_path\": "
                                         + "\"EventSource/User/Id\"}]";
    // The description's cap: its length with the manual-by-uuid sentence, and a little room.
    private static final int MAX_DESCRIPTION_CHARS = 1_375;
    @TempDir
    Path tempDir;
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
    void theDescriptionSaysAManualInStroomGoesInByItsUuidAndStaysShort() {
        // Over /mcp an agent read a long manual itself and kept condensed notes, or asked the user to attach it, so
        // Stroom never held it whole and its sections were never read. One sentence says a manual already in Stroom
        // goes in by its uuid; the description stays within its cap (every tool's description is paid on every
        // call).
        final String description = tool.definition().description();

        assertThat(description).contains("A manual already in Stroom goes in by its uuid (documents=[{uuid}]): "
                                         + "Stroom reads it whole and gives you its sections, so never read or "
                                         + "condense it yourself.")
                .contains("Only short text the user has to hand goes as text, in numbered parts if long.")
                .doesNotContain("on the user's disk");
        assertThat(description.length())
                .as("record_source_notes' description length")
                .isLessThanOrEqualTo(MAX_DESCRIPTION_CHARS);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPathTheSchemaDoesntHaveIsLeftOutAndSaysWhatIsAllowed() {
        // Otherwise EventSource/Client/Device/IpAddress is taken as given into the draft, and each wrong path then
        // costs schema lookups to put right.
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
        assertThat(noted.get("hint")).isEqualTo("Stroom holds each manual: read one marked read=whole once, whole "
                                                + "(read_document uuid=), and never send its text again. "
                                                + "draft_translation_mapping with build= drafts from these notes. The "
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
        // A long manual sent a part at a time: the second call must not make the notes doc again, which the build
        // refuses (one doc per name).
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
        // What the agent knows of a source, said as such, beside the user's documentation; the notes it is least sure
        // of reviewed first.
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
        // A positional Data Splitter's columns named from the documentation's list.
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
                .isEqualTo("documents[0]: give one of the document's path (a file in this session's workspace, "
                           + "e.g. an attachment), its text, or the uuid of the Documentation doc holding it");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                        + "\"t\"}]}").text()).startsWith("documents[0]: give one of the document's path");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                        + "\"t\", \"text\": \"x\", \"part\": 1}]}").text())
                .startsWith("documents[0]: give part and parts together");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                        + "\"t\", \"text\": \"x\", \"part\": 4, \"parts\": 3}]}").text())
                .isEqualTo("documents[0].part is from 1 to parts (3), not 4");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                        + "\"t\", \"uuid\": \"u\", \"part\": 1, \"parts\": 2}]}").text())
                .isEqualTo("documents[0]: part and parts go with text, the part's own text");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                        + "\"t\", \"text\": \"x\", \"part\": \"one\", \"parts\": 2}]}").text())
                .isEqualTo("documents[0].part is a whole number, not 'one'");
        assertThat(call("{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"fields\": [{\"field\": "
                        + "\"x\"}]}").text()).isEqualTo("fields[0].meaning is required");
        assertThat(call("{\"build\": \"acme\", \"summary\": \"s\"}").text()).isEqualTo("Give source");
        assertThat(world.created).isEmpty();
    }

    @Test
    void theNotesAndReferencesAreNamedForTheBuildsFeedNotTheSourceGiven() {
        // The notes are named for the feed as the survey is, not '<source> source notes' from the free text given (or
        // the build's kebab-case name).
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
        // The notes and kept documents are named for the build's feed, so the feed comes first (notes recorded before
        // create_feed would be named the bare 'Source notes', and its reference documents 'Reference - <title>').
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
        // A blank source would give ' source notes'. Builds that recorded notes before they had a feed may hold the
        // bare 'Source notes'; the catalogue's writes still find it.
        assertThat(RecordSourceNotesTool.notesName(Map.of(), "")).isEqualTo("Source notes");
        final Map<String, WriteGuard.BuildDoc> contents = new LinkedHashMap<>();
        contents.put(DocumentationDoc.TYPE + "\nSource notes", new WriteGuard.BuildDoc(DocumentationDoc.TYPE,
                "uuid-notes", "Source notes", List.of(), "", null));

        assertThat(RecordSourceNotesTool.notesName(contents, "ACME")).isEqualTo("Source notes");
    }

    @Test
    void aReferenceDocWhoseTitleEndsAsTheNotesDoIsNotTheNotesDoc() {
        // A kept vendor document titled '... source notes' must not be taken for the build's notes, which would then be
        // written over it.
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

    @Test
    @SuppressWarnings("unchecked")
    void anAttachedManualIsReadByItsPathAndKeptVerbatimWithoutTheModelSendingIt() throws IOException {
        final String manual = "## 1. Events\n\n| Event | Meaning |\n| --- | --- |\n| 4625 | Failed logon |\n";
        final ChatWorkspace chats = workspaceHolding("/attachments/12.md", manual);

        final Map<String, Object> noted = json(call("{\"build\": \"acme\", \"source\": \"Acme\", \"summary\": "
                                                    + "\"s\", \"documents\": [{\"title\": \"Event reference\", "
                                                    + "\"path\": \"/attachments/12.md\"}]}", chats));

        final Map<String, Object> kept = (Map<String, Object>) ((List<?>) noted.get("documents_kept")).getFirst();
        assertThat(world.body(String.valueOf(kept.get("uuid")))).isEqualTo("# Event reference\n\n" + manual);
        // Short enough for the model to read whole, once.
        assertThat((List<?>) noted.get("manuals")).singleElement().isEqualTo(Map.of("name",
                "ACME - Reference - Event reference", "uuid", kept.get("uuid"), "chars", manual.length(), "read",
                "whole"));
        assertThat((String) noted.get("hint")).startsWith("Stroom holds each manual: read one marked read=whole "
                                                         + "once");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aManualThatIsntTextOrIsntInTheWorkspaceIsRefused() throws IOException {
        final ChatWorkspace chats = workspaceHolding("/attachments/3.md", "%PDF-1.7 binary");
        final String start = "{\"build\": \"acme\", \"source\": \"A\", \"summary\": \"s\", \"documents\": [{\"title\": "
                             + "\"t\", \"path\": ";

        assertThat(call(start + "\"/attachments/3.md\"}]}", chats).text()).isEqualTo("documents[0].path "
                + "'/attachments/3.md' isn't text: a manual is kept as text or Markdown only. Ask the user to convert "
                + "it (a PDF to text or Markdown) and attach that.");
        assertThat(call(start + "\"/memories/a.md\"}]}", chats).text()).startsWith("documents[0].path is a file "
                                                                                    + "in /attachments/");
        assertThat(call(start + "\"/attachments/4.md\"}]}", chats).text()).startsWith("documents[0].path "
                                                                                       + "'/attachments/4.md' can't "
                                                                                       + "be read");
        assertThat(call(start + "\"/attachments/3.md\"}]}").text()).startsWith("documents[0].path is a file in "
                                                                               + "this session's workspace, which "
                                                                               + "it has none of");
        assertThat(world.created).filteredOn(made -> made.contains("Reference")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aManualSentInNumberedPartsIsKeptOnceWholeEachPartSentOnce() {
        final Map<String, Object> second = json(call(part(2, "second half\n")));

        assertThat((List<?>) second.get("documents_kept")).singleElement().satisfies(doc -> assertThat(
                (Map<String, Object>) doc)
                .containsEntry("parts", 2).containsEntry("missing_parts", List.of(1)));
        assertThat(second).doesNotContainKey("manuals");
        assertThat((String) second.get("hint")).startsWith("Send the missing parts [1] of 'ACME - Reference - "
                                                          + "Manual', each once");

        final Map<String, Object> first = json(call(part(1, "first half,\n")));
        final Map<String, Object> kept = (Map<String, Object>) ((List<?>) first.get("documents_kept")).getFirst();
        // Its parts in their order, verbatim, in one doc.
        assertThat(world.body(String.valueOf(kept.get("uuid")))).isEqualTo("# Manual\n\nfirst half,\nsecond half\n");
        assertThat(kept).doesNotContainKey("missing_parts");
        assertThat((List<?>) first.get("manuals")).singleElement().satisfies(manual -> assertThat(
                (Map<String, Object>) manual)
                .containsEntry("chars", 24).containsEntry("read", "whole"));
        assertThat(world.created).filteredOn(made -> made.contains("Reference")).containsExactly(
                "Documentation:ACME - Reference - Manual");

        // A part sent again changes nothing; one of another count is refused.
        final Map<String, Object> again = json(call(part(2, "second half\n")));
        assertThat((Map<String, Object>) ((List<?>) again.get("documents_kept")).getFirst())
                .containsEntry("already_kept",
                true);
        assertThat(world.body(String.valueOf(kept.get("uuid")))).isEqualTo("# Manual\n\nfirst half,\nsecond half\n");
        assertThat(call(part(1, "x").replace("\"parts\": 2", "\"parts\": 3")).text())
                .startsWith("documents[0]: this document was begun in 2 parts, not 3");
        final Map<String, Object> notes = SourceNotes.readNotes(world.body(String.valueOf(first.get("uuid"))));
        assertThat((Map<String, Object>) notes.get(KeptManuals.DOCUMENT_PARTS))
                .containsOnlyKeys("ACME - Reference - Manual");
    }

    @Test
    @SuppressWarnings("unchecked")
    void twoPartsSentAtOnceAreBothKept() throws InterruptedException {
        // Clients send tool calls in parallel: each part's call read the notes before the other's wrote them.
        world.beforeSave = () -> ThreadUtil.sleepIgnoringInterrupts(50);
        final CountDownLatch start = new CountDownLatch(1);
        final List<ToolResult> results = Collections.synchronizedList(new ArrayList<>());
        final List<Thread> threads = List.of(1, 2).stream()
                .map(part -> Thread.ofPlatform().start(() -> {
                    try {
                        start.await();
                        results.add(call(part(part, part == 1
                                ? "first half,\n"
                                : "second half\n")));
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }))
                .toList();
        start.countDown();
        for (final Thread thread : threads) {
            thread.join(10_000);
        }

        assertThat(results).hasSize(2).allSatisfy(result -> assertThat(result.isError()).as(result.text()).isFalse());
        final Map<String, Object> kept = (Map<String, Object>) ((List<?>) json(results.getLast())
                .get("documents_kept")).getFirst();
        assertThat(world.body(String.valueOf(kept.get("uuid")))).isEqualTo("# Manual\n\nfirst half,\nsecond half\n");
        assertThat(world.created).filteredOn(made -> made.contains("Reference")).containsExactly(
                "Documentation:ACME - Reference - Manual");
    }

    @Test
    void aCatalogueWrittenWhileNotesAreRecordedLosesNeither() throws InterruptedException {
        // catalogue_event_types writes the same notes doc through CatalogueNotes: each read the notes before the
        // other wrote them.
        json(call("{\"build\": \"acme\", \"source\": \"Acme\", \"fields\": " + FIELDS + "}"));
        final CatalogueNotes catalogueNotes = new CatalogueNotes(world.guard(), world.documentAccess,
                new DocumentWrites(world.documentAccess), new FeedNames(() -> Mockito.mock(DocFinder.class),
                world.documentAccess));
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", "Authenticate-Logon");
        type.put("event_detail", "Authenticate");
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "evt", "equals", "1")))));
        type.put("basis", "agent_knowledge");
        type.put("status", "proposed");
        final Catalogue catalogue = Catalogue.fromJson(Map.of("event_types", List.of(type)));
        world.beforeSave = () -> ThreadUtil.sleepIgnoringInterrupts(50);
        final CountDownLatch start = new CountDownLatch(1);
        final List<String> failed = Collections.synchronizedList(new ArrayList<>());
        final Thread recording = Thread.ofPlatform().start(() -> awaiting(start, failed, () -> {
            final ToolResult result = call("{\"build\": \"acme\", \"source\": \"Acme\", \"fields\": "
                                           + "[{\"field\": \"host\", \"meaning\": \"The host\"}]}");
            if (result.isError()) {
                failed.add(result.text());
            }
        }));
        final Thread cataloguing = Thread.ofPlatform().start(() -> awaiting(start, failed,
                () -> catalogueNotes.write(null, "acme", "ACME", catalogue)));
        start.countDown();
        recording.join(10_000);
        cataloguing.join(10_000);

        assertThat(failed).isEmpty();
        final Map<String, Object> notes = tool.notesOf("acme");
        assertThat(String.valueOf(notes.get("fields"))).contains("host", "usr");
        assertThat(SourceNotes.catalogue(notes).eventTypes()).extracting(EventType::typeId)
                .containsExactly("Authenticate-Logon");
    }

    @Test
    void notesSavedOnAnotherNodeBetweenTheReadAndTheSaveAreKept() {
        json(call("{\"build\": \"acme\", \"source\": \"Acme\", \"fields\": " + FIELDS + "}"));
        final BuildWorld.Node folder = world.folder("System/Uploads");
        world.add(DocumentationDoc.TYPE, "Uploaded guide", folder.uuid, "uploaded");
        world.docs.put("uploaded", DocumentationDoc.builder().uuid("uploaded").name("Uploaded guide").version("v0")
                .data("A short guide.\n").build());
        // Another node records a field after this call read the notes (while it reads the uploaded guide) and
        // before it saves them: this save is refused as stale, and the change made again on what that node saved.
        final AtomicInteger otherNode = new AtomicInteger();
        world.afterRead = uuid -> {
            if ("uploaded".equals(uuid) && otherNode.getAndIncrement() == 0) {
                final DocumentationDoc notes = notesDoc();
                final Map<String, Object> changed = new LinkedHashMap<>(SourceNotes.readNotes(notes.getData()));
                final List<Object> fields = new ArrayList<>((List<?>) changed.get("fields"));
                fields.add(Map.of("field", "dst", "meaning", "Destination"));
                changed.put("fields", fields);
                world.docs.put(notes.getUuid(), notes.copy()
                        .data(CatalogueNotes.withBlock(notes.getData(), SourceNotes.block(changed)))
                        .version("other-node")
                        .build());
            }
        };

        final ToolResult result = call("{\"build\": \"acme\", \"source\": \"Acme\", \"fields\": "
                                       + "[{\"field\": \"host\", \"meaning\": \"The host\"}], \"documents\": "
                                       + "[{\"title\": \"Uploaded guide\", \"uuid\": \"uploaded\"}]}");

        assertThat(result.isError()).as(result.text()).isFalse();
        assertThat(String.valueOf(tool.notesOf("acme").get("fields"))).contains("usr", "dst", "host");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPartReplacedWithOtherTextTakesItsPlace() {
        json(call(part(1, "one\n")));
        json(call(part(2, "two\n")));

        final Map<String, Object> changed = json(call(part(1, "ONE, again\n")));

        final Map<String, Object> kept = (Map<String, Object>) ((List<?>) changed.get("documents_kept")).getFirst();
        assertThat(world.body(String.valueOf(kept.get("uuid")))).isEqualTo("# Manual\n\nONE, again\ntwo\n");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aManualTooLongToReadWholeIsOutlinedAndItsOutlineSaved() throws IOException {
        final String manual = "# Guide\n\n## 1. Fields\n\n| Label | What it holds |\n| --- | --- |\n| User | Who |\n\n"
                              + "## 2. Events\n\n### 2.1 Logon (USER_LOGON)\n\n" + "Words. ".repeat(40) + "\n\n"
                              + "## 3. Installing\n\nRun the installer.\n\n## Appendix A. Glossary\n\nTerms.\n";
        final ChatWorkspace chats = workspaceHolding("/attachments/7.md", manual);

        // A 2,000-token window: a 1,000-token budget, 4% of it 40 tokens, 160 characters.
        final Map<String, Object> noted = json(call("{\"build\": \"acme\", \"source\": \"Acme\", \"summary\": "
                                                    + "\"s\", \"context_tokens\": 2000, \"documents\": [{\"title\": "
                                                    + "\"Guide\", \"path\": \"/attachments/7.md\"}]}", chats));

        final Map<String, Object> read = (Map<String, Object>) ((List<?>) noted.get("manuals")).getFirst();
        assertThat(read).containsEntry("read", "by section").containsEntry("threshold_chars", 160);
        final Map<String, Object> outline = (Map<String, Object>) read.get("outline");
        assertThat(outline.get("field_reference")).isEqualTo(List.of("s2 Guide > 1. Fields (lines 3-8, 69 chars)"));
        // The event sections a section at a time, or by jq on the saved outline: never listed.
        assertThat(outline).doesNotContainKey("event_reference");
        // Only the chapters with something to read: not installing.
        assertThat(String.valueOf(outline.get("chapters"))).contains("1. Fields", "2. Events", "Glossary")
                .doesNotContain("Installing");
        assertThat((List<?>) outline.get("glossary")).hasSize(1);
        assertThat(outline.get("saved")).isEqualTo("/outputs/record_source_notes/acme-reference-guide-outline.json");
        assertThat((String) read.get("how")).contains("your context window of 2000 tokens",
                "never read it whole or send it back", "catalogue_event_types section=<id>",
                "select(.kind==\"event_reference\")");
        Mockito.verify(chats).write(eq(1), eq(WorkspacePath.parse(
                "/outputs/record_source_notes/acme-reference-guide-outline.json")), anyString(), anyString());
    }

    private ToolResult call(final String arguments, final ChatWorkspace chats) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.RECORD_SOURCE_NOTES.id(), arguments),
                ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                                new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                        .userQuestions(UserQuestions.NONE)
                        .workspace(new SessionWorkspace(chats, 1))
                        .build());
    }

    private ChatWorkspace workspaceHolding(final String path, final String text) throws IOException {
        final Path file = Files.createTempFile(tempDir, "manual", ".md");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        final ChatWorkspace chats = Mockito.mock(ChatWorkspace.class);
        Mockito.when(chats.size(eq(1), any())).thenThrow(new WorkspaceException("No such file"));
        Mockito.when(chats.localFile(eq(1), any())).thenThrow(new WorkspaceException("No such file"));
        Mockito.doReturn(Files.size(file)).when(chats).size(1, WorkspacePath.parse(path));
        Mockito.doReturn(file).when(chats).localFile(1, WorkspacePath.parse(path));
        return chats;
    }

    // Runs once the start is given, any failure kept.
    private static void awaiting(final CountDownLatch start, final List<String> failed, final Runnable work) {
        try {
            start.await();
            work.run();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (final RuntimeException e) {
            failed.add(String.valueOf(e));
        }
    }

    private static String part(final int part, final String text) {
        return "{\"build\": \"acme\", \"source\": \"Acme\", \"summary\": \"s\", \"documents\": [{\"title\": "
               + "\"Manual\", \"part\": " + part + ", \"parts\": 2, \"text\": " + JsonUtil.writeValueAsString(text)
               + "}]}";
    }

    private DocumentationDoc notesDoc() {
        return world.docs.values().stream()
                .filter(DocumentationDoc.class::isInstance)
                .map(DocumentationDoc.class::cast)
                .filter(doc -> NullSafe.string(doc.getData()).contains("stroom-mcp source notes"))
                .findFirst()
                .orElseThrow();
    }

    private ToolResult call(final String arguments) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.RECORD_SOURCE_NOTES.id(), arguments),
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
