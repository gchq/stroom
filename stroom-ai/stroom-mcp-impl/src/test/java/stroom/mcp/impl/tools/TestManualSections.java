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
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.documentation.shared.DocumentationDoc;
import stroom.mcp.impl.tools.manual.DocumentedManual;
import stroom.mcp.impl.tools.manual.ExamplePointer;
import stroom.mcp.impl.tools.manual.ManualOutline;
import stroom.mcp.impl.tools.manual.ManualSection;
import stroom.util.json.JsonUtil;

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
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/// A long manual read a section at a time through catalogue_event_types: the pick of its chapters, each section's
/// text with the recorded fields above it, and the sections done kept in the source notes.
class TestManualSections {

    private static final String BUILD = "acme";
    private static final long SAMPLE_STREAM = 7L;
    private static final String ONE_TYPE_PER_MESSAGE = "Nothing recorded: one event type per documented message, each "
                                                       + "sent with its own section. ";
    private static final String MANUAL = """
            # Acme guide

            ## 1. Fields

            | Field | Meaning |
            | --- | --- |
            | action | What was done |
            | user | Who did it |

            ## 2. Sessions

            | Event | Description |
            | --- | --- |
            | login | A user logged on |
            | logout | A user logged off |

            ## 3. Records

            | Event | Description |
            | --- | --- |
            | purge | Records were purged |

            ## 4. Troubleshooting

            Restart it.
            """;

    // A message catalogue: a listing of its messages, then a long text for each, and one long text of a message the
    // listing doesn't have.
    private static final String LONG_TEXTS = """
            # Acme guide

            ## 1. Fields

            | Field | Meaning |
            | --- | --- |
            | action | What was done |
            | user | Who did it |

            ## 2. Messages

            | Message | Text |
            | --- | --- |
            | QA01 | Vendor created |
            | QA02 | Vendor changed |

            ## 3. Long texts

            ### 3.1 QA01: Vendor created

            Diagnosis: none.

            ### 3.2 QA02: Vendor changed

            Diagnosis: none.

            ### 3.3 QA03: Vendor deleted

            Diagnosis: none.
            """;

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
    private final CatalogueEventTypesTool tool = new CatalogueEventTypesTool(notesTool, sampleStreamTexts, consent,
            plan, builds, world::records, () -> 1_800_000_000_000L);
    private final ManualOutline outline = ManualOutline.of(MANUAL.strip() + "\n");

    @BeforeEach
    void setUp() {
        Mockito.when(heldSchemas.eventVersions()).thenReturn(List.of("4.1.0"));
        Mockito.when(heldSchemas.eventSchema("4.1.0")).thenReturn(schema());
        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("feed", "ACME")));
        Mockito.when(sampleStreamTexts.read(List.of(SAMPLE_STREAM))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", kv("login", "u1") + kv("logout", "u1") + kv("purge", "u2")), List.of()));
        facts.docs.add(FakeBuildFacts.doc("Feed", "f", "ACME"));
        // A 2,000-token window: past 160 characters a manual is read by section.
        final Map<String, Object> kept = BuildToolCalls.json(ShownFirst.execute(notesTool, BuildToolCalls.call(
                ToolName.RECORD_SOURCE_NOTES.id(), JsonUtil.writeValueAsString(Map.of("build", BUILD, "source",
                        BUILD, "summary", "Times are UTC.", "context_tokens", 2000, "fields", List.of(Map.of(
                                "field", "user", "meaning", "Who did it")), "documents", List.of(Map.of("title",
                                "Guide", "text", MANUAL))), false)), BuildToolCalls.context()).text());
        assertThat(String.valueOf(kept.get("manuals"))).contains("by section");
    }

    @Test
    void aFieldSectionIsReadWithTheRecordedFieldsAboveItAndNoPick() {
        final Map<String, Object> read = call(Map.of("build", BUILD, "section", id("1. Fields")),
                BuildToolCalls.context());

        assertThat(read).containsEntry("manual", "ACME - Reference - Guide")
                .containsEntry("recorded_fields", "Times are UTC.\nuser: Who did it");
        assertThat((String) read.get("text")).startsWith("## 1. Fields").contains("| user | Who did it |");
        assertThat(map(read.get("section"))).containsEntry("kind", "field_reference");
        assertThat((String) read.get("hint")).startsWith("Record its fields and conventions");
        assertThat(map(read.get(ManualSections.PROGRESS))).containsEntry("event_sections", 2);
    }

    @Test
    void theFirstEventSectionAsksThePickAndEachSectionDoneNamesTheNext() {
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("picked", List.of(id("2. Sessions")
                                                                                          + " 2. Sessions"), "text",
                ""));

        final Map<String, Object> read = call(Map.of("build", BUILD, "section", id("2. Sessions")), user.context());

        assertThat(user.shown()).singleElement().asString().startsWith("Which chapters of 'ACME - Reference - Guide'");
        assertThat((String) read.get("text")).contains("| login | A user logged on |");
        assertThat(map(read.get(ManualSections.PROGRESS)))
                .containsEntry("done", "sections done 0 of 1 event-reference sections picked")
                .containsEntry("next", id("2. Sessions") + " Acme guide > 2. Sessions (" + section("2. Sessions")
                        .chars() + " chars)");

        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "section", id("2. Sessions"), "proposals", List.of(logon())), user.context());

        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true);
        assertThat(map(proposed.get(ManualSections.PROGRESS)))
                .containsEntry("done", "sections done 1 of 1 event-reference sections picked")
                .doesNotContainKey("next");
        // The chapter left out: its types aren't kept.
        assertThat(ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(Map.of("build", BUILD, "section", id("3. Records")), false)),
                user.context()).text()).startsWith(id("3. Records") + " (Acme guide > 3. Records) is in a part of "
                                                   + "'ACME - Reference - Guide' the user left out");
        // The documented step finds the type's section by its value.
        final DocumentedManual manual = new ManualSections(notesTool, consent).manual(BUILD, notesTool.notesOf(
                BUILD));
        assertThat(manual.sections()).hasSize(outline.sections().size());
        assertThat(manual.entries()).singleElement().satisfies(entry -> assertThat(entry.section())
                .isEqualTo(id("2. Sessions")));
    }

    @Test
    void withoutFormsThePickIsAskedInTheChatAndASectionWithNoTypesIsDoneEmpty() {
        final Map<String, Object> asked = call(Map.of("build", BUILD, "section", id("2. Sessions")),
                BuildToolCalls.context());

        assertThat(asked).containsEntry("status", "needs_choice");
        assertThat(asked.get("chapters")).isEqualTo(List.of(id("2. Sessions") + " 2. Sessions: 1 event sections",
                id("3. Records") + " 3. Records: 1 event sections"));

        final Map<String, Object> read = call(Map.of("build", BUILD, "section", id("2. Sessions"), "sections",
                List.of("all")), BuildToolCalls.context());
        assertThat(map(read.get(ManualSections.PROGRESS)))
                .containsEntry("done", "sections done 0 of 2 event-reference sections picked");

        final Map<String, Object> done = call(Map.of("build", BUILD, "section", id("2. Sessions"), "proposals",
                List.of()), BuildToolCalls.context());
        assertThat(map(done.get(ManualSections.PROGRESS)))
                .containsEntry("done", "sections done 1 of 2 event-reference sections picked")
                .containsEntry("next", id("3. Records") + " Acme guide > 3. Records (" + section("3. Records")
                        .chars() + " chars)");
        // Kept in the notes: a later session carries on from the next section.
        assertThat(map(call(Map.of("build", BUILD, "section", id("3. Records")), BuildToolCalls.context())
                .get(ManualSections.PROGRESS))).containsEntry("done",
                "sections done 1 of 2 event-reference sections picked");
    }

    @Test
    void inTheChatASideCallExtractsAnEventSectionsTypesInPlaceOfItsTextAndItsFlagsReachTheDocumentedStep() {
        final List<ModelSideCalls.Question> asked = new ArrayList<>();
        final ModelSideCalls model = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "the side-call model (manual-sections)";
            }

            @Override
            public Answer ask(final Question question) {
                asked.add(question);
                return new Answer("{\"types\": [{\"value\": \"login\", \"title\": \"Logon\", \"field\": "
                                  + "\"user\", \"documentation_error\": \"listed twice\"}, {\"value\": "
                                  + "\"logout\", \"title\": \"Logoff\"}]}", 0, 0);
            }
        };
        final ToolCallContext chat = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "chat-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .sideCalls(model)
                .build();

        final Map<String, Object> read = call(Map.of("build", BUILD, "section", id("2. Sessions"), "sections",
                List.of("all")), chat);

        assertThat(read).doesNotContainKey("text").containsEntry("extracted_by",
                "the side-call model (manual-sections)").containsEntry("text_chars", outline.text(section(
                "2. Sessions")).length());
        assertThat(read.get("extracted")).isEqualTo(List.of(
                Map.of("value", "login", "title", "Logon", "recognised_by", List.of(Map.of("when", List.of(Map.of(
                        "field", "user", "equals", "login")), "names", List.of())), "documentation_error",
                        "listed twice"),
                Map.of("value", "logout", "title", "Logoff")));
        assertThat((String) read.get("hint")).startsWith("The section's event types as a side call");
        assertThat(asked).singleElement().satisfies(question -> assertThat(question.user())
                .contains("Times are UTC.", "Record fields: user", "| login | A user logged on |"));

        // Proposed from the entries: the documented step's manual carries the extraction's flag.
        call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(logon())), chat);
        final DocumentedManual manual = new ManualSections(notesTool, consent).manual(BUILD, notesTool.notesOf(
                BUILD));
        assertThat(manual.entries()).singleElement().satisfies(entry -> assertThat(entry.documentationError())
                .isEqualTo("listed twice"));
        // Read again unchanged: the answer kept, the model not asked again.
        call(Map.of("build", BUILD, "section", id("2. Sessions")), chat);
        assertThat(asked).filteredOn(question -> question.system().startsWith("You read one section")).hasSize(1);
    }

    @Test
    void aSideCallGivenUpOnWritesNothingTheSectionsTextIsGivenAndTheNotesAreUnchanged() throws Exception {
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(1);
        final ModelSideCalls slow = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "a slow model (manual-sections)";
            }

            @Override
            public Answer ask(final Question question) {
                if (question.system().startsWith("You read one section")) {
                    try {
                        release.await();
                    } catch (final InterruptedException e) {
                        // Given up on: answers all the same, late.
                    }
                    answered.countDown();
                }
                return new Answer("{\"types\": [{\"value\": \"login\", \"title\": \"Logon\", "
                                  + "\"documentation_error\": \"late\"}]}", 0, 0);
            }
        };
        final ToolCallContext chat = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "chat-2",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .sideCalls(slow)
                .build();
        // The pick made first, without side calls: then nothing more is written by reading.
        call(Map.of("build", BUILD, "section", id("2. Sessions"), "sections", List.of("all")),
                BuildToolCalls.context());
        final Map<String, Object> notesBefore = notesTool.notesOf(BUILD);
        tool.setSectionExtractionWait(java.time.Duration.ofMillis(200));

        // Read with a wait that passes before the answer: the section's text, said so.
        final Map<String, Object> read = call(Map.of("build", BUILD, "section", id("2. Sessions")), chat);
        release.countDown();
        assertThat(answered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        Thread.sleep(200);

        assertThat(read).containsKey("text").doesNotContainKey("extracted");
        assertThat((String) read.get("extraction_failed")).startsWith("No side call's extraction (no answer within");
        assertThat(notesTool.notesOf(BUILD)).isEqualTo(notesBefore);
    }

    @Test
    void aSectionNotInTheOutlineOrNotAnIdIsRefused() {
        assertThat(text(Map.of("build", BUILD, "section", "s99"))).startsWith("'ACME - Reference - Guide' has no "
                                                                              + "section s99: its sections are s1 to");
        assertThat(text(Map.of("build", BUILD, "section", "Sessions"))).startsWith("section is a section's id from "
                                                                                   + "the manual's outline");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSectionsProposalsGiveTheCheckOfItsOwnEventTypesAndNotTheWholeCatalogue() {
        final Map<String, Object> logoff = new LinkedHashMap<>(logon());
        logoff.put("type_id", "Authenticate-Logoff");
        logoff.put("title", "Logoff");
        logoff.put("description", "A user logged off.");
        logoff.put("basis", "agent_knowledge");
        logoff.put("placements", List.of(Map.of("path", "Action", "value", "Logoff"), Map.of("path", "User/Id",
                "field", "user")));
        logoff.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", "logout")),
                "names", List.of())));
        final Map<String, Object> whole = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "proposals", List.of(logoff)), BuildToolCalls.context());
        assertThat(whole).containsEntry("recorded", true).containsKey("catalogue");
        pickAll();

        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "section", id("2. Sessions"), "proposals", List.of(logon())), BuildToolCalls.context());

        assertThat(proposed).containsEntry("recorded", true).containsKey(ManualSections.PROGRESS)
                .doesNotContainKey("catalogue");
        final Map<String, Object> check = map(proposed.get("check"));
        assertThat(map(check.get("counts"))).containsOnlyKeys("Authenticate-Logon");
        assertThat(check).doesNotContainKeys("uncatalogued", "unparsed");
        assertThat((List<String>) check.get("order")).containsExactly("Authenticate-Logon");
        assertThat(String.valueOf(proposed)).doesNotContain("Authenticate-Logoff");
    }

    @Test
    @SuppressWarnings("unchecked")
    void thePickAndSectionsDoneAreKeptInTheCacheBesideTheManualWithTheirExamplesAndWhoExtractedThem() {
        pickAll();

        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "section", id("2. Sessions"), "proposals", List.of(withExamples(logon(), List.of(Map.of("line", 5))))),
                BuildToolCalls.context());

        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true);
        assertThat((List<String>) map(proposed.get(ManualSections.PROGRESS)).get("extracted_by"))
                .containsExactly("agent over /mcp (A test client)");
        final Map<String, Object> cache = cache("ACME - Reference - Guide - Parsed");
        assertThat(cache).containsEntry("picked", List.of("all")).containsEntry("extraction_version", 1L);
        assertThat(map(map(cache.get("done")).get(section("2. Sessions").sha256())))
                .containsEntry("id", id("2. Sessions"))
                .containsEntry("types", List.of("Authenticate-Logon"))
                .containsEntry("examples", Map.of("Authenticate-Logon", List.of(Map.of("line", 5L, "lines", 1L))))
                .containsEntry("by", "agent over /mcp (A test client)");
        // The notes only name the manual: the rest is the cache's.
        assertThat(map(notesTool.notesOf(BUILD).get(ManualSections.KEY))).containsOnlyKeys("ACME - Reference - Guide")
                .allSatisfy((name, entry) -> assertThat(map(entry)).containsOnlyKeys("uuid"));
        final DocumentedManual manual = new ManualSections(notesTool, consent).manual(BUILD, notesTool.notesOf(
                BUILD));
        assertThat(manual.entries()).singleElement().satisfies(entry -> assertThat(entry.examples())
                .containsExactly(new ExamplePointer(id("2. Sessions"), 5, 1)));
    }

    @Test
    void aSectionDoneOnAnotherNodeBetweenTheReadAndTheSaveIsKept() {
        pickAll();
        final String cacheName = "ACME - Reference - Guide - Parsed";
        // Another node marks section 3 done after this call read the cache and before it saved it.
        final String cacheUuid = cacheDoc(cacheName).getUuid();
        // Its third read: the one the change is made from (the first two find the manual, for the proposals and to
        // mark the section done).
        final AtomicInteger reads = new AtomicInteger();
        world.afterRead = uuid -> {
            if (cacheUuid.equals(uuid) && reads.incrementAndGet() == 3) {
                final DocumentationDoc cache = cacheDoc(cacheName);
                final Map<String, Object> changed = new LinkedHashMap<>(SourceNotes.readNotes(cache.getData()));
                final Map<String, Object> done = new LinkedHashMap<>(map(changed.getOrDefault("done", Map.of())));
                done.put(section("3. Records").sha256(), Map.of("id", id("3. Records"), "types", List.of(), "by",
                        "other node"));
                changed.put("done", done);
                world.docs.put(cache.getUuid(), cache.copy()
                        .data(ManualSections.cacheText("ACME - Reference - Guide", changed))
                        .version("other-node")
                        .build());
            }
        };

        final Map<String, Object> done = call(Map.of("build", BUILD, "section", id("2. Sessions"), "proposals",
                List.of()), BuildToolCalls.context());

        assertThat(map(done.get(ManualSections.PROGRESS)))
                .containsEntry("done", "sections done 2 of 2 event-reference sections picked");
        assertThat(map(cache(cacheName).get("done"))).containsKeys(section("2. Sessions").sha256(),
                section("3. Records").sha256());
    }

    @Test
    void aTypesOwnValuesAreThoseTheFewestTypesTest() {
        // A shared operation told apart by its service, which every type of the service tests too.
        final Map<String, Integer> testedBy = Map.of("ExportRun", 2, "Survey", 5, "Unique", 1);

        assertThat(ManualSections.own(List.of("ExportRun", "Survey"), testedBy)).containsExactly("ExportRun");
        assertThat(ManualSections.own(List.of("Survey", "Unique"), testedBy)).containsExactly("Unique");
        assertThat(ManualSections.own(List.of("a", "b"), Map.of())).containsExactly("a", "b");
        assertThat(ManualSections.own(List.of(), testedBy)).isEmpty();
    }

    @Test
    void anExampleOutsideItsSectionIsRefused() {
        pickAll();

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(withExamples(logon(), List.of(Map.of("line", 50)))))))
                .startsWith("proposals[0].examples[0]: {line, lines} are lines of section " + id("2. Sessions"));
    }

    @Test
    void aChangedManualKeepsItsUnchangedSectionsDoneAndNamesTheChangedOnesTypes() {
        pickAll();
        call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"), "proposals",
                List.of(logon())), BuildToolCalls.context());
        call(Map.of("build", BUILD, "section", id("3. Records"), "proposals", List.of()), BuildToolCalls.context());

        keep(MANUAL.replace("A user logged on", "A user signed on"));
        final Map<String, Object> read = call(Map.of("build", BUILD, "section", id("1. Fields")),
                BuildToolCalls.context());

        assertThat(map(read.get(ManualSections.PROGRESS)))
                .containsEntry("done", "sections done 1 of 2 event-reference sections picked")
                .containsEntry("next", id("2. Sessions") + " Acme guide > 2. Sessions (" + section("2. Sessions")
                        .chars() + " chars)")
                .containsEntry("changed", "1 section(s) extracted before have changed in the manual; read its "
                                          + "sections not done and propose their event types again. Not yet given "
                                          + "again: Authenticate-Logon");
    }

    @Test
    void sectionsAskedToBeExtractedAgainAreNoLongerDone() {
        pickAll();
        call(Map.of("build", BUILD, "section", id("3. Records"), "proposals", List.of()), BuildToolCalls.context());

        final Map<String, Object> cleared = call(Map.of("build", BUILD, "re_extract", List.of(id("3. Records"))),
                BuildToolCalls.context());

        assertThat((String) cleared.get("re_extract")).startsWith("1 section(s) to extract again");
        assertThat(map(cleared.get(ManualSections.PROGRESS)))
                .containsEntry("done", "sections done 0 of 2 event-reference sections picked");
        assertThat(text(Map.of("build", BUILD, "re_extract", List.of("s99")))).startsWith("'ACME - Reference - Guide' "
                                                                                         + "has no section s99");
    }

    @Test
    void aDocumentedTypeOfAChapterTheUserLeftOutIsNotKeptWithoutASection() {
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("picked", List.of(id("2. Sessions")
                                                                                          + " 2. Sessions"), "text",
                ""));
        call(Map.of("build", BUILD, "section", id("2. Sessions")), user.context());
        final Map<String, Object> purge = new LinkedHashMap<>(logon());
        purge.put("type_id", "Delete-Records");
        purge.put("title", "Purge");
        purge.put("event_detail", "Delete");
        purge.put("placements", List.of(Map.of("path", "Object/Id", "field", "user")));
        purge.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", "purge")),
                "names", List.of())));

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(logon(),
                purge)))).isEqualTo("Nothing recorded: Delete-Records ([" + id("3. Records") + "]) are documented "
                                    + "only in parts of the manual the user left out, so their event types aren't "
                                    + "kept. Send the proposals without them.");
        assertThat(call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(logon())),
                user.context())).containsEntry("recorded", true);
    }

    @Test
    void aDocumentedTypeProposedWithoutASectionWaitsUntilItsSectionIsReadAndTheSamplesTypesGoAsTheyAre() {
        // Otherwise an agent catalogues a long manual from its own selective reads (a grep of its headings), the
        // pick never asked and most of the manual's event types missed.
        onlySessionsInTheSample();

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(logon(),
                purge())))).isEqualTo("Nothing recorded: Delete-Records ([" + id("3. Records") + "]) are "
                                      + "documented in sections of 'ACME - Reference - Guide' not done yet: a "
                                      + "section is done once its proposals go with section=, or proposals=[] if it "
                                      + "has none; reading it isn't enough. Next: catalogue_event_types section="
                                      + id("2. Sessions")
                                      + " (the user's pick of chapters is asked with it)"
                                      + "; the sample's event types go as they are.");
        assertThat(call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(logon())),
                BuildToolCalls.context())).containsEntry("recorded", true);
    }

    @Test
    void aDocumentedTypeProposedWithoutASectionIsTakenOnceItsSectionIsDone() {
        onlySessionsInTheSample();
        pickAll();
        call(Map.of("build", BUILD, "section", id("2. Sessions"), "proposals", List.of()), BuildToolCalls.context());
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(purge()))))
                .contains("Next: catalogue_event_types section=" + id("3. Records") + ";");
        call(Map.of("build", BUILD, "section", id("3. Records"), "proposals", List.of()), BuildToolCalls.context());

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(purge()))))
                .doesNotContain("not done yet");
    }

    @Test
    void aSectionReadWithoutItsProposalsIsNotDoneAndTheRefusalSaysHowToFinishIt() {
        // Otherwise an agent that read a section with no event types is told it is "not read yet", and reads it again.
        onlySessionsInTheSample();
        pickAll();
        call(Map.of("build", BUILD, "section", id("2. Sessions")), BuildToolCalls.context());
        call(Map.of("build", BUILD, "section", id("3. Records")), BuildToolCalls.context());

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(purge()))))
                .isEqualTo("Nothing recorded: Delete-Records ([" + id("3. Records") + "]) are "
                                      + "documented in sections of 'ACME - Reference - Guide' not done yet: a "
                                      + "section is done once its proposals go with section=, or proposals=[] if it "
                                      + "has none; reading it isn't enough. Next: catalogue_event_types section="
                                      + id("2. Sessions")
                                      + "; the sample's event types go as they are.");
    }

    @Test
    void chaptersGivenOnceThePickIsMadeAreRefusedNotIgnored() {
        // Otherwise an agent leaving chapters out after the pick believes they are left out, and they aren't.
        pickAll();

        final String leaveOut = "-" + id("2. Sessions");
        assertThat(text(Map.of("build", BUILD, "section", id("3. Records"), "sections", List.of(leaveOut))))
                .isEqualTo("Nothing recorded: the user's pick of chapters of 'ACME - Reference - Guide' is made "
                           + "(picked: all), and sections= doesn't change it. Read the section without sections=.");
        assertThat(cache("ACME - Reference - Guide - Parsed").get("left_out")).isIn(null, List.of());
    }

    @Test
    void chaptersGivenWithoutASectionAreRefusedNotIgnored() {
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "sections", List.of("all"))))
                .isEqualTo("Nothing recorded: sections= (the user's pick of chapters, given in the chat) goes with "
                           + "section=, the section read with it.");
    }

    @Test
    void aTypeSentWithoutASectionRecognisingTwoDocumentedMessagesIsRefusedWhateverItsRulesForm() {
        // Otherwise one type of a class of messages stands in for the many the manual documents.
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(withRule(
                logon(), Map.of("field", "action", "one_of", List.of("login", "logout")))))))
                .isEqualTo(ONE_TYPE_PER_MESSAGE + "Authenticate-Logon recognises login, logout.");
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(withRule(
                logon(), Map.of("field", "action", "matches", "^(login|purge)$"))))))
                .isEqualTo(ONE_TYPE_PER_MESSAGE + "Authenticate-Logon recognises login, purge.");
        assertThat(call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(logon())),
                BuildToolCalls.context())).containsEntry("recorded", true);
    }

    @Test
    void oneMessageSpeltTwoWaysIsOneMessage() {
        keep(MANUAL.replace("| purge | Records were purged |", "| purge | Records were purged |\n"
                                                                + "| LOG IN | Records were opened |"));

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(withRule(
                logon(), Map.of("field", "action", "one_of", List.of("login", "LOG IN")))))))
                .doesNotContain("one event type per documented message");
    }

    @Test
    void aTypeWithoutABasisProposedWithoutASectionWaitsForItsSectionLikeADocumentedOne() {
        onlySessionsInTheSample();
        final Map<String, Object> noBasis = new LinkedHashMap<>(purge());
        noBasis.remove("basis");
        final Map<String, Object> ownKnowledge = new LinkedHashMap<>(purge());
        ownKnowledge.put("basis", "agent_knowledge");

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(noBasis))))
                .startsWith("Nothing recorded: Delete-Records ([" + id("3. Records") + "]) are documented in "
                            + "sections of 'ACME - Reference - Guide' not done yet");
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals",
                List.of(ownKnowledge)))).startsWith("Nothing recorded: Delete-Records ([" + id("3. Records") + "])");
    }

    @Test
    void theCatalogueIsNotConfirmedWhileEventSectionsAreNotDone() {
        call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(logon())),
                BuildToolCalls.context());

        assertThat(text(Map.of("build", BUILD, "confirm", true))).isEqualTo("Nothing confirmed: 2 event "
                + "section(s) of 'ACME - Reference - Guide' aren't done yet: a section is done once its proposals go "
                + "with section=, or proposals=[] if it has none. Next: catalogue_event_types section="
                + id("2. Sessions") + " (the user's pick of chapters is asked with it).");
    }

    @Test
    void theCatalogueIsConfirmedOnceThePickedEventSectionsAreDoneAChapterLeftOutNotCounted() {
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("picked", List.of(id("2. Sessions")
                                                                                          + " 2. Sessions"), "text",
                ""));
        call(Map.of("build", BUILD, "section", id("2. Sessions")), user.context());
        call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(logon())),
                BuildToolCalls.context());
        assertThat(text(Map.of("build", BUILD, "confirm", true))).startsWith("Nothing confirmed: 1 event section(s)");

        call(Map.of("build", BUILD, "section", id("2. Sessions"), "proposals", List.of()), BuildToolCalls.context());

        assertThat(text(Map.of("build", BUILD, "confirm", true))).doesNotContain("aren't done yet");
    }

    @Test
    void aSectionWhoseMessagesAllHaveTheirOwnTypeIsNotWaitedForWhenTheCatalogueIsConfirmed() {
        // A message catalogue's long texts repeat the listing's messages, one section each: the listing's types
        // cover them, so only a long text giving a message of its own is waited for.
        final String manual = LONG_TEXTS;
        keep(manual);
        final ManualOutline longTexts = ManualOutline.of(manual.strip() + "\n");
        final Map<String, String> ids = longTexts.sections().stream()
                .collect(Collectors.toMap(section -> section.headingPath().getLast(), ManualSection::id));
        call(Map.of("build", BUILD, "section", ids.get("2. Messages"), "sections", List.of("all")),
                BuildToolCalls.context());
        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "section", ids.get("2. Messages"), "proposals", List.of(vendor("Create-Vendor", "QA01"),
                        vendor("Update-Vendor", "QA02"))), BuildToolCalls.context());
        assertThat(listed).as("listed: %s", listed).containsEntry("recorded", true);

        assertThat(text(Map.of("build", BUILD, "confirm", true))).startsWith("Nothing confirmed: 1 event section(s)")
                .contains("Next: catalogue_event_types section=" + ids.get("3.3 QA03: Vendor deleted") + ".");

        call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section",
                ids.get("3.3 QA03: Vendor deleted"), "proposals", List.of(vendor("Delete-Vendor", "QA03"))),
                BuildToolCalls.context());

        assertThat(text(Map.of("build", BUILD, "confirm", true))).doesNotContain("aren't done yet");
    }

    @Test
    void theProgressPassesOverSectionsWhoseMessagesAllHaveTheirOwnTypeAsTheConfirmDoes() {
        // Otherwise the next section named is a long text the listing's types already cover, and an agent following
        // it reads every one.
        keep(LONG_TEXTS);
        final Map<String, String> ids = ManualOutline.of(LONG_TEXTS.strip() + "\n").sections().stream()
                .collect(Collectors.toMap(section -> section.headingPath().getLast(), ManualSection::id));
        call(Map.of("build", BUILD, "section", ids.get("2. Messages"), "sections", List.of("all")),
                BuildToolCalls.context());

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "section", ids.get("2. Messages"), "proposals", List.of(vendor("Create-Vendor", "QA01"),
                        vendor("Update-Vendor", "QA02"))), BuildToolCalls.context());

        final Map<?, ?> progress = (Map<?, ?>) listed.get(ManualSections.PROGRESS);
        assertThat(String.valueOf(progress.get("done"))).as("progress: %s", progress)
                .isEqualTo("sections done 3 of 4 event-reference sections picked");
        assertThat(String.valueOf(progress.get("next"))).startsWith(ids.get("3.3 QA03: Vendor deleted") + " ");
    }

    @Test
    void theToolSaysOneEventTypePerDocumentedMessageAndThatItIsNoQuestionForTheUser() {
        assertThat(tool.definition().description())
                .contains("One event type per documented message; how finely to catalogue isn't a question for the "
                          + "user.")
                .hasSizeLessThan(1_000);
    }

    @Test
    void aDocumentedTypeOfAChapterThePickLeavesOutIsRefusedAsLeftOutNotAsWaiting() {
        onlySessionsInTheSample();
        final BuildToolCalls.FormUser user = BuildToolCalls.user(Map.of("picked", List.of(id("2. Sessions")
                                                                                          + " 2. Sessions"), "text",
                ""));
        call(Map.of("build", BUILD, "section", id("2. Sessions")), user.context());

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(purge()))))
                .startsWith("Nothing recorded: Delete-Records ([" + id("3. Records") + "]) are documented only in "
                            + "parts of the manual the user left out");
    }

    @Test
    void aDocumentedTypeNoEventSectionGivesIsNotHeldBack() {
        onlySessionsInTheSample();
        final Map<String, Object> rotate = new LinkedHashMap<>(purge());
        rotate.put("type_id", "Update-Key");
        rotate.put("event_detail", "Update");
        rotate.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals",
                "key_rotate")), "names", List.of())));

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(rotate))))
                .doesNotContain("not done yet");
    }

    @Test
    void aBuildWithNoManualReadBySectionHoldsNothingBack() {
        // A manual read whole (or none) leaves documented proposals as they were.
        final ManualSections sections = new ManualSections(notesTool, consent);

        assertThat(sections.unsectionedDocumented("another-build", List.of(purge()), Set.of())).isEmpty();
    }

    @Test
    void aSectionsDocumentedTypeKeepingToItsMessagesIsTakenAndTheMessagesWithoutATypeOfTheirOwnAreListed() {
        pickAll();

        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "section", id("2. Sessions"), "proposals", List.of(logon())), BuildToolCalls.context());

        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true)
                .containsEntry("messages_without_own_type", "logout: no event type of its own yet; add one each.");
    }

    @Test
    void aTypeCoveringTwoOfItsSectionsMessagesLeavesBothListed() {
        pickAll();
        final Map<String, Object> both = withRule(logon(), Map.of("field", "action", "one_of", List.of("login",
                "logout")));

        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "section", id("2. Sessions"), "proposals", List.of(both)), BuildToolCalls.context());

        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true)
                .containsEntry("messages_without_own_type", "login, logout: no event type of its own yet; add one "
                                                            + "each.");
    }

    @Test
    void aDocumentedTypeWhoseRuleReachesAnotherSectionsMessagesIsRefusedWhateverItsForm() {
        // Otherwise one type of a class of messages (a regex over every area) stands in for hundreds documented.
        pickAll();
        final String refused = "Nothing recorded: one event type per documented message, each sent with its own "
                               + "section. Authenticate-Logon recognises purge of " + id("3. Records") + ".";

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(withRule(logon(), Map.of("field", "action", "matches",
                        "^(login|logout|purge)$")))))).isEqualTo(refused);
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(withRule(logon(), Map.of("field", "action", "one_of", List.of("login",
                        "purge"))))))).isEqualTo(refused);
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(withRule(logon(), Map.of("field", "action", "starts_with", "p"))))))
                .isEqualTo(refused);
        assertThat(cache("ACME - Reference - Guide - Parsed").get("done")).as("nothing done").isNull();
    }

    @Test
    void aMessageTwoSectionsBothGiveIsEachSectionsOwn() {
        final String manual = MANUAL.replace("| purge | Records were purged |", "| purge | Records were purged |\n"
                                                                              + "| login | Records were opened |");
        keep(manual);
        final ManualOutline shared = ManualOutline.of(manual.strip() + "\n");
        final String sessions = shared.sections().stream()
                .filter(section -> section.headingPath().getLast().equals("2. Sessions"))
                .findFirst()
                .orElseThrow()
                .id();
        call(Map.of("build", BUILD, "section", sessions, "sections", List.of("all")), BuildToolCalls.context());

        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "section", sessions, "proposals", List.of(logon())), BuildToolCalls.context());

        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true);
    }

    @Test
    void aTypeSentWithASectionIsHeldToItWhateverItsBasis() {
        // Otherwise a proposal without a basis (taken as the agent's own knowledge) reaches every area unchecked.
        pickAll();
        final Map<String, Object> noBasis = withRule(logon(), Map.of("field", "action", "matches", "^(login|purge)$"));
        noBasis.remove("basis");

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(noBasis)))).isEqualTo("Nothing recorded: one event type per documented message, "
                                                           + "each sent with its own section. Authenticate-Logon "
                                                           + "recognises purge of " + id("3. Records") + ".");
    }

    @Test
    void aSectionsTypeRecognisingNoneOfItsMessagesIsRefusedNamingThem() {
        // Otherwise an agent a section out of step records each section's type under the next one's id, and a
        // message the manual doesn't have under a section that gives another.
        pickAll();
        final Map<String, Object> elsewhere = withRule(logon(), Map.of("field", "action", "equals", "shutdown"));
        elsewhere.put("type_id", "Stop-System");

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(elsewhere)))).isEqualTo("Nothing recorded: Stop-System recognises none of the "
                                                             + "messages " + id("2. Sessions") + " gives (login, "
                                                             + "logout): a section's event types are those of its own "
                                                             + "messages; send each other one with the section that "
                                                             + "gives its message.");
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of()))).doesNotContain("none of the messages");
    }

    @Test
    void aSectionsTypeOfASampleValueOrOfItsMessageSpeltAnotherWayIsNotRefused() {
        pickAll();
        final Map<String, Object> sampled = withRule(logon(), Map.of("field", "user", "equals", "u2"));
        sampled.put("type_id", "Authenticate-Operator");
        sampled.put("title", "Operator");
        final Map<String, Object> respelt = withRule(logon(), Map.of("field", "action", "equals", "Log-In"));

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(sampled)))).doesNotContain("none of the messages");
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(respelt)))).doesNotContain("none of the messages");
    }

    @Test
    void aSectionsTypesOfTwoMessagesItsTableRunsTogetherAreNotRefused() {
        // A vendor's table can run two messages together in one cell, with no separator: each is the section's own.
        final String manual = """
                # Acme guide

                ## 1. Fields

                | Field | Meaning |
                | --- | --- |
                | action | What was done |
                | user | Who did it |

                ## 2. Messages

                | Message | Text |
                | --- | --- |
                | VendorCreated | Vendor created |
                | VendorMemberAddedVendorMemberRemoved | Someone added to a vendor or taken off one |
                """;
        keep(manual);
        final ManualOutline outline = ManualOutline.of(manual.strip() + "\n");
        final ManualSection messages = outline.sections().stream()
                .filter(section -> section.headingPath().getLast().equals("2. Messages"))
                .findFirst()
                .orElseThrow();
        assertThat(outline.messages(messages)).contains("VendorMemberAddedVendorMemberRemoved");
        call(Map.of("build", BUILD, "section", messages.id(), "sections", List.of("all")), BuildToolCalls.context());

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", messages.id(),
                "proposals", List.of(vendor("Add-VendorMember", "VendorMemberAdded"),
                        vendor("Remove-VendorMember", "VendorMemberRemoved"))))).doesNotContain("none of the messages");
        // A message of no cell's start or end is still refused.
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", messages.id(),
                "proposals", List.of(vendor("Rename-VendorMember", "VendorMemberRenamed")))))
                .contains("Rename-VendorMember recognises none of the messages");
    }

    @Test
    void aValueNoSectionOfTheManualGivesIsNotHeldToASection() {
        pickAll();
        final Map<String, Object> withUndocumented = withRule(logon(), Map.of("field", "action", "one_of",
                List.of("login", "reboot")));

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "section", id("2. Sessions"),
                "proposals", List.of(withUndocumented)))).doesNotContain("one event type per documented message");
    }

    @Test
    void aManualReadWholeLeavesARuleAcrossItsChaptersAlone() {
        // A manual read whole has no sections: its proposals go without one, and nothing holds them to a section.
        final String whole = "acme-whole";
        Mockito.when(builds.surveyStatesInBuild(whole)).thenReturn(List.of(Map.of("feed", "ACME")));
        final Map<String, Object> kept = BuildToolCalls.json(ShownFirst.execute(notesTool, BuildToolCalls.call(
                ToolName.RECORD_SOURCE_NOTES.id(), JsonUtil.writeValueAsString(Map.of("build", whole, "source",
                        whole, "summary", "Times are UTC.", "context_tokens", 2_000_000, "documents", List.of(Map.of(
                                "title", "Guide", "text", MANUAL))), false)), BuildToolCalls.context()).text());
        assertThat(String.valueOf(kept.get("manuals"))).doesNotContain("by section");

        final Map<String, Object> proposed = call(Map.of("build", whole, "stream_ids", List.of(SAMPLE_STREAM),
                "proposals", List.of(withRule(logon(), Map.of("field", "action", "matches",
                        "^(login|logout|purge)$")))), BuildToolCalls.context());
        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true);
        assertThat(text(Map.of("build", whole, "confirm", true))).doesNotContain("aren't done yet");
    }

    @Test
    void aPromotedManualsCacheBesideItIsCarriedIntoTheBuildAsAWorkingCopy() {
        final BuildWorld.Node feedFolder = world.folder("System/Feeds/Acme");
        final String name = "ACME - Reference - Old guide";
        world.add(DocumentationDoc.TYPE, name, feedFolder.uuid, "promoted-guide");
        world.docs.put("promoted-guide", DocumentationDoc.builder().uuid("promoted-guide").name(name).version("v0")
                .data(MANUAL.strip() + "\n").build());
        world.add(DocumentationDoc.TYPE, name + " - Parsed", feedFolder.uuid, "promoted-cache");
        world.docs.put("promoted-cache", DocumentationDoc.builder().uuid("promoted-cache").name(name + " - Parsed")
                .version("v0").data("# cache\n\n" + SourceNotes.block(Map.of("extraction_version", 1, "header_chars",
                        0, "picked", List.of("all"), "done", Map.of(section("2. Sessions").sha256(), Map.of("id",
                                id("2. Sessions"), "types", List.of("Authenticate-Logon"), "by", "model-a")))))
                .build());

        BuildToolCalls.json(ShownFirst.execute(notesTool, BuildToolCalls.call(ToolName.RECORD_SOURCE_NOTES.id(),
                JsonUtil.writeValueAsString(Map.of("build", BUILD, "source", BUILD, "summary", "s", "context_tokens",
                        2000, "documents", List.of(Map.of("title", "Old guide", "uuid", "promoted-guide"))), false)),
                BuildToolCalls.context()).text());
        final Map<String, Object> read = call(Map.of("build", BUILD, "section", name + ":" + id("2. Sessions")),
                BuildToolCalls.context());

        assertThat(read).containsEntry("done_before", "by model-a: Authenticate-Logon");
        assertThat(world.docs.values().stream()
                .filter(DocumentationDoc.class::isInstance)
                .map(DocumentationDoc.class::cast)
                .filter(doc -> doc.getName().equals(name + " - Parsed")))
                .hasSize(2);
    }

    private void pickAll() {
        call(Map.of("build", BUILD, "section", id("2. Sessions"), "sections", List.of("all")),
                BuildToolCalls.context());
        if (!cache("ACME - Reference - Guide - Parsed").containsKey("picked")) {
            call(Map.of("build", BUILD, "section", id("2. Sessions"), "sections", List.of("all")),
                    BuildToolCalls.context());
        }
    }

    private void keep(final String manual) {
        BuildToolCalls.json(ShownFirst.execute(notesTool, BuildToolCalls.call(ToolName.RECORD_SOURCE_NOTES.id(),
                JsonUtil.writeValueAsString(Map.of("build", BUILD, "source", BUILD, "summary", "Times are UTC.",
                        "context_tokens", 2000, "documents", List.of(Map.of("title", "Guide", "text", manual))),
                        false)), BuildToolCalls.context()).text());
    }

    private DocumentationDoc cacheDoc(final String name) {
        return world.docs.values().stream()
                .filter(DocumentationDoc.class::isInstance)
                .map(DocumentationDoc.class::cast)
                .filter(doc -> doc.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private Map<String, Object> cache(final String name) {
        return world.docs.values().stream()
                .filter(DocumentationDoc.class::isInstance)
                .map(DocumentationDoc.class::cast)
                .filter(doc -> doc.getName().equals(name))
                .reduce((first, second) -> second)
                .map(doc -> SourceNotes.readNotes(doc.getData()))
                .orElse(Map.of());
    }

    private static Map<String, Object> withExamples(final Map<String, Object> proposal,
                                                    final List<Map<String, Object>> examples) {
        final Map<String, Object> out = new LinkedHashMap<>(proposal);
        out.put("examples", examples);
        return out;
    }

    private String id(final String heading) {
        return section(heading).id();
    }

    private ManualSection section(final String heading) {
        return outline.sections().stream()
                .filter(section -> section.headingPath().getLast().equals(heading))
                .findFirst()
                .orElseThrow();
    }

    private static Map<String, Object> logon() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("op", "add");
        out.put("type_id", "Authenticate-Logon");
        out.put("title", "Logon");
        out.put("description", "A user logged on.");
        out.put("event_detail", "Authenticate");
        out.put("basis", EventType.DOCUMENTATION);
        out.put("confidence", "high");
        out.put("placements", List.of(Map.of("path", "Action", "value", "Logon"), Map.of("path", "User/Id",
                "field", "user")));
        out.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", "login")),
                "names", List.of())));
        return out;
    }

    // A documented vendor event type recognised by its message in the action field.
    private static Map<String, Object> vendor(final String typeId, final String message) {
        final Map<String, Object> out = withRule(logon(), Map.of("field", "action", "equals", message));
        out.put("type_id", typeId);
        out.put("title", typeId);
        out.put("description", "Vendor message " + message + ".");
        return out;
    }

    // The sample with the sessions' records only: the manual's purge is documented, with no record.
    private void onlySessionsInTheSample() {
        Mockito.when(sampleStreamTexts.read(List.of(SAMPLE_STREAM))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", kv("login", "u1") + kv("logout", "u1")), List.of()));
    }

    private static Map<String, Object> purge() {
        final Map<String, Object> out = new LinkedHashMap<>(logon());
        out.put("type_id", "Delete-Records");
        out.put("title", "Purge");
        out.put("description", "Records were purged.");
        out.put("event_detail", "Delete");
        out.put("placements", List.of(Map.of("path", "Object/Id", "field", "user")));
        out.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", "purge")),
                "names", List.of())));
        return out;
    }

    // The proposal recognised by the one condition given.
    private static Map<String, Object> withRule(final Map<String, Object> proposal, final Map<String, Object> when) {
        final Map<String, Object> out = new LinkedHashMap<>(proposal);
        out.put("recognised_by", List.of(Map.of("when", List.of(when), "names", List.of())));
        return out;
    }

    private static String kv(final String action, final String user) {
        return "time=2026-12-01T10:00:00Z action=" + action + " user=" + user + "\n";
    }

    private Map<String, Object> call(final Map<String, Object> arguments, final ToolCallContext context) {
        final String text = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(arguments, false)), context).text();
        assertThat(text).as("a JSON result").startsWith("{");
        return BuildToolCalls.json(text);
    }

    private String text(final Map<String, Object> arguments) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(arguments, false)), BuildToolCalls.context()).text();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Object value) {
        return (Map<String, Object>) value;
    }

    private static EventSchema schema() {
        try (final InputStream in = TestManualSections.class.getResourceAsStream("event-logging-v4.1.0.xsd")) {
            return EventSchema.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
