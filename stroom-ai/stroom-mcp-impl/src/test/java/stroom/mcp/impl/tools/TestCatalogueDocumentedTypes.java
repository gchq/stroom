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
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.sample.FeedSampling.SurveyRecord;
import stroom.ai.impl.tools.sample.SourceTypeRegistry;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.util.json.JsonUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/// Documented event types the build's sample has no record of: put to the user in a
/// form once the sampled event types and the catch-all are confirmed (the documented step); the feed searched for
/// them a step a call; those found joining the sample,
/// those found only under another source type moved to its registry row (and carried into that group's build),
/// those found nowhere put to the user again with their near misses; asked in the chat without forms.
class TestCatalogueDocumentedTypes {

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
    void theUserIsAskedOnceCheckedAndTheFeedSearchedRecordsFoundJoiningTheSample() {
        // A feed of five streams: archives only in stream 3, a backup wipe nowhere (written WIPE instead).
        final TestDocumentedSearch.Parts parts = new TestDocumentedSearch.Parts(Map.of(
                5L, kv("login", "u1"), 4L, kv("logout", "u2"), 3L, kv("login", "u3") + kv("archive", "u3"),
                2L, kv("WIPE", "u4"), 1L, kv("login", "u5")));
        tool.setFeedParts(() -> parts);
        propose();
        final Answering user = new Answering(intro -> intro.startsWith("The documentation lists")
                ? Map.of("choice", DocumentedTypes.SEARCH_OPTION)
                : Map.of("choice", DocumentedTypes.KEEP_OPTION));

        final Map<String, Object> searched = atDocumentedStep(user.context());

        // Asked of the two documented types with no record; the purge, documented and in the sample, isn't. Form
        // wording short, the types listed in the chat before the form.
        assertThat(user.asked).singleElement().satisfies(intro -> assertThat(intro)
                .contains("2 event type(s) the build's sample has no record of (listed above)")
                .doesNotContain("Create-Archive").doesNotContain("Delete-Records"));
        assertThat(user.chat.getFirst()).startsWith("table: ### The documentation lists 2 event type(s) the build's "
                                                    + "sample has no record of\n\n")
                .contains("- Create-Archive", "- Delete-Backup").doesNotContain("Delete-Records");
        assertThat(user.chat.get(1)).isEqualTo("form: " + user.asked.getFirst());
        assertThat(searched).containsEntry("status", "documented_searched");
        assertThat(list(searched.get("documented"))).extracting(entry -> entry.get("type_id"), entry -> entry.get(
                "found")).containsExactly(tuple("Create-Archive",
                        "in the build's source types"), tuple("Delete-Backup",
                        "not yet"));
        assertThat(String.valueOf(list(searched.get("documented")).get(1).get("near_misses")))
                .contains("'WIPE' (1 records, differs only in case)");
        assertThat(map(searched.get("search"))).containsEntry("streams_read", 5).containsEntry("finished", true);
        assertThat(String.valueOf(searched.get("hint"))).contains("their records join the build's sample");
        assertThat(DocumentedTypes.joined(notes())).containsExactly(List.of(3L, 0L, 1L));
        assertThat(DocumentedTypes.joinedStreams(notes())).containsExactly(3L);

        // The record found is read with the sample, and the catalogue now counts it; the type not found is put to the
        // user to keep or leave out (the search having read every stream).
        Mockito.when(sampleStreamTexts.readRecords(Map.of(3L, Map.of(0, Set.of(1L))))).thenReturn(
                new SampleStreamTexts.Texts(Map.of("stream 3", kv("archive", "u3")), List.of()));
        // The type found is confirmed again in its set first (its records now in the sample); then the type not found
        // is put to the user.
        final Map<String, Object> settled = confirmUntil(user.context(), "documented_settled");

        assertThat(settled).containsEntry("status", "documented_settled");
        assertThat(user.asked).last().satisfies(intro -> assertThat(intro)
                .startsWith("1 documented event type(s) were not found in the feed (listed above)")
                .doesNotContain("closest"));
        assertThat(user.chat).anySatisfy(shown -> assertThat(shown).startsWith("table: ### 1 documented event type(s) "
                                                                               + "not found")
                .contains("- **Delete-Backup:** action (equals 'wipe'): closest 'WIPE'"));
        Mockito.verify(sampleStreamTexts, Mockito.atLeastOnce()).readRecords(Map.of(3L, Map.of(0, Set.of(1L))));

        // Kept: the sets go to the user.
        final String sets = text(confirm(), user.context());

        assertThat(sets).doesNotContain("documented_searched", "documented_settled", "documented_decided");
        assertThat(map(map(CatalogueEventTypesTool.confirming(notes()).get(DocumentedTypes.KEY))
                .get(DocumentedTypes.DECISIONS)))
                .containsEntry("Create-Archive", DocumentedTypes.FOUND)
                .containsEntry("Delete-Backup", DocumentedTypes.KEEP);
    }

    @Test
    void aTypeTheUserNamedIsSearchedForAsADocumentedOneIsInPlainWords() {
        // An event type the user named in the chat, with no record in the sample,
        // has no route to the whole feed's search but as documented; user_named needs no documentation kept.
        final TestDocumentedSearch.Parts parts = new TestDocumentedSearch.Parts(Map.of(
                5L, kv("login", "u1"), 3L, kv("login", "u3") + kv("archive", "u3")));
        tool.setFeedParts(() -> parts);
        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "proposals", List.of(
                        kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                        kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                        kvType("Create-Archive", "Create", EventType.USER_NAMED, "archive"))),
                BuildToolCalls.context());
        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true);
        assertThat(list(proposed.get("documented_unseen"))).singleElement().asString()
                .startsWith("Create-Archive: named by the user, no record in the sample");
        final Answering user = new Answering(intro -> Map.of("choice", DocumentedTypes.SEARCH_OPTION));

        final Map<String, Object> searched = atDocumentedStep(user.context());

        assertThat(user.asked).singleElement().satisfies(intro -> assertThat(intro)
                .startsWith("You named 1 event type(s) the build's sample has no record of")
                .contains("keep them but not seen yet").doesNotContain("documentation"));
        assertThat(user.chat.getFirst()).contains("- Create-Archive");
        assertThat(searched).containsEntry("status", "documented_searched");
        assertThat(DocumentedTypes.joined(notes())).containsExactly(List.of(3L, 0L, 1L));
    }

    @Test
    void aTypeTheUserNamedIsAskedOfInTheChatInPlainWords() {
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(Map.of()));
        call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(
                kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                kvType("Delete-Records", "Delete", EventType.AGENT_KNOWLEDGE, "purge"),
                kvType("Create-Archive", "Create", EventType.USER_NAMED, "archive"))), BuildToolCalls.context());

        final Map<String, Object> asked = atDocumentedStep(BuildToolCalls.context());

        assertThat(asked).containsEntry("status", "needs_documented_choice").containsEntry("question",
                "Search the feed for the event types you named that the sample has no record of?");
    }

    @Test
    void typesLeftOutLeaveTheCatalogueAndThePlanNoLongerShowsThem() {
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(Map.of()));
        propose();
        assertThat(stroomFacts().documentedUnsettled(BUILD, notesDocs())).get().asString()
                .startsWith("2 documented event type(s) have no record in the sample")
                .contains("Create-Archive, Delete-Backup");
        final Answering user = new Answering(intro -> Map.of("choice", DocumentedTypes.LEAVE_OPTION));

        final Map<String, Object> decided = atDocumentedStep(user.context());

        assertThat(decided).containsEntry("status", "documented_decided");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .containsExactlyInAnyOrder("Delete-Records", "Authenticate-Logon");
        assertThat(stroomFacts().documentedUnsettled(BUILD, notesDocs())).isEmpty();
        // Not asked again: the sets go to the user.
        assertThat(text(confirm(), user.context())).doesNotContain("documented_decided");
        assertThat(user.asked).filteredOn(intro -> intro.startsWith("The documentation lists")).hasSize(1);
    }

    @Test
    void eachTypeMayBeDecidedOnItsOwn() {
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(Map.of()));
        propose();
        final Answering user = new Answering(intro -> intro.startsWith("The documentation lists")
                ? Map.of("choice", DocumentedTypes.EACH_OPTION)
                : Map.of("q1", DocumentedTypes.EACH_KEEP, "q2", DocumentedTypes.EACH_LEAVE));

        final Map<String, Object> decided = atDocumentedStep(user.context());

        assertThat(decided).containsEntry("status", "documented_decided");
        assertThat(user.asked).hasSize(2);
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .contains("Create-Archive").doesNotContain("Delete-Backup");
    }

    @Test
    void withoutFormsTheUserIsAskedInTheChatAndTheirAnswerTaken() {
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(Map.of()));
        propose();

        final Map<String, Object> asked = atDocumentedStep(BuildToolCalls.context());

        assertThat(asked).containsEntry("status", "needs_documented_choice")
                .containsEntry("question", DocumentedTypes.DECIDE_QUESTION);
        assertThat(String.valueOf(asked.get("hint"))).contains("ask the user in the chat")
                .contains("documented=search, keep or leave_out");

        // An answer that is none of them is refused.
        assertThat(text(withArg("documented", "maybe"), BuildToolCalls.context()))
                .contains("documented is the user's answer");
        // One each, by TypeId.
        final Map<String, Object> decided = call(withArg("documented", Map.of("create-archive", "keep",
                "Delete-Backup", "leave_out")), BuildToolCalls.context());

        assertThat(decided).containsEntry("status", "documented_decided");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .contains("Create-Archive").doesNotContain("Delete-Backup");
    }

    @Test
    void aCallThatFindsNothingAsksWhetherToSearchFurtherAndStoppingPutsTheTypesToTheUser() {
        // One stream a call (the call's time), nothing documented anywhere.
        final TestDocumentedSearch.Parts parts = new TestDocumentedSearch.Parts(Map.of(
                3L, kv("login", "u1"), 2L, kv("login", "u2"), 1L, kv("login", "u3")));
        parts.readAtMost(1);
        tool.setFeedParts(() -> parts);
        propose();
        final List<String> furtherAnswers = new ArrayList<>(List.of(DocumentedTypes.FURTHER_OPTION,
                DocumentedTypes.STOP_OPTION));
        final Answering user = new Answering(intro -> intro.startsWith("The documentation lists")
                ? Map.of("choice", DocumentedTypes.SEARCH_OPTION)
                : intro.startsWith("The last search step")
                        ? Map.of("choice", furtherAnswers.removeFirst())
                        : Map.of("choice", DocumentedTypes.LEAVE_OPTION));

        assertThat(atDocumentedStep(user.context())).containsEntry("status", "documented_searched");
        // Nothing found: asked; searched further, carrying on from stream 2.
        final Map<String, Object> further = call(confirm(), user.context());

        assertThat(further).containsEntry("status", "documented_searched");
        assertThat(user.asked.get(1)).startsWith("The last search step found no record of 2 documented event type(s)")
                .contains("1 stream(s) and 1 record(s) read, newest first; older streams left")
                .doesNotContain("Create-Archive");
        assertThat(user.chat).contains("table: Not found by the last search step:\n\n- Create-Archive\n- "
                                       + "Delete-Backup");
        assertThat(parts.read()).containsExactly(3L, 2L);

        // Nothing found again: stopped.
        final Map<String, Object> stopped = call(confirm(), user.context());

        assertThat(stopped).containsEntry("status", "documented_stopped");
        assertThat(String.valueOf(stopped.get("hint"))).contains("near misses");
        // Then left out.
        assertThat(call(confirm(), user.context())).containsEntry("status", "documented_settled");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .doesNotContain("Create-Archive", "Delete-Backup");
    }

    @Test
    void aTypeFoundOnlyUnderAnotherSourceTypeIsMovedToItsRegistryRowAndThatGroupsBuildStartsWithIt() {
        // An aggregated feed of two source types; this build's group is Web's.
        final List<SourceTypeRows.Row> rows = List.of(new SourceTypeRows.Row("Web", SourceTypeRows.VALUE, "web"),
                new SourceTypeRows.Row("Db", SourceTypeRows.VALUE, "db"));
        Mockito.when(builds.scope(BUILD)).thenReturn(Optional.of(new SourceTypeScope(BUILD, "src", rows,
                List.of("Web"))));
        Mockito.when(sampleStreamTexts.read(List.of(SAMPLE_STREAM))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", TestDocumentedSearch.line("web", "LOGON", "u1")
                                   + TestDocumentedSearch.line("web", "LOGON", "u2")
                                   + TestDocumentedSearch.line("db", "QUERY", "svc")), List.of()));
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(TestDocumentedSearch.aggregated()));
        final Map<String, Object> registry = registry(rows);
        Mockito.when(registries.registry(BUILD, FEED)).thenReturn(Optional.of(new SourceTypeRegistries.Found(
                new SurveyRecord("r1", SourceTypeRegistry.docName(FEED), SourceTypeRegistry.render(registry)),
                false, registry)));
        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "reading", Map.of("input", "json"), "proposals", List.of(
                        jsonType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "LOGON"),
                        jsonType("Create-Export", "Create", EventType.DOCUMENTATION, "EXPORT"))),
                BuildToolCalls.context());
        assertThat(proposed).containsEntry("recorded", true);
        assertThat(String.valueOf(proposed.get("documented_unseen"))).contains("Create-Export");
        final Answering user = new Answering(intro -> Map.of("choice", DocumentedTypes.SEARCH_OPTION));

        final Map<String, Object> searched = atDocumentedStep(user.context());

        assertThat(searched).containsEntry("status", "documented_searched");
        assertThat(list(searched.get("documented"))).singleElement().satisfies(entry -> {
            assertThat(entry).containsEntry("found", "only under another source type: moved there");
            assertThat(map(entry.get("moved"))).containsEntry("source_types", List.of("Db"))
                    .containsEntry("records", 2);
        });
        assertThat(String.valueOf(searched.get("hint"))).contains("Create-Export (to [Db])");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .containsExactly("Authenticate-Logon");
        final ArgumentCaptor<String> written = ArgumentCaptor.forClass(String.class);
        Mockito.verify(registries).writeRegistry(Mockito.any(), Mockito.eq(BUILD), Mockito.eq(FEED), Mockito.any(),
                written.capture());
        final Map<String, Object> after = SourceTypeRegistry.read(written.getValue());
        final List<Map<String, Object>> rowsAfter = list(after.get("rows"));
        assertThat(rowsAfter.get(0)).doesNotContainKey(DocumentedTypes.REGISTRY_KEY);
        assertThat(list(rowsAfter.get(1).get(DocumentedTypes.REGISTRY_KEY))).singleElement().satisfies(entry -> {
            assertThat(entry).containsEntry("type_id", "Create-Export").containsEntry("from_build", BUILD);
            assertThat(map(entry.get("found"))).containsEntry("records", 2L);
            assertThat(list(entry.get("locations"))).hasSize(2);
        });

        // The Db group's build (another build, the registry now holding the type) starts with it.
        final String other = "acme-db";
        Mockito.when(builds.surveyStatesInBuild(other)).thenReturn(List.of(Map.of("feed", FEED)));
        Mockito.when(builds.scope(other)).thenReturn(Optional.of(new SourceTypeScope(other, "src", rows,
                List.of("Db"))));
        Mockito.when(registries.registry(other, FEED)).thenReturn(Optional.of(new SourceTypeRegistries.Found(
                new SurveyRecord("r1", SourceTypeRegistry.docName(FEED), written.getValue()), false, after)));
        Mockito.when(sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", TestDocumentedSearch.line("db", "QUERY", "svc")), List.of()));
        Mockito.when(sampleStreamTexts.readRecords(Map.of(6L, Map.of(0, Set.of(0L, 1L))))).thenReturn(
                new SampleStreamTexts.Texts(Map.of("stream 6", TestDocumentedSearch.line("db", "EXPORT", "svc")
                                                               + TestDocumentedSearch.line("db", "EXPORT", "svc")),
                        List.of()));

        final Map<String, Object> listed = call(Map.of("build", other, "stream_ids", List.of(8), "reading",
                Map.of("input", "json")), BuildToolCalls.context());

        assertThat(String.valueOf(listed.get("carried_from_registry"))).contains("Create-Export (found by build "
                                                                                  + "'acme' under Db)");
        final Catalogue carried = SourceNotes.catalogue(notesTool.notesOf(other));
        assertThat(carried.eventTypes()).extracting(EventType::typeId).containsExactly("Create-Export");
        assertThat(carried.eventTypes().getFirst().basis()).isEqualTo(EventType.DOCUMENTATION);
        assertThat(DocumentedTypes.joined(notesTool.notesOf(other))).containsExactly(List.of(6L, 0L, 0L),
                List.of(6L, 0L, 1L));
        // Its records joined the sample: checked, it has them.
        assertThat(map(map(map(listed.get("check")).get("counts")).get("Create-Export")).get("records"))
                .isEqualTo(2);
        // Carried once: not again.
        assertThat(call(Map.of("build", other, "stream_ids", List.of(8), "reading", Map.of("input", "json")),
                BuildToolCalls.context())).doesNotContainKey("carried_from_registry");
    }

    @Test
    void aDocumentedTypeAddedAfterASearchIsSearchedForFromTheNewestStreamAgain() {
        final TestDocumentedSearch.Parts parts = new TestDocumentedSearch.Parts(Map.of(
                2L, kv("snapshot", "u1"), 1L, kv("login", "u2")));
        tool.setFeedParts(() -> parts);
        propose();
        final Answering user = new Answering(intro -> intro.startsWith("The documentation lists")
                ? Map.of("choice", DocumentedTypes.SEARCH_OPTION)
                : Map.of("choice", DocumentedTypes.KEEP_OPTION));
        assertThat(atDocumentedStep(user.context())).containsEntry("status", "documented_searched");
        assertThat(call(confirm(), user.context())).containsEntry("status", "documented_settled");

        call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM), "proposals", List.of(
                kvType("Create-Snapshot", "Create", EventType.DOCUMENTATION, "snapshot"))), BuildToolCalls.context());
        // The types kept are put to the user in their set first; then the new one is laid out for the agent to
        // align, and searched for.
        confirmUntil(user.context(), "documented_step");
        final Map<String, Object> searched = call(withArg(DocumentedTypes.ALIGNMENT_ARG, Map.of()), user.context());

        assertThat(searched).containsEntry("status", "documented_searched");
        assertThat(list(searched.get("documented"))).singleElement()
                .satisfies(entry -> assertThat(entry).containsEntry("type_id", "Create-Snapshot")
                        .containsEntry("found", "in the build's source types"));
        assertThat(parts.read()).containsExactly(2L, 1L, 2L, 1L);
    }

    @Test
    void theJoinedStreamsFollowTheRecordedSampleAndTheStepping() {
        tool.setFeedParts(() -> new TestDocumentedSearch.Parts(Map.of(3L, kv("archive", "u3"))));
        propose();
        atDocumentedStep(new Answering(intro -> Map.of("choice", DocumentedTypes.SEARCH_OPTION)).context());

        assertThat(stroomFacts().documentedStreams(BUILD, notesDocs())).containsExactly(3L);
        assertThat(RecordedSample.streams(notes(), plan, builds, BUILD, 5, () -> null)).containsExactly(
                SAMPLE_STREAM, 3L);
    }

    // The catalogue proposed: one type of the agent's, three of the documentation's, one in the sample (purge) and
    // two not (archive, wipe).
    private void propose() {
        final Map<String, Object> proposed = call(Map.of("build", BUILD, "stream_ids", List.of(SAMPLE_STREAM),
                "proposals", List.of(
                        kvType("Authenticate-Logon", "Authenticate", EventType.AGENT_KNOWLEDGE, "login"),
                        kvType("Delete-Records", "Delete", EventType.DOCUMENTATION, "purge"),
                        kvType("Create-Archive", "Create", EventType.DOCUMENTATION, "archive"),
                        kvType("Delete-Backup", "Delete", EventType.DOCUMENTATION, "wipe"))),
                BuildToolCalls.context());
        assertThat(proposed).as("proposed: %s", proposed).containsEntry("recorded", true);
        assertThat(list(proposed.get("documented_unseen"))).hasSize(2);
    }

    // Confirms the sampled event types and the catch-all as a user accepting every form, up to the documented step;
    // then sends the agent's alignment (nothing to align) in the context given.
    private Map<String, Object> atDocumentedStep(final ToolCallContext context) {
        final BuildToolCalls.FormUser accepting = BuildToolCalls.user(Map.of("value", true));
        for (int round = 0; round < 20; round++) {
            final Map<String, Object> step = call(withArg("catch_all", Map.of("allow_unknown", "Kept as Unknown")),
                    accepting.context());
            if ("documented_step".equals(step.get("status"))) {
                return call(withArg(DocumentedTypes.ALIGNMENT_ARG, Map.of()), context);
            }
        }
        throw new AssertionError("The documented step was never reached");
    }

    // Confirms until the status given.
    private Map<String, Object> confirmUntil(final ToolCallContext context, final String status) {
        for (int round = 0; round < 20; round++) {
            final Map<String, Object> step = call(confirm(), context);
            if (status.equals(step.get("status"))) {
                return step;
            }
        }
        throw new AssertionError("Never " + status);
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

    private static Map<String, Object> registry(final List<SourceTypeRows.Row> rows) {
        final Map<String, Object> registry = new LinkedHashMap<>();
        registry.put("feed", FEED);
        registry.put("field", "src");
        final List<Map<String, Object>> rowMaps = new ArrayList<>();
        rows.forEach(row -> {
            final Map<String, Object> map = new LinkedHashMap<>(row.toMap());
            map.put("status", SourceTypeRegistry.TRANSLATED);
            rowMaps.add(map);
        });
        registry.put("rows", rowMaps);
        return ToolJson.loads(ToolJson.dumps(registry)) instanceof final Map<?, ?> copy
                ? castMap(copy)
                : registry;
    }

    // Purge once, logins and logouts: the sample of the feed's newest stream.
    private static String sample() {
        return kv("login", "u1") + kv("logout", "u1") + kv("login", "u2") + kv("purge", "u0") + kv("logout", "u2");
    }

    private static String kv(final String action, final String user) {
        return "time=2026-12-01T10:00:00Z action=" + action + " user=" + user + "\n";
    }

    private StroomBuildFacts stroomFacts() {
        return new StroomBuildFacts(null, world.records(), world.documentAccess, null, null, null, null, null, null,
                null, null, null, null);
    }

    private List<Map<String, Object>> notesDocs() {
        return world.guard().folderContents(BUILD).stream()
                .filter(doc -> FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES))
                .map(doc -> Map.<String, Object>of("type", doc.docRef().getType(), "name", doc.name(), "uuid",
                        doc.docRef().getUuid()))
                .toList();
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(final Map<?, ?> value) {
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


    // A user of Stroom AI's chat, answering each form by its message, the messages kept, and the tables shown above
    // the forms.
    private static final class Answering implements UserQuestions {

        private final Function<String, Map<String, Object>> answers;
        private final List<String> asked = new ArrayList<>();
        // What the chat showed, in order: each table as "table: <Markdown>", each form as "form: <message>".
        private final List<String> chat = new ArrayList<>();

        private Answering(final Function<String, Map<String, Object>> answers) {
            this.answers = answers;
        }

        private ToolCallContext context() {
            return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-2",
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
            chat.add("table: " + markdown);
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            asked.add(intro);
            chat.add("form: " + intro);
            // A form the test's answers don't fit (a set of event types, say) is accepted: its first option.
            final Map<String, Object> answer = new LinkedHashMap<>(answers.apply(intro));
            if (form.get("properties") instanceof final Map<?, ?> properties) {
                if (properties.get("choice") instanceof final Map<?, ?> choice
                    && choice.get("enum") instanceof final List<?> options && !options.contains(answer.get("choice"))) {
                    answer.put("choice", options.getFirst());
                }
                if (!properties.containsKey("choice") && answer.keySet().stream().noneMatch(properties::containsKey)) {
                    answer.put("value", true);
                }
            }
            return new ElicitResult(ElicitResult.Action.ACCEPT, answer);
        }
    }
}
