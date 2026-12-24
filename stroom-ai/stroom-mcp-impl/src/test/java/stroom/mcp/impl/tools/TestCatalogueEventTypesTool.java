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
import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.AiConfig;
import stroom.ai.impl.McpElicitations;
import stroom.ai.impl.tools.ChatPlace;
import stroom.ai.impl.tools.FeedDocNames;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolCallContext;
import stroom.ai.impl.tools.ToolCaller;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.catalogue.Catalogue;
import stroom.ai.impl.tools.catalogue.CatalogueSeed;
import stroom.ai.impl.tools.catalogue.EventType;
import stroom.ai.impl.tools.catalogue.TimelineRoles;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.generation.Condition;
import stroom.ai.impl.tools.processing.TranslationInputText;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.HeldSchemas;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.util.json.JsonUtil;

import io.modelcontextprotocol.spec.McpSchema.ElicitResult;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// `catalogue_event_types` (stroom-ai/DESIGN.md, Event type catalogue, Contracts): the evidence listed, proposals
/// applied by TypeId and checked against every record, the catalogue kept in the build's source notes, and the user
/// confirming it a set at a time in short forms, the catch-all last.
class TestCatalogueEventTypesTool {

    private static final String BUILD = "acme";
    // The source notes doc, linked as the chat opens it (no section: the doc opens at its top).
    private static final String NOTES_LINK = "[Source notes](?action=open-doc&docType=Documentation&docUuid=";
    private static final String TABLE_HEADER = "| Event type | Recognised by | Records | Translated as |";
    // The PEGA sample stream, and its operational records' logger.
    private static final long PEGA_STREAM = 9L;
    private static final String OPERATIONAL = "ops.Health";
    // Longer than the 90 seconds a table shown stays in view for its form.
    private static final long PAST_THE_WINDOW_MS = 91_000L;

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
    private final AtomicLong now = new AtomicLong(1_800_000_000_000L);
    private final CatalogueEventTypesTool tool = new CatalogueEventTypesTool(notesTool, sampleStreamTexts, consent,
            plan, builds, world::records, now::get);

    @BeforeEach
    void setUp() {
        Mockito.when(heldSchemas.eventVersions()).thenReturn(List.of("4.1.0"));
        Mockito.when(heldSchemas.eventSchema("4.1.0")).thenReturn(schema());
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample()), List.of()));
    }

    @Test
    void theProposalsSayAnUploadOrDownloadIsImportOrExportAndNotCopy() {
        // Without a guide read, an agent picked Send or Copy as the Action of file uploads and downloads; the
        // proposals' description is where each event type's action is chosen.
        final String proposals = tool.definition().parameters().properties().get("proposals").description();

        assertThat(proposals).contains("action (Import and Export are a file moved into or out of the system, an "
                                       + "upload or a download; Copy is duplicating within it)");
    }

    @Test
    void theEvidenceIsListedAndNothingEntersTheCatalogueByItself() {
        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        assertThat(listed).containsEntry("status", "listed");
        final Map<String, Object> evidence = map(listed.get("evidence"));
        assertThat(list(evidence.get("fields"))).extracting(field -> field.get("field")).contains("action")
                .doesNotContain("host", "level");
        assertThat(list(evidence.get("fields"))).filteredOn(field -> "action".equals(field.get("field")))
                .singleElement().satisfies(field -> assertThat(map(field.get("values"))).containsEntry("login", 8)
                        .containsEntry("purge", 1));
        assertThat(list(evidence.get("shapes"))).isNotEmpty()
                .allSatisfy(shape -> assertThat(shape).containsKeys("signature", "records"));
        assertThat(String.valueOf(evidence.get("examples"))).as("the rare record among the examples")
                .contains("action=purge");
        assertThat(list(evidence.get("seed"))).isNotEmpty()
                .allSatisfy(seeded -> assertThat(seeded).containsEntry("basis", "draft"));
        // The seed is evidence only: no catalogue yet, so the draft keeps its own rules.
        assertThat(SourceNotes.catalogue(notes())).isNull();
        assertThat(map(listed.get("catalogue")).get("event_types")).isEqualTo(List.of());
    }

    @Test
    void withNoStreamsNamedTheRecordsAreTheFewestSurveyedStreamsHoldingEveryShapeAsTheTranslationsAre() {
        // On an existing feed the catalogue and the translation both read the one recorded sample (RecordedSample),
        // not the survey's oldest 5 streams for one and the newest 5 for the other; and of a 24-hour sample of 1,000
        // streams, not the newest 5 but the fewest streams that hold every kind of event the survey found.
        final List<Object> examples = new ArrayList<>();
        for (final int stream : List.of(3, 9)) {
            examples.add(Map.of("text", "x", "location", Map.of("stream", stream, "part", 0, "record", 0)));
        }
        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("streams_read",
                List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), "shapes", Map.of(
                        "kv:action=login", Map.of("count", 2, "examples", examples),
                        "kv:action=logout", Map.of("count", 1, "locations", List.of(Map.of("stream", 9, "part", 0,
                                "record", 4), Map.of("stream", 6, "part", 0, "record", 1))),
                        "kv:action=lock", Map.of("count", 1, "locations", List.of(Map.of("stream", 9, "part", 0,
                                "record", 5))),
                        "kv:action=reset", Map.of("count", 1, "locations", List.of(Map.of("stream", 6, "part", 0,
                                "record", 7)))))));
        // Both read whole: a stream holds a kind of event only where it was read.
        Mockito.when(sampleStreamTexts.read(List.of(9L, 6L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", sample(), "stream 6", sample()), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD), plain());

        assertThat(listed).containsEntry("status", "listed");
        // 9 holds login, logout and lock, 6 reset: two streams, not the survey's ten.
        Mockito.verify(sampleStreamTexts).read(List.of(9L, 6L));
        assertThat(map(listed.get("sample_streams"))).containsEntry("streams", List.of(9, 6))
                .containsEntry("shapes_held", 4)
                .containsEntry("said", "2 stream(s) read for every one of the 4 kinds of event the survey found");
    }

    @Test
    void theSurveysCoverIsReadBeforeTheBuildsOwnNewestStreamsAndTheRareShapesPastTheBudgetFromTheirExamples() {
        // A build that made its own feed reads the survey's cover, not its own newest 5 streams, or the rare shapes
        // are never read: the survey's cover within the catalogue's reading budget, and the shapes past it read from a
        // few of their survey examples.
        facts.ownRaw = List.of(20L, 19L, 18L);
        facts.docs.add(FakeBuildFacts.doc("Feed", "f", "ACME-OWN"));
        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("feed", "ACME-OWN", "streams_read",
                List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), "shapes", Map.of(
                        "kv:action=login", Map.of("count", 9, "locations", List.of(Map.of("stream", 9, "part", 0,
                                "record", 0))),
                        "kv:action=logout", Map.of("count", 5, "locations", List.of(Map.of("stream", 9, "part", 0,
                                "record", 4))),
                        "kv:action=reset", Map.of("count", 1, "locations", List.of(Map.of("stream", 6, "part", 1,
                                "record", 7), Map.of("stream", 4, "part", 0, "record", 2)))))));
        // A stream costs 1 MB; the budget holds one.
        Mockito.when(sampleStreamTexts.costs()).thenReturn(costs(1_000_000L, 1_000_000L));
        Mockito.when(sampleStreamTexts.read(List.of(9L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", sample()), List.of()));
        Mockito.when(sampleStreamTexts.readExamples(Mockito.any(), Mockito.any(), Mockito.anyLong(), Mockito.any()))
                .thenReturn(new SampleStreamTexts.Examples(new SampleStreamTexts.Texts(Map.of("stream 6 part 1",
                        "time=2026-11-18T10:00:00Z action=reset user=bob\n"), List.of()), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD), plain());

        assertThat(listed).containsEntry("status", "listed");
        Mockito.verify(sampleStreamTexts).read(List.of(9L));
        // The examples within the catalogue's reading budget.
        Mockito.verify(sampleStreamTexts).readExamples(Mockito.eq(Map.of(6L, Map.of(1, Set.of(7L)), 4L, Map.of(0,
                Set.of(2L)))), Mockito.eq(List.of(List.of(6L, 1L, 7L), List.of(4L, 0L, 2L))), Mockito.eq(1_000_000L),
                Mockito.any());
        assertThat(map(listed.get("sample_streams"))).containsEntry("streams", List.of(9))
                .containsEntry("shapes_from_examples", 1)
                .containsEntry("said", "1 stream(s) read for 2 of the 3 kinds of event the survey found; 1 rarer "
                                       + "kind(s) read from their survey examples only (the catalogue's reading "
                                       + "budget, 1 MB, holds no more streams)");
        assertThat(String.valueOf(listed.get("evidence"))).as("the rare record read from its example")
                .contains("action=reset");
    }

    @ParameterizedTest
    @ValueSource(strings = {"stream 9", "stream 9 part 1"})
    void aRareKindsExampleFurtherInThanAStreamReadInPartIsReadWithIt(final String name) {
        // The example's text, named as the part read only to its share is, must not be dropped for the part's own
        // text, or the rare kind it was read for never reaches the evidence.
        final int part = name.endsWith("part 1")
                ? 1
                : 0;
        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("streams_read", List.of(9),
                "shapes", Map.of(
                        "kv:action=login", Map.of("count", 9, "locations", List.of(Map.of("stream", 9, "part", part,
                                "record", 0))),
                        "kv:action=reset", Map.of("count", 1, "locations", List.of(Map.of("stream", 9, "part", part,
                                "record", 40)))))));
        // Stream 9 read only to its share: its first 25 records, reset's at 40 past them.
        Mockito.when(sampleStreamTexts.read(List.of(9L))).thenReturn(new SampleStreamTexts.Texts(Map.of(name,
                sample()), List.of(), List.of(new SampleStreamTexts.Cut(name, 9L, part))));
        Mockito.when(sampleStreamTexts.readExamples(Mockito.any(), Mockito.any(), Mockito.anyLong(), Mockito.any()))
                .thenReturn(new SampleStreamTexts.Examples(new SampleStreamTexts.Texts(Map.of(name,
                        "time=2026-11-18T10:00:00Z action=reset user=bob\n"), List.of()), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD), plain());

        assertThat(listed).containsEntry("status", "listed");
        Mockito.verify(sampleStreamTexts).readExamples(Mockito.eq(Map.of(9L, Map.of(part, Set.of(40L)))),
                Mockito.any(), Mockito.anyLong(), Mockito.any());
        assertThat(list(map(listed.get("evidence")).get("fields")))
                .filteredOn(field -> "action".equals(field.get("field")))
                .singleElement().satisfies(field -> assertThat(map(field.get("values"))).containsEntry("reset", 1)
                        .containsEntry("login", 8));
        assertThat(String.valueOf(listed)).as("nothing said to be left out").doesNotContain("isn't read with it");
    }

    @Test
    void aRareKindsOnlyExampleIsReadBeforeTheCommonKindsExtrasFillTheExamplesAllowance() {
        // The examples are read breadth-first, the rarest kind first, so the allowance can't leave a rare kind with no
        // example while common kinds keep a second and third. Read in stream order, login's and logout's examples in
        // streams 1 and 2 would use the allowance before reset's only one, in stream 9.
        facts.ownRaw = List.of(20L);
        facts.docs.add(FakeBuildFacts.doc("Feed", "f", "ACME-OWN"));
        final List<Map<String, Object>> logins = new ArrayList<>();
        final List<Map<String, Object>> logouts = new ArrayList<>();
        for (final long stream : List.of(1L, 2L, 3L)) {
            logins.add(Map.of("stream", stream, "part", 0, "record", 0));
            logouts.add(Map.of("stream", stream, "part", 0, "record", 1));
        }
        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("feed", "ACME-OWN", "streams_read",
                List.of(1, 2, 3, 9, 20), "shapes", Map.of(
                        "kv:action=login", Map.of("count", 500, "locations", logins),
                        "kv:action=logout", Map.of("count", 400, "locations", logouts),
                        "kv:action=reset", Map.of("count", 1, "locations", List.of(Map.of("stream", 9, "part", 0,
                                "record", 0))),
                        "kv:action=export", Map.of("count", 50, "locations", List.of(Map.of("stream", 20, "part", 0,
                                "record", 0))),
                        "kv:action=import", Map.of("count", 50, "locations", List.of(Map.of("stream", 20, "part", 0,
                                "record", 1))),
                        "kv:action=purge", Map.of("count", 50, "locations", List.of(Map.of("stream", 20, "part", 0,
                                "record", 2)))))));
        final StreamReader reader = Mockito.mock(StreamReader.class);
        Mockito.when(reader.partCount(Mockito.anyLong())).thenReturn(1);
        for (final long stream : List.of(1L, 2L, 3L)) {
            Mockito.when(reader.splitRawEach(Mockito.eq(stream), Mockito.eq(0), Mockito.any(), Mockito.anyInt()))
                    .thenReturn(Map.of(0L, Map.of("records", List.of(record("login", stream))), 1L, Map.of(
                            "records", List.of(record("logof", stream)))));
        }
        Mockito.when(reader.splitRawEach(Mockito.eq(9L), Mockito.eq(0), Mockito.any(), Mockito.anyInt()))
                .thenReturn(Map.of(0L, Map.of("records", List.of(record("reset", 9L)))));
        Mockito.when(world.documentAccess.canViewData()).thenReturn(true);
        final SampleStreamTexts texts = Mockito.spy(new SampleStreamTexts(reader, world.documentAccess,
                AiConfig::new));
        // A stream costs the whole allowance: the cover reads stream 20 (three kinds), the rest from their examples.
        // Each example is 46 characters: the allowance of 140 holds three.
        Mockito.doReturn(costs(140L, 140L)).when(texts).costs();
        Mockito.doReturn(List.of()).when(texts).readingKey(Mockito.any());
        Mockito.doReturn(new SampleStreamTexts.Texts(Map.of("stream 20", sample()), List.of())).when(texts)
                .read(List.of(20L));
        final CatalogueEventTypesTool breadthFirst = new CatalogueEventTypesTool(notesTool, texts, consent, plan,
                builds, world::records, now::get);

        final Map<String, Object> listed = BuildToolCalls.json(ShownFirst.execute(breadthFirst, BuildToolCalls.call(
                ToolName.CATALOGUE_EVENT_TYPES.id(), JsonUtil.writeValueAsString(Map.of("build", BUILD), false)),
                plain()).text());

        assertThat(listed).containsEntry("status", "listed");
        // The rare kind's only example read, and one of each common kind (stream 20 holds 8 logins), their extras
        // cut. Read in stream order: two logins and a logout, and no reset.
        assertThat(list(map(listed.get("evidence")).get("fields")))
                .filteredOn(field -> "action".equals(field.get("field")))
                .singleElement().satisfies(field -> assertThat(map(field.get("values"))).containsEntry("reset", 1)
                        .containsEntry("login", 9)
                        .containsEntry("logof", 1));
        assertThat(map(listed.get("sample_streams"))).containsEntry("examples_cut", 4)
                .doesNotContainKey("kinds_without_examples");
    }

    // An example record of 46 characters.
    private static String record(final String action, final long stream) {
        return "time=2026-11-18T10:00:00Z action=" + action + " user=u" + stream;
    }

    @Test
    void everySampleStreamIsReadWithTheSentinelTheBuildRecorded() {
        // One sentinel per build: recorded as ␁ (a sample may hold ␀ in a value), and the build's
        // Data Splitter splits on ␁, as the pipeline's one reader writes it for every stream. Read alone, each of
        // these streams would get ␀, and the splitter would read none of their records.
        world.records().rememberSeparatorSentinels(BUILD, "ACME", Map.of(0x00, 0x2401));
        Mockito.when(sampleStreamTexts.read(List.of(7L, 8L))).thenReturn(new SampleStreamTexts.Texts(
                orderedTexts("stream 7", nulFields("alice"), "stream 8", nulFields("bob")), List.of()));
        final Map<String, Object> splitter = Map.of("kind", "delimited", "delimiter", "␁", "header",
                List.of("time", "user", "action", "place"));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7, 8), "splitter",
                splitter), plain());

        assertThat(listed).containsEntry("status", "listed");
        assertThat(list(map(listed.get("evidence")).get("fields")))
                .filteredOn(field -> "action".equals(field.get("field")))
                .singleElement().satisfies(field -> assertThat(map(field.get("values"))).containsEntry("LOGIN", 2)
                        .containsEntry("PAY RUN", 2).containsEntry("LOGOUT", 2));
    }

    private static String nulFields(final String user) {
        return String.join("\n",
                "2026-11-30 10:00:01\u0000" + user + " smith\u0000LOGIN\u0000Head office, floor 2",
                "2026-11-30 10:05:12\u0000" + user + " jones\u0000PAY RUN\u0000Batch #42 (approved)",
                "2026-11-30 10:07:40\u0000" + user + " white\u0000LOGOUT\u0000Head office, floor 2") + "\n";
    }

    private static Map<String, String> orderedTexts(final String k1, final String v1, final String k2,
                                                    final String v2) {
        final Map<String, String> texts = new LinkedHashMap<>();
        texts.put(k1, v1);
        texts.put(k2, v2);
        return texts;
    }

    @Test
    void aStreamsJsonLineHoldingAnEscapedStackTraceIsReadAsItIs() {
        // A JSON-lines feed whose part holds one record, its JSON text holding an escaped stack trace, which
        // survey_feed and fetch_events read fine, must not have every call refused "This starts as JSON but isn't
        // valid JSON": the stream's text isn't to be unescaped as if a model had escaped it twice.
        final String line = "{\"host\":\"vmss000009\",\"action\":\"login\",\"event\":\"{\\\"app\\\":"
                            + "\\\"APP:02.08.01\\\",\\\"stack\\\":\\\"app.a\\\\n\\\\tat b\\\\n\\\\tat "
                            + "c\\\"}\"}";
        Mockito.when(sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8 part 3", line), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(8)), plain());

        assertThat(listed).containsEntry("status", "listed");
    }

    // The one-line shapes stream text reaches the catalogue in: each holds literal
    // \n escapes of its own, which a model's text taken as escaped twice would have turned into line breaks.

    @Test
    void aStreamsCompactJsonArrayPartHoldingEscapedNewlinesIsReadAsItIs() {
        // A JSON array is sampled with its events rejoined on one line (JsonArrayStream).
        final String array = "[{\"action\":\"login\",\"msg\":\"a\\nb\\nc\"},{\"action\":\"logout\",\"msg\":"
                             + "\"x\\ty\\nz\"},{\"action\":\"login\",\"msg\":\"p\\nq\"}]";
        Mockito.when(sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", array), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(8)), plain());

        assertThat(actionValues(listed)).containsExactlyInAnyOrderEntriesOf(Map.of("login", 2, "logout", 1));
    }

    @Test
    void aTranslationInputDumpHoldingNewlinesIsReadAsItIs() {
        // The records at a translation's input are written as one line of JSON (TranslationInputText.of).
        final TranslationInputs inputs = Mockito.mock(TranslationInputs.class);
        final TranslationInputs.At at = new TranslationInputs.At("hand-pipeline", "translationFilter");
        Mockito.when(inputs.forBuild(BUILD)).thenReturn(Optional.of(at));
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            records.add(Map.of("action", i % 2 == 0
                    ? "login"
                    : "logout", "msg", "line one\nline two\n\tat " + i));
        }
        Mockito.when(inputs.texts(Mockito.any(), Mockito.eq(at), Mockito.eq(List.of(7L)), Mockito.anyInt()))
                .thenReturn(Map.of(7L, new TranslationInputText.Text(ToolJson.dumps(records),
                        TranslationInputText.Format.JSON, 1)));
        tool.setTranslationInputs(() -> inputs);

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        assertThat(actionValues(listed)).containsExactlyInAnyOrderEntriesOf(Map.of("login", 2, "logout", 2));
    }

    @Test
    void aStreamTextCutByTheScopeToOneRecordIsReadAsItIs() {
        // The scope's records written back (SourceTypeScope.written): one JSON line left, its escapes its own.
        Mockito.when(builds.scope(BUILD)).thenReturn(Optional.of(new SourceTypeScope(BUILD, "source", List.of(
                new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")), List.of("db"))));
        final String lines = """
                {"source":"web","action":"logout","msg":"x"}
                {"source":"db","action":"login","msg":"a\\nb\\n\\tat c \\"q\\""}
                {"source":"web","action":"logout","msg":"y"}
                """;
        Mockito.when(sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", lines), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(8)), plain());

        assertThat(actionValues(listed)).containsExactlyEntriesOf(Map.of("login", 1));
    }

    @Test
    void aConditionOnTheSourceTypeFieldAProposedEventTypeDoesNotNeedIsStrippedAndSaid() {
        // In a group of several source types, a condition (e.g. every event type Workload = X and Operation = Y, where
        // Operation alone identifies it) is stripped where the way's other conditions alone recognise the same records
        // of the group; kept where needed.
        Mockito.when(builds.scope(BUILD)).thenReturn(Optional.of(new SourceTypeScope(BUILD, "source", List.of(
                new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")), List.of("db", "web"))));
        Mockito.when(sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(Map.of("stream 8", """
                {"source":"db","action":"login","user":"a"}
                {"source":"db","action":"logout","user":"a"}
                {"source":"web","action":"logout","user":"b"}
                {"source":"web","action":"view","user":"b"}
                """), List.of()));
        final Map<String, Object> logon = withKeys(type("Authenticate-Logon", "Authenticate", "high", null),
                "action", "Logon", "recognised_by", List.of(Map.of("when", List.of(
                        Map.of("field", "source", "equals", "db"), Map.of("field", "action", "equals", "login")))));
        final Map<String, Object> logoff = withKeys(type("Authenticate-Logoff", "Authenticate", "high", null),
                "action", "Logoff", "recognised_by", List.of(Map.of("when", List.of(
                        Map.of("field", "source", "equals", "web"), Map.of("field", "action", "equals", "logout")))));

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(8), "proposals",
                List.of(logon, logoff)), plain());

        assertThat(checked).containsEntry("recorded", true);
        assertThat(list(checked.get("source_type_conditions_stripped"))).singleElement().asString()
                .startsWith("Authenticate-Logon: condition on source: the build's source type field, not needed");
        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventTypes()).filteredOn(type -> "Authenticate-Logon".equals(type.typeId()))
                .singleElement()
                .satisfies(type -> assertThat(type.recognisedBy().getFirst().when())
                        .extracting(Condition::field).containsExactly("action"));
        assertThat(kept.eventTypes()).filteredOn(type -> "Authenticate-Logoff".equals(type.typeId()))
                .singleElement()
                .satisfies(type -> assertThat(type.recognisedBy().getFirst().when())
                        .extracting(Condition::field).containsExactly("source", "action"));
        assertThat(String.valueOf(map(checked.get("check")).get("worth_a_look"))).contains("Authenticate-Logoff",
                "kept: needed in this group of 2 source types, as its other conditions alone recognise 1 more "
                + "records");
    }

    @Test
    void aStreamsOneLineKeyValuePartHoldingAWindowsPathIsOneRecord() {
        Mockito.when(sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", "action=login path=C:\\new\\temp\\notes user=bob"), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(8)), plain());

        assertThat(actionValues(listed)).containsExactlyEntriesOf(Map.of("login", 1));
        assertThat(String.valueOf(map(listed.get("evidence")).get("examples"))).contains("C:\\new\\temp\\notes");
    }

    @Test
    void aStreamsOneLineXmlPartHoldingAWindowsPathIsOneRecord() {
        Mockito.when(sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(Map.of("stream 8",
                "<Events><Event><action>login</action><path>C:\\new\\temp\\notes</path></Event><Event><action>"
                + "logout</action><path>D:\\next\\tab</path></Event></Events>"), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(8)), plain());

        assertThat(actionValues(listed)).containsExactlyInAnyOrderEntriesOf(Map.of("login", 1, "logout", 1));
        assertThat(String.valueOf(map(listed.get("evidence")).get("examples"))).contains("C:\\new\\temp\\notes");
    }

    @Test
    void aBuildCataloguesOnceItsSamplesAreSurveyed() {
        facts.ownRaw = List.of(7L);
        facts.docs.add(FakeBuildFacts.doc("Feed", "f", "ACME-OWN"));

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(7)), plain()))
                .contains("Survey first: survey_feed feed=ACME-OWN build=acme stream_ids=[7].");

        // The survey refused, nothing in the feed readable: catalogued from the samples, saying so.
        facts.unreadableSurveys.put("ACME-OWN", "stream 7 part 0: Unterminated string");
        assertThat((String) call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain()).get("survey"))
                .startsWith("survey_feed couldn't read the feed ('ACME-OWN': stream 7 part 0: Unterminated string)");

        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("feed", "ACME-OWN")));
        assertThat(call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain())).doesNotContainKey("survey")
                .containsEntry("status", "listed");
    }

    @Test
    void aBuildOfSeveralFeedsCataloguesOnceEachIsSurveyed() {
        // One feed surveyed and compare_feeds refused: the agent mustn't catalogue anyway, the other feed's records
        // never in the evidence.
        facts.sources = List.of("ACME-A", "ACME-B");
        facts.docs.add(FakeBuildFacts.doc("Documentation", "s-a", "ACME-A" + StroomBuildFacts.SURVEY));
        facts.surveysByFeed.put("ACME-A", Map.of("saturated", true, "format", "json lines"));
        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("feed", "ACME-A")));

        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(7)), plain()))
                .contains("Survey every feed first: survey_feed feed=ACME-B build=acme");

        facts.docs.add(FakeBuildFacts.doc("Documentation", "s-b", "ACME-B" + StroomBuildFacts.SURVEY));
        facts.surveysByFeed.put("ACME-B", Map.of("saturated", true, "format", "json lines"));
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(7)), plain()))
                .doesNotContain("Survey every feed first");
    }

    @Test
    void proposalsAreCheckedAgainstEveryRecordAndKeptInTheSourceNotes() {
        final Map<String, Object> checked = propose(List.of(
                withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon",
                        "actor", "user"),
                withKeys(type("Authenticate-Logoff", "Authenticate", "high", "logout"), "action", "Logoff"),
                type("Export-Report", "Export", "medium", "export"),
                type("Delete-Records", "Delete", "low", "purge")));

        assertThat(checked).containsEntry("status", "checked").containsEntry("recorded", true);
        final Map<String, Object> check = map(checked.get("check"));
        assertThat(map(check.get("counts"))).containsEntry("Authenticate-Logon", Map.of("records", 8, "by_way",
                List.of(8))).containsEntry("Delete-Records", Map.of("records", 1, "by_way", List.of(1)));
        assertThat(list(check.get("overlaps"))).isEmpty();
        assertThat(map(check.get("uncatalogued"))).containsEntry("records", 0);
        // No table for the user: only confirm=true's result carries it (otherwise the agent shows the check's table,
        // then the confirmation's is shown too).
        assertThat(checked).doesNotContainKey("table");
        assertThat(String.valueOf(checked)).doesNotContain("High-confidence event types",
                CatalogueSummary.BY_ACTION_HEADER);
        // Each with its timeline role, filled in from the schema's table.
        assertThat(map(checked.get("catalogue")).get("event_types")).isEqualTo(List.of(
                Map.of("type_id", "Authenticate-Logon", "title", "Authenticate Logon", "status", "proposed",
                        "timeline_role", "active"),
                Map.of("type_id", "Authenticate-Logoff", "title", "Authenticate Logoff", "status", "proposed",
                        "timeline_role", "idle"),
                Map.of("type_id", "Export-Report", "title", "Export Report", "status", "proposed",
                        "timeline_role", "action"),
                Map.of("type_id", "Delete-Records", "title", "Delete Records", "status", "proposed",
                        "timeline_role", "action")));
        assertThat(map(checked.get("catalogue"))).doesNotContainKey("timeline_roles_to_ask");

        // The source notes hold the catalogue (its JSON block) and its readable table, the catch-all's row last.
        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventTypes()).extracting(type -> type.typeId()).containsExactly("Authenticate-Logon",
                "Authenticate-Logoff", "Export-Report", "Delete-Records");
        assertThat(kept.catchAll().confirmed()).isFalse();
        final String doc = notesText();
        // Every row, how each is recognised in words and its records: the full table the summary refers to, each
        // type's placements typed (recorded row by row in the source notes).
        assertThat(doc).contains("## Event types", "### Authenticate", "### Delete", CatalogueTables.NOTES_HEADER,
                "| `Authenticate-Logon` Authenticate Logon | Test: Authenticate-Logon | action is login | 8 | "
                + "Authenticate Logon, who acted: user; typed: 'Logon' -> Action; user -> User/Id | proposed; high; "
                + "from the agent's knowledge |",
                "| `Delete-Records` Delete Records | Test: Delete-Records | action is purge | 1 | Delete; typed: user "
                + "-> Object/Id | proposed; low; from the agent's knowledge |");
        final List<String> rows = doc.lines().filter(line -> line.startsWith("| ")).toList();
        assertThat(rows.getLast()).startsWith("| `Unknown` Uncatalogued records | - | records no event type "
                                              + "recognises | 0 | Unknown events, their fields kept as Data |");
    }

    @Test
    void anActionWhereTheActionElementHasNoneIsLeftOutAndTheProposalRecorded() {
        // View, Send, Create and Move proposals given an Action mustn't be refused ("has no Action, so leave action
        // out"), every such proposal of the call, and sent again.
        final Map<String, Object> checked = propose(List.of(
                withKeys(type("Export-Report", "Export", "high", "export"), "action", "Export"),
                withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon")));

        assertThat(checked).containsEntry("recorded", true).doesNotContainKey("refused");
        assertThat(checked.get("actions_left_out")).isEqualTo(List.of("Export-Report: action 'Export' left out, "
                                                                      + "as EventDetail/Export has no Action (the "
                                                                      + "kind stays in type_id and description)"));
        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventType("Export-Report").action()).isNull();
        assertThat(kept.eventType("Authenticate-Logon").action()).isEqualTo("Logon");
    }

    @Test
    void anActionTheActionElementDoesntAllowIsStillRefused() {
        final Map<String, Object> refused = propose(List.of(withKeys(type("Authorise-Role", "Authorise", "high",
                "login"), "action", "Create")));

        assertThat(refused).containsEntry("recorded", false).doesNotContainKey("actions_left_out");
        assertThat(String.valueOf(refused.get("not_recorded"))).contains("EventDetail/Authorise/Action takes only");
    }

    @Test
    void anEventDetailOfDataBelowAnActionElementIsRefusedByItsTypeId() {
        // event_detail Network/Data is refused here, not recorded and refused only once the translation is built
        // (Data is no action element: the schema lets Network hold Data, and Data holds Data).
        final Map<String, Object> refused = propose(List.of(type("Network-Session", "Network/Data", "high",
                "login")));

        assertThat(refused).containsEntry("recorded", false);
        assertThat(String.valueOf(refused.get("not_recorded"))).contains("Network-Session",
                "'Network/Data' is not an EventDetail action element: Data holds values kept as Data, not what "
                + "happened. 'Network' needs its action below it: ");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).isEmpty();
    }

    @Test
    void placementsAreCheckedWithTheProposalsAndKeptInTheSourceNotesRowByRow() {
        // A field the records spell otherwise (e.g. affected) mustn't be accepted unchecked.
        final Map<String, Object> misspelt = propose(List.of(withKeys(type("Delete-Records", "Delete", "low",
                "purge"), "placements", List.of(Map.of("path", "Document/Title", "field", "objet")))));

        assertThat(misspelt).containsEntry("recorded", false);
        assertThat(String.valueOf(misspelt.get("not_recorded"))).contains("Nothing was recorded",
                "no record has the field objet (the records have object)");

        final Map<String, Object> wrongPath = propose(List.of(withKeys(type("Delete-Records", "Delete", "low",
                "purge"), "placements", List.of(Map.of("path", "Document/Heading", "field", "object")))));
        assertThat(wrongPath).containsEntry("recorded", false);
        assertThat(String.valueOf(wrongPath.get("not_recorded"))).contains("has no child 'Heading'");

        final Map<String, Object> placed = propose(List.of(withKeys(type("Delete-Records", "Delete", "low",
                "purge"), "placements", List.of(Map.of("path", "Document/Title", "field", "object")))));
        assertThat(placed).containsEntry("recorded", true);
        assertThat(map(map(map(placed.get("check")).get("typing")).get("Delete-Records")).get("fill"))
                .isEqualTo(Map.of("object", "1 of 1"));
        assertThat(SourceNotes.catalogue(notes()).eventType("Delete-Records").toJson().get("placements"))
                .isEqualTo(List.of(Map.of("path", "Document/Title", "field", "object")));
        assertThat(notesText()).contains("| Delete; typed: object -> Document/Title |");
    }

    @Test
    void theAgentIsAskedToAccountForEachDataFieldAndNothingIsRefused() {
        // Each Data field placed, or kept as Data with why, before the confirmation form; keeping one as Data a
        // first-class answer, worded neutrally, never refused.
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample().replace("object=rec-99", "object=rec-99 table=orders reason=retention "
                                                                     + "rows=40 owner=al days=90")), List.of()));
        final Map<String, Object> checked = propose(List.of(type("Delete-Records", "Delete", "low", "purge")));

        assertThat(checked).containsEntry("recorded", true);
        final Map<String, Object> typing = map(map(map(checked.get("check")).get("typing")).get("Delete-Records"));
        assertThat(typing).containsKey("to_account").doesNotContainKeys("worth_a_look", "could_type");
        final Map<String, Object> toAccount = map(typing.get("to_account"));
        assertThat(String.valueOf(toAccount.get("data"))).contains("table (1/1, e.g. 'orders')");
        // Its action element's children are said once for the check, and the objects' own leaves once after the
        // typing.
        assertThat(String.valueOf(toAccount.get("event_detail")))
                .isEqualTo("Delete (its elements: check.elements_by_detail.Delete)");
        final Map<String, Object> checkPart = map(checked.get("check"));
        assertThat(String.valueOf(map(checkPart.get("elements_by_detail")).get("Delete")))
                .contains("one of the objects ", "Outcome: Success{true|false}");
        assertThat(map(checkPart.get("objects_all"))).containsKeys("(every object)", "Object");
        assertThat(List.copyOf(checkPart.keySet())).containsSubsequence("elements_by_detail", "typing", "objects_all");
        assertThat(String.valueOf(checked.get("hint"))).contains("Data fields not yet accounted for in Delete-Records",
                "check.typing.<TypeId>.to_account", "Before confirm=true, account for each",
                // One test: the element that means it.
                "place it at the element that means it", "or keep it as Data, saying why",
                "kept_as_data: {\"<field>\": \"<why>\"}", "either is an answer, and nothing is refused for them",
                "Never put a value in an element that means something else (e.g. a setting's value in a "
                + "Description)", "a name/value list's pair by its name",
                "an old/new list's property by its name for an Update's Before and After, {\"path\": \"User/Name\", "
                + "\"change\": {",
                "E.g. catalogue_event_types proposals=[{\"op\": \"change\", \"type_id\": \"Delete-Records\", "
                + "\"placements\": [{\"path\": ").doesNotContain("should be typed", "home");

        // Kept as Data with why: accounted for, said by count, and no longer asked.
        final Map<String, Object> why = new LinkedHashMap<>();
        for (final String field : List.of("table", "reason", "rows", "owner", "days", "host", "level", "src",
                "time", "object")) {
            why.put(field, "the purge job's own detail: no element of Delete means it");
        }
        final Map<String, Object> kept = propose(List.of(withKeys(type("Delete-Records", "Delete", "low", "purge"),
                "op", "change", "kept_as_data", why)));
        assertThat(kept).containsEntry("recorded", true);
        final Map<String, Object> keptTyping = map(map(map(kept.get("check")).get("typing")).get("Delete-Records"));
        assertThat(keptTyping).doesNotContainKey("to_account");
        assertThat(String.valueOf(kept.get("hint"))).doesNotContain("not yet accounted for");
        assertThat(SourceNotes.catalogue(notes()).eventType("Delete-Records").keptAsData()).containsKeys("table",
                "days");
        // No table in the check's result; confirm=true's shows the set without the check's typing.
        assertThat(checked).doesNotContainKey("table");
        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true),
                user(McpAnswers.ACCEPT).context());
        assertThat(shown).containsEntry("status", "needs_showing");
        // The low one is worth a look, so no table by action: only the rows worth a look.
        assertThat(String.valueOf(shown.get("table"))).contains("#### Worth a look (1 low-confidence event type)")
                .contains("| Delete | `Delete-Records` Delete Records |").doesNotContain("could_type", "orders");
    }

    @Test
    void theChecksJudgeTheBuildsLatestMappingNotAFreshDraft() {
        // The typing judges the build's own mapping, not a fresh draft, or fields that mapping writes at elements of
        // their own are counted as Data.
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample().replace("object=rec-99", "object=rec-99 table=orders reason=retention "
                                                                     + "rows=40 owner=al days=90")), List.of()));
        final Map<String, Object> fresh = map(map(map(propose(List.of(type("Delete-Records", "Delete", "low",
                "purge"))).get("check")).get("typing")).get("Delete-Records"));
        Mockito.when(builds.latestMapping(Mockito.any(), Mockito.eq(BUILD))).thenReturn(Optional.of(Map.of(
                "input", "data_splitter", "common", List.of(Map.of("path", "EventTime/TimeCreated", "field", "time"),
                        Map.of("path", "EventSource/User/Id", "field", "user"),
                        Map.of("path", "EventSource/Device/HostName", "field", "host"),
                        Map.of("path", "EventSource/Client/IPAddress", "field", "src"),
                        Map.of("path", "EventDetail/Classification/Text", "field", "level")),
                "events", List.of(Map.of("name", "purge", "when", List.of(Map.of("field",
                        "action", "equals", "purge")), "fields", List.of(
                        Map.of("path", "EventDetail/TypeId", "value", "Delete-Records"),
                        Map.of("path", "EventDetail/Delete/Document/Title", "field", "table"),
                        Map.of("path", "EventDetail/Delete/Document/Description", "field", "reason"),
                        Map.of("path", "EventSource/User/Name", "field", "owner"),
                        Map.of("path", "EventDetail/Delete/Data", "data_name", "days", "field", "days")))))));

        // Sent again as a change (an add of a TypeId the catalogue holds is refused before any record is read).
        final Map<String, Object> built = map(map(map(propose(List.of(withKeys(type("Delete-Records", "Delete", "low",
                "purge"), "op", "change"))).get("check")).get("typing")).get("Delete-Records"));

        assertThat(fresh.get("data")).as("the fresh draft's").isNotEqualTo(built.get("data"));
        // table, reason and owner typed by the build's rule; days still Data.
        assertThat(List.of(built.get("typed"), built.get("data"))).as("fresh: " + fresh).isEqualTo(List.of(
                ((Number) fresh.get("typed")).intValue() + 3, ((Number) fresh.get("data")).intValue() - 3));
    }

    @Test
    void aCheckWithNoModelToAskSaysItsSideChecksWerentRun() {
        // Over /mcp a client that doesn't offer MCP sampling leaves Stroom no model: the look, the review and the
        // vetting finding nothing would otherwise read as nothing to find.
        final ModelSideCalls none = new ModelSideCalls() {
            @Override
            public boolean available() {
                return false;
            }

            @Override
            public String via() {
                return "A test client doesn't offer MCP sampling, and Stroom has no model on /mcp";
            }

            @Override
            public Answer ask(final Question question) {
                throw new SideCallException(via());
            }
        };
        final Map<String, Object> proposal = Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));

        final Map<String, Object> unasked = call(proposal, withSideCalls(none));
        final Map<String, Object> asked = call(Map.of("build", BUILD, "stream_ids", List.of(7)),
                withSideCalls(new AnsweringSideCalls("a model", question -> "{}")));

        assertThat(String.valueOf(unasked.get(CatalogueEventTypesTool.SIDE_CHECKS_NOT_RUN)))
                .startsWith("The review, the focused look and the vetting of suggested placements weren't run: "
                            + "A test client doesn't offer MCP sampling")
                .contains("yours alone to place or keep as Data with why");
        assertThat(asked).doesNotContainKey(CatalogueEventTypesTool.SIDE_CHECKS_NOT_RUN);
    }

    @Test
    void aFieldTheFeedsCommonModuleReadsIsNotDataLeftToAccountFor() {
        // A source type group's own mapping holds only its own common entries (read back from its XSLT, say, in a
        // build started from the group's pipeline): the event time its feed's common module reads is no Data.
        Mockito.when(builds.latestMapping(Mockito.any(), Mockito.eq(BUILD))).thenReturn(Optional.of(Map.of(
                "input", "data_splitter", "common", List.of(Map.of("path", "EventSource/User/Id", "field", "user")),
                "events", List.of(Map.of("name", "purge", "when", List.of(Map.of("field", "action", "equals",
                        "purge")), "fields", List.of(Map.of("path", "EventDetail/TypeId", "value",
                        "Delete-Records")))))));
        final List<Object> before = toAccount(propose(List.of(type("Delete-Records", "Delete", "low", "purge"))));
        final SourceTypeGroups groups = Mockito.mock(SourceTypeGroups.class);
        Mockito.when(groups.commonModuleFields(BUILD)).thenReturn(Set.of("time"));
        tool.setSourceTypeGroups(() -> groups);

        final List<Object> after = toAccount(propose(List.of(withKeys(type("Delete-Records", "Delete", "low",
                "purge"), "op", "change"))));

        assertThat(before).anySatisfy(line -> assertThat(String.valueOf(line)).startsWith("time ("));
        assertThat(after).noneSatisfy(line -> assertThat(String.valueOf(line)).startsWith("time ("));
    }

    // The Data fields Delete-Records is to account for, as the check says them.
    private static List<Object> toAccount(final Map<String, Object> result) {
        final Map<String, Object> typing = map(map(map(result.get("check")).get("typing")).get("Delete-Records"));
        return typing.get("to_account") instanceof final Map<?, ?> toAccount
                ? List.copyOf((List<?>) toAccount.get("data"))
                : List.of();
    }

    @Test
    void aSetLeavingAnElementTheSchemaRequiresEmptyIsNotPutToTheUserUntilPlaced() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                withKeys(type("Delete-Records", "Delete", "low", "purge"), "placements", List.of())));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);

        // The high set, whose event types place what the schema requires, is put to the user as before.
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context()))
                .containsEntry("status", "needs_showing");
        final Map<String, Object> afterHigh = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(afterHigh).containsEntry("status", "needs_placements")
                .containsEntry("confirmed_now", List.of("Authenticate-Logon"));
        assertThat(String.valueOf(afterHigh.get("unplaced"))).contains("EventDetail/Delete needs one of");

        // The low set waits: refused naming the element, and nothing shown to the user.
        final int shown = user.shown().size();
        assertThat(text(Map.of("build", BUILD, "confirm", true), user.context()))
                .startsWith("Not put to the user").contains("event type Delete-Records: EventDetail/Delete needs "
                                                             + "one of", "give a placement");
        assertThat(user.shown()).hasSize(shown);

        propose(List.of(Map.of("op", "change", "type_id", "Delete-Records", "placements",
                List.of(Map.of("path", "Document/Id", "field", "object")))));
        confirmAll(user);
        assertThat(SourceNotes.catalogue(notes()).eventType("Delete-Records").confirmed()).isTrue();
    }

    @Test
    void proposalsAddChangeAndRemoveByTypeIdAndAChangeIsTheAgentsAgain() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Export-Report", "Export", "high", "export")));
        confirmAll();

        final Map<String, Object> changed = propose(List.of(
                Map.of("op", "change", "type_id", "Export-Report", "description", "A report exported"),
                Map.of("op", "remove", "type_id", "Authenticate-Logon")));

        assertThat(changed).containsEntry("recorded", true);
        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventTypes()).singleElement().satisfies(type -> {
            assertThat(type.typeId()).isEqualTo("Export-Report");
            assertThat(type.description()).isEqualTo("A report exported");
            // Kept as it was otherwise; changed, the user confirms it again.
            assertThat(type.eventDetail()).isEqualTo("Export");
            assertThat(type.confirmed()).isFalse();
        });
        // What the catch-all takes has changed: it is put to the user again.
        assertThat(kept.catchAll().confirmed()).isFalse();
    }

    @Test
    void aChangeDroppingWaysAnEventTypeWasRecognisedBySaysSo() {
        // A change's recognised_by replaces the list (by design), so an agent sending one new way would drop the
        // others without knowing it.
        final Map<String, Object> sessions = withKeys(type("Authenticate-Session", "Authenticate", "high", null),
                "recognised_by", List.of(way("login"), way("logout"), way("export")));
        propose(List.of(sessions));

        final Map<String, Object> changed = propose(List.of(Map.of("op", "change", "type_id",
                "Authenticate-Session", "recognised_by", List.of(way("login")))));
        final Map<String, Object> kept = propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Session",
                "recognised_by", List.of(way("login"), way("logout")), "description", "Sessions")));

        assertThat(changed).containsEntry("recorded", true);
        assertThat((List<?>) changed.get("ways_dropped")).singleElement().asString()
                .startsWith("Authenticate-Session: 2 of its 3 ways dropped by this change (send them in "
                            + "recognised_by to keep them): ")
                .contains("logout", "export");
        // Ways only added, and a change not giving recognised_by: nothing said.
        assertThat(kept).doesNotContainKey("ways_dropped");
        assertThat(propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Session", "description",
                "Logons")))).doesNotContainKey("ways_dropped");
    }

    // A way recognising records by their action's value.
    private static Map<String, Object> way(final String action) {
        return Map.of("when", List.of(Map.of("field", "action", "equals", action)), "names", List.of());
    }

    @Test
    void timelineRolesAreFilledFromTheSchemaAndTheRestProposedByTheAgent() {
        // Logon and Export are settled by the schema's table; an Authenticate Action it doesn't name isn't.
        propose(List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"),
                withKeys(type("Authenticate-Other", "Authenticate", "high", "logout"), "action", "Other"),
                type("Export-Report", "Export", "high", "export")));

        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventType("Authenticate-Logon").timelineRole()).isEqualTo("active");
        assertThat(kept.eventType("Authenticate-Logon").timelineRoleFrom()).isEqualTo("schema");
        assertThat(kept.eventType("Export-Report").timelineRole()).isEqualTo("action");
        assertThat(kept.eventType("Authenticate-Other").timelineRole()).isNull();
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(map(shown.get("catalogue"))).containsEntry("timeline_roles_to_ask",
                List.of("Authenticate-Other"));
        // None proposed yet: the agent is asked to propose one, with the role names, which are for it only.
        assertThat(map(shown.get("catalogue"))).containsEntry("timeline_roles_to_propose",
                List.of("Authenticate-Other")).containsEntry("timeline_roles_hint", TimelineRoles.agentHint());
        // The set's table holds no roles (they are shown before their own form, once the set is accepted, and only
        // where some are proposed).
        assertThat(String.valueOf(shown.get("table"))).doesNotContain("Proposed timeline role")
                .doesNotContain("Timeline roles from the schema");

        // The agent's proposal: kept as proposed, the schema's never put back over it, until the user answers.
        propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Other", "timeline_role", "focus"),
                Map.of("op", "change", "type_id", "Export-Report", "event_detail", "Authenticate", "action",
                        "ScreenLock")));

        final Catalogue answered = SourceNotes.catalogue(notes());
        assertThat(answered.eventType("Authenticate-Other").timelineRole()).isEqualTo("focus");
        assertThat(answered.eventType("Authenticate-Other").timelineRoleFrom()).isEqualTo("proposed");
        // An element and Action changed: its schema role follows them.
        assertThat(answered.eventType("Export-Report").timelineRole()).isEqualTo("idle");
        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true), user.context());
        // Every role proposed: the agent is told only what takes ignore, over the schema's role too.
        assertThat(map(again.get("catalogue"))).containsEntry("timeline_roles_to_ask", List.of("Authenticate-Other"))
                .doesNotContainKey("timeline_roles_to_propose")
                .containsEntry("timeline_roles_hint", TimelineRoles.NOT_A_USERS_ACTIVITY);
        assertThat(String.valueOf(again.get("table"))).doesNotContain("window gaining focus");
    }

    @Test
    void theAgentIsToldWhatTakesIgnoreWhereTheSchemaSettlesEveryRole() {
        // Told what takes ignore, or alerts and operational noise are all left as actions.
        final Map<String, Object> checked = propose(List.of(type("Export-Report", "Export", "high", "export")));

        assertThat(map(checked.get("catalogue"))).doesNotContainKey("timeline_roles_to_ask")
                .containsEntry("timeline_roles_hint", TimelineRoles.NOT_A_USERS_ACTIVITY);
    }

    @Test
    void ignoreProposedOverTheSchemasRoleIsShownAndAskedAsAnyProposedRole() {
        propose(List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"),
                type("Export-Report", "Export", "high", "export")));
        final Map<String, Object> ignored = propose(List.of(Map.of("op", "change", "type_id", "Export-Report",
                "timeline_role", "ignore")));
        assertThat(ignored).containsEntry("recorded", true);
        assertThat(SourceNotes.catalogue(notes()).eventType("Export-Report").timelineRoleFrom())
                .isEqualTo("proposed");
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "Accept the proposed roles"));

        call(Map.of("build", BUILD, "confirm", true), user.context());
        final Map<String, Object> roles = call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(String.valueOf(roles.get("table"))).contains("| Export-Report | not shown on the timeline |");
        final Catalogue confirmed = SourceNotes.catalogue(notes());
        assertThat(confirmed.eventType("Export-Report").timelineRole()).isEqualTo("ignore");
        assertThat(confirmed.eventType("Export-Report").timelineRoleFrom()).isEqualTo("given");
        assertThat(confirmed.eventType("Authenticate-Logon").timelineRoleFrom()).isEqualTo("schema");
        assertThat(TimelineRoles.byTypeId(confirmed)).containsKey("Export-Report");
    }

    @Test
    void theSetsFormAsksOnlyItsAcceptanceAndTheProposedRolesFollowInTheirOwnForm() {
        // The roles question in the set's form would make Stroom AI's chat show a plain form, "Accept all N event
        // types" a bare text box; so the roles are shown and asked once the set is accepted.
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "Accept the proposed roles"));
        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(String.valueOf(shown.get("table"))).doesNotContain("Proposed timeline role");

        final Map<String, Object> roles = call(Map.of("build", BUILD, "confirm", true), user.context());

        // The set's form: the suggested acceptance, a button in Stroom AI's chat, and another answer showing a box for
        // the user's own.
        assertThat(map(user.schemas().getFirst().get("properties"))).containsOnlyKeys("amendments",
                "amendments" + Consent.TYPED_SUFFIX);
        // Its box's example names an event type of the set shown (not, say, "Rename Send-Send to Send-Mail", an event
        // type no table showed).
        assertThat(map(map(user.schemas().getFirst().get("properties")).get("amendments" + Consent.TYPED_SUFFIX)))
                .containsEntry("x-stroom-placeholder", "Leave out Authenticate-Logon (your changes)");
        assertThat(String.valueOf(shown.get("table"))).contains("Authenticate-Logon");
        // Accepted, the set waits for the roles' answer: the roles table to show, nothing confirmed yet.
        assertThat(roles).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(roles.get("table"))).isEqualTo("| Event type | Proposed timeline role |\n"
                                                                 + "| --- | --- |\n"
                                                                 + "| Authenticate-Other | window gaining focus |");
        assertThat(String.valueOf(roles.get("hint"))).contains("accepted", "confirm=true");
        assertThat(map(roles.get("next"))).containsEntry("step", "catalogue");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Other").confirmed()).isFalse();
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").confirmed()).isFalse();

        final Map<String, Object> confirmedNow = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(user.schemas()).hasSize(2);
        final Map<String, Object> schema = user.schemas().get(1);
        assertThat(map(schema.get("properties"))).containsOnlyKeys("timeline_roles",
                "timeline_roles" + Consent.TYPED_SUFFIX);
        final Map<String, Object> question = map(map(schema.get("properties")).get("timeline_roles"));
        // Buttons in Stroom AI's chat, the last showing a box: the answers suggested, no drop-down.
        assertThat(question).containsEntry("title", "Timeline roles for the event types above?")
                .containsEntry("type", "string")
                .doesNotContainKey("enum")
                .doesNotContainKey("default");
        assertThat(FormFields.offered(question)).containsExactly("Accept the proposed roles",
                "Leave them for the timeline to decide", "Change them");
        // No default: the user must pick.
        assertThat(JsonValues.strings(schema.get("required"))).containsExactly("timeline_roles");
        // Short plain text, the table in the chat.
        assertThat(user.shown().get(1)).doesNotContain("|", "**");
        // Accepted: the set confirmed with its proposed role the user's.
        assertThat(confirmedNow).containsEntry("confirmed_now", List.of("Authenticate-Logon", "Authenticate-Other"));
        final Catalogue confirmed = SourceNotes.catalogue(notes());
        assertThat(confirmed.eventType("Authenticate-Other").timelineRoleFrom()).isEqualTo("given");
        assertThat(confirmed.eventType("Authenticate-Other").confirmed()).isTrue();
        assertThat(confirmed.eventType("Authenticate-Logon").confirmed()).isTrue();
    }

    @Test
    void theRolesTableIsShownAgainBeforeItsFormOnceTheSetChanges() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "Accept the proposed roles"));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        // A change after the set was accepted: the set is put to the user again, from its table.
        propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Other", "title", "Session switch")));
        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(again).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(again.get("table"))).contains("Session switch")
                .doesNotContain("Proposed timeline role");
        assertThat(user.schemas()).hasSize(1);
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Other").confirmed()).isFalse();
    }

    @Test
    void aFormAnsweredWithoutTheRolesQuestionAcceptsNoRole() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> unanswered = call(Map.of("build", BUILD, "confirm", true), user.context());

        // No default: a client not keeping to the required question accepts nothing.
        assertThat(unanswered).containsEntry("status", "needs_confirmation")
                .containsEntry("amendments", "They didn't answer the timeline roles question: ask them");
        final Catalogue confirmed = SourceNotes.catalogue(notes());
        assertThat(confirmed.eventType("Authenticate-Other").timelineRoleFrom()).isNotEqualTo("given");
        assertThat(confirmed.eventType("Authenticate-Other").confirmed()).isFalse();
    }

    @Test
    void leavingTheProposedRolesClearsThemForTheTimelineToDecide() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "Leave them for the timeline to decide"));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Catalogue confirmed = SourceNotes.catalogue(notes());
        assertThat(confirmed.eventType("Authenticate-Other").timelineRole()).isNull();
        assertThat(confirmed.eventType("Authenticate-Other").confirmed()).isTrue();
    }

    @Test
    void amendmentsTypedInTheSetsFormGoBackBeforeAnyRolesForm() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("amendments", "The switch is not shown on the timeline"));
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> amended = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(amended).containsEntry("status", "needs_confirmation")
                .containsEntry("amendments", "The switch is not shown on the timeline");
        assertThat(user.schemas()).singleElement().satisfies(schema -> assertThat(map(schema.get("properties")))
                .containsOnlyKeys("amendments", "amendments" + Consent.TYPED_SUFFIX));
        // The agent turns their words into roles: told the names here.
        assertThat(String.valueOf(amended.get("hint"))).contains(TimelineRoles.roleNames());
        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventType("Authenticate-Other").confirmed()).isFalse();
        assertThat(kept.eventType("Authenticate-Other").timelineRoleFrom()).isEqualTo("proposed");
    }

    // An agent may mark roles as the user's (role_said_by_user) after the user has accepted the set's roles, one
    // overriding the schema's Logon role: the mark is taken only while the user's latest answer on the set is
    // "Change them".
    @Test
    void aRoleIsTakenAsTheUsersOnlyAfterTheyChoseToChangeTheRoles() {
        proposeSwitchWithFocus();
        final Map<String, Object> logonAsSession = Map.of("op", "change", "type_id", "Authenticate-Logon",
                "timeline_role", "period_start", "timeline_period", "remote_session", "role_said_by_user", true);

        final Map<String, Object> unasked = propose(List.of(logonAsSession));

        assertThat(String.valueOf(unasked.get("refused"))).contains("role_said_by_user is for a role the user asked "
                                                                   + "for", "Change them");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").timelineRoleFrom())
                .isEqualTo("schema");

        // They choose to change the roles (saying in the chat the logon starts a remote session): the agent's mark
        // is taken.
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "Change them"));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());
        final Map<String, Object> asked = propose(List.of(logonAsSession));

        assertThat(asked).containsEntry("recorded", true);
        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventType("Authenticate-Logon").timelineRole()).isEqualTo("period_start");
        assertThat(kept.eventType("Authenticate-Logon").timelineRoleFrom()).isEqualTo("proposed");
    }

    @Test
    void changingTheProposedRolesWithNoWordsTellsTheAgentToAskThem() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "Change them"));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> amended = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(amended).containsEntry("status", "needs_confirmation")
                .containsEntry("amendments", "Change the proposed timeline roles (they didn't say how: ask them)");
        assertThat(String.valueOf(amended.get("hint"))).contains(TimelineRoles.roleNames());
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Other").confirmed()).isFalse();
    }

    // Words typed in the roles form's box are the user's role changes, in their words, as "Change them" with the
    // words said.
    @Test
    void wordsTypedInTheRolesBoxGoBackAsTheUsersRoleChanges() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "The switch starts a remote session"));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> amended = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(amended).containsEntry("status", "needs_confirmation")
                .containsEntry("amendments", "The switch starts a remote session");
        assertThat(String.valueOf(amended.get("hint"))).contains("timeline roles form", TimelineRoles.roleNames());
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Other").confirmed()).isFalse();
        // They chose to change the roles: a role the schema settles may be proposed as theirs.
        final Map<String, Object> asked = propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Logon",
                "timeline_role", "period_start", "timeline_period", "remote_session", "role_said_by_user", true)));
        assertThat(asked).containsEntry("recorded", true);
    }

    // A client may show the roles form's answers as no buttons, the user typing their acceptance; taken for role
    // changes, the roles would be asked again and again and never confirmed. So a typed acceptance is read as
    // accepting the proposed roles, as the set's form reads one.
    @ParameterizedTest
    @ValueSource(strings = {"As proposed in the table above.", "Use the timeline roles proposed in the table above.",
            "accept the proposed roles please"})
    void anAcceptanceTypedInTheRolesBoxAcceptsTheProposedRoles(final String typed) {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", typed));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> confirmedNow = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(confirmedNow).as("typed: %s", typed).doesNotContainEntry("status", "needs_confirmation")
                .containsEntry("confirmed_now", List.of("Authenticate-Logon", "Authenticate-Other"));
        final Catalogue confirmed = SourceNotes.catalogue(notes());
        assertThat(confirmed.eventType("Authenticate-Other").timelineRole()).isEqualTo("focus");
        assertThat(confirmed.eventType("Authenticate-Other").timelineRoleFrom()).isEqualTo("given");
        assertThat(confirmed.eventType("Authenticate-Other").confirmed()).isTrue();
    }

    // A client may show no buttons, and a roles form's message naming only the roles leaves the user to type, say,
    // "Unknown": the message says how to accept, as the set's does.
    @Test
    void theRolesFormsMessageSaysItsAnswers() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "Accept the proposed roles"));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> confirmedNow = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(user.shown()).hasSize(2);
        assertThat(user.shown().get(1)).isEqualTo("Accept the proposed roles in the table above, leave them for the "
                                                  + "timeline to decide, or type your changes");
        assertThat(confirmedNow).containsEntry("confirmed_now", List.of("Authenticate-Logon", "Authenticate-Other"));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Other").timelineRoleFrom())
                .isEqualTo("given");
    }

    @Test
    void aRoleChangeTypedInTheRolesBoxIsNotAskedAgain() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser user = user(Map.of("timeline_roles", "Authenticate-Other is not shown"));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> amended = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(user.shown()).hasSize(2);
        assertThat(amended).containsEntry("status", "needs_confirmation")
                .containsEntry("amendments", "Authenticate-Other is not shown");
    }

    // Once the set is accepted, a change of its timeline roles alone asks only the roles again; the set is recorded
    // with their answer.
    @Test
    void aRolesOnlyChangeAfterTheSetIsAcceptedAsksOnlyTheRolesAgain() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser changing = user(Map.of("timeline_roles", "The switch starts a remote session"));
        call(Map.of("build", BUILD, "confirm", true), changing.context());
        call(Map.of("build", BUILD, "confirm", true), changing.context());
        call(Map.of("build", BUILD, "confirm", true), changing.context());
        propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Other", "timeline_role", "period_start",
                "timeline_period", "remote_session")));
        final BuildToolCalls.FormUser accepting = user(Map.of("timeline_roles", "Accept the proposed roles"));

        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true), accepting.context());

        // The roles table shown again, not the set's: its acceptance stands.
        assertThat(again).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(again.get("table"))).startsWith("| Event type | Proposed timeline role |")
                .contains("| Authenticate-Other |");
        assertThat(accepting.schemas()).isEmpty();
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Other").confirmed()).isFalse();

        final Map<String, Object> confirmedNow = call(Map.of("build", BUILD, "confirm", true), accepting.context());

        // Only the roles form asked; the set recorded with its answer.
        assertThat(accepting.schemas()).singleElement().satisfies(schema -> assertThat(map(schema.get(
                "properties"))).containsOnlyKeys("timeline_roles", "timeline_roles" + Consent.TYPED_SUFFIX));
        assertThat(confirmedNow).containsEntry("confirmed_now", List.of("Authenticate-Logon", "Authenticate-Other"));
        final Catalogue confirmed = SourceNotes.catalogue(notes());
        assertThat(confirmed.eventType("Authenticate-Other").timelineRole()).isEqualTo("period_start");
        assertThat(confirmed.eventType("Authenticate-Other").timelineRoleFrom()).isEqualTo("given");
        assertThat(confirmed.eventType("Authenticate-Other").confirmed()).isTrue();
        assertThat(confirmed.eventType("Authenticate-Logon").confirmed()).isTrue();
    }

    // A change to more than the timeline roles after the set is accepted puts the set to the user again, from its own
    // table and form.
    @Test
    void aChangeBeyondTheRolesAfterTheSetIsAcceptedPutsTheSetAgain() {
        proposeSwitchWithFocus();
        final BuildToolCalls.FormUser changing = user(Map.of("timeline_roles", "The switch starts a remote session"));
        call(Map.of("build", BUILD, "confirm", true), changing.context());
        call(Map.of("build", BUILD, "confirm", true), changing.context());
        call(Map.of("build", BUILD, "confirm", true), changing.context());
        propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Other", "timeline_role", "ignore",
                "title", "Session switch")));
        final BuildToolCalls.FormUser accepting = user(Map.of("timeline_roles", "Accept the proposed roles"));

        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true), accepting.context());
        call(Map.of("build", BUILD, "confirm", true), accepting.context());

        assertThat(again).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(again.get("table"))).contains("Session switch")
                .doesNotContain("Proposed timeline role");
        // The set's own form asked again.
        assertThat(accepting.schemas()).singleElement().satisfies(schema -> assertThat(map(schema.get(
                "properties"))).containsOnlyKeys("amendments", "amendments" + Consent.TYPED_SUFFIX));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Other").confirmed()).isFalse();
    }

    @Test
    void aSetWhoseRolesTheSchemaSettlesAsksNoRoles() {
        propose(List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true), user.context());

        call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(String.valueOf(shown.get("table"))).doesNotContain("timeline role");
        assertThat(user.schemas()).singleElement().satisfies(schema -> assertThat(map(schema.get("properties")))
                .containsOnlyKeys("amendments", "amendments" + Consent.TYPED_SUFFIX));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").confirmed()).isTrue();
    }

    @Test
    void withoutFormsTheRolesAnswerComesBackWithTheReviewId() {
        proposeSwitchWithFocus();
        final Map<String, Object> review = call(Map.of("build", BUILD, "confirm", true), plain());
        assertThat(review).containsEntry("status", "needs_review");
        assertThat(String.valueOf(review.get("table"))).contains("| Authenticate-Other | window gaining focus |");
        assertThat(String.valueOf(review.get("hint"))).contains("timeline_roles=accept or leave");

        // Reviewed, with no roles answer: nothing confirmed.
        assertThat(text(Map.of("build", BUILD, "confirm", true, "reviewed", review.get("review_id")), plain()))
                .contains("timeline roles need the user's answer");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Other").confirmed()).isFalse();

        call(Map.of("build", BUILD, "confirm", true, "reviewed", review.get("review_id"), "timeline_roles", "accept"),
                plain());
        final Catalogue confirmed = SourceNotes.catalogue(notes());
        assertThat(confirmed.eventType("Authenticate-Other").confirmed()).isTrue();
        assertThat(confirmed.eventType("Authenticate-Other").timelineRoleFrom()).isEqualTo("given");
    }

    // A logon the schema settles and a switch it doesn't, the agent proposing a focus for the switch.
    private void proposeSwitchWithFocus() {
        propose(List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"),
                withKeys(type("Authenticate-Other", "Authenticate", "high", "logout"), "action", "Other",
                        "timeline_role", "focus")));
    }

    @Test
    void aPreProcessedTranslationDescribedInPlaceIsCheckedAtItsInput() {
        // The raw records hold no kind; the pre-processor before the translation writes it (the catalogue's
        // conditions are checked where the translation reads its records).
        final TranslationInputs inputs = Mockito.mock(TranslationInputs.class);
        final TranslationInputs.At at = new TranslationInputs.At("hand-pipeline", "translationFilter");
        Mockito.when(inputs.forBuild(BUILD)).thenReturn(Optional.of(at));
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            records.add(Map.of("op", "OP" + i % 2, "kind", i % 2 == 0
                    ? "signin"
                    : "signout", "user", "user" + i));
        }
        Mockito.when(inputs.texts(Mockito.any(), Mockito.eq(at), Mockito.eq(List.of(7L)), Mockito.anyInt()))
                .thenReturn(Map.of(7L, new TranslationInputText.Text(ToolJson.dumps(records),
                        TranslationInputText.Format.JSON, 1)));
        tool.setTranslationInputs(() -> inputs);

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "reading",
                Map.of("input", "json"), "proposals", List.of(Map.of("op", "add", "type_id", "Sign-In", "title",
                        "Sign in", "description", "A user signed in", "event_detail", "Authenticate", "basis",
                        "agent_knowledge", "confidence", "high", "recognised_by", List.of(Map.of("when",
                                List.of(Map.of("field", "kind", "equals", "signin")), "names", List.of()))))),
                plain());

        assertThat(checked).as("checked: %s", checked).containsEntry("status", "checked");
        assertThat(map(map(checked.get("check")).get("counts")).get("Sign-In")).asString().contains("records=3");
        // The listing says where the records were read.
        assertThat(call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain())).containsEntry("read_with",
                "the translation's input (the pre-processor's output), stepped through the pipeline described in "
                + "place");
        Mockito.verify(sampleStreamTexts, Mockito.never()).read(List.of(7L));
    }

    @Test
    void theLooksGroupOverAListsItemsAndPairByNameAreAppliedForTheAgent() {
        // A team's members and an inbox rule's name, held in lists, mustn't stay Data.
        final TranslationInputs inputs = Mockito.mock(TranslationInputs.class);
        final TranslationInputs.At at = new TranslationInputs.At("hand-pipeline", "translationFilter");
        Mockito.when(inputs.forBuild(BUILD)).thenReturn(Optional.of(at));
        final List<Map<String, Object>> records = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            // In the order a source writes its fields (Map.of's order changes from one run to the next, and the
            // look's placements follow the records' field order).
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("kind", "signin");
            record.put("user", "user" + i);
            record.put("Groups", List.of(Map.of("Name", "Admins", "Id", "g1"), Map.of("Name", "Ops", "Id", "g2")));
            record.put("Settings", List.of(Map.of("Name", "Reason", "Value", "bad password " + i),
                    Map.of("Name", "Mode", "Value", "strict")));
            records.add(record);
        }
        Mockito.when(inputs.texts(Mockito.any(), Mockito.eq(at), Mockito.eq(List.of(7L)), Mockito.anyInt()))
                .thenReturn(Map.of(7L, new TranslationInputText.Text(ToolJson.dumps(records),
                        TranslationInputText.Format.JSON, 1)));
        tool.setTranslationInputs(() -> inputs);
        final ModelSideCalls sideCalls = new AnsweringSideCalls("list model", question ->
                question.system().startsWith("You place")
                        ? TestFocusedLooks.answer("{\"Groups\": {\"each\": \"AddGroups/Group\", \"fields\": "
                                                  + "{\"Name\": \"Name\", \"Id\": \"Id\"}}, \"Settings\": {\"pairs\": "
                                                  + "{\"Reason\": \"Outcome/Description\"}}}")
                        : "{}");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "reading",
                Map.of("input", "json"), "proposals", List.of(Map.of("op", "add", "type_id", "Authorise-Groups",
                        "title", "Groups granted", "description", "A user was granted groups", "event_detail",
                        "Authorise", "action", "Modify", "basis", "agent_knowledge", "confidence", "high",
                        "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "kind", "equals",
                                "signin")), "names", List.of()))))),
                withSideCalls(sideCalls));

        assertThat(checked).as("checked: %s", checked).containsEntry("recorded", true);
        assertThat(map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW)).get("applied"))
                .as(String.valueOf(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW)))
                .isEqualTo(List.of("Authorise-Groups: Groups[] -> AddGroups/Group (Name -> Name, Id -> Id)",
                        "Authorise-Groups: Settings[Reason] -> Outcome/Description"));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authorise-Groups").placements())
                .anySatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "AddGroups/Group")
                        .containsEntry("for_each", Map.of("array", "Groups")))
                .anySatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description")
                        .containsKey("pair"));
    }

    @Test
    void aTimelineRoleOutsideTheRolesIsRefused() {
        propose(List.of(type("Export-Report", "Export", "high", "export")));

        final Map<String, Object> refused = propose(List.of(Map.of("op", "change", "type_id", "Export-Report",
                "timeline_role", "sometimes")));

        assertThat(String.valueOf(refused)).contains("timeline_role");
        assertThat(SourceNotes.catalogue(notes()).eventType("Export-Report").timelineRole()).isEqualTo("action");
    }

    @Test
    void proposalsThatCantBeAppliedAreRefusedSayingWhy() {
        propose(List.of(type("Authenticate-Logoff", "Authenticate", "high", "logout")));

        final Map<String, Object> refused = propose(List.of(
                type("Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "export"),
                Map.of("op", "change", "type_id", "Update-Nothing", "title", "x"),
                withKeys(type("Export-Report", "Export", "high", "export"), "basis", "user_confirmed"),
                Map.of("op", "rename", "type_id", "Authenticate-Logoff")));

        assertThat(refused).containsEntry("recorded", false);
        assertThat(list(refused.get("refused"))).extracting(item -> String.valueOf(item.get("why")))
                .satisfiesExactly(
                        why -> assertThat(why).contains("Verb-Object"),
                        why -> assertThat(why).contains("already in the catalogue"),
                        why -> assertThat(why).contains("'Update-Nothing' is NOT in the catalogue", "op: add"),
                        why -> assertThat(why).contains("basis user_confirmed is the user's"),
                        why -> assertThat(why).contains("op is one of add, change, remove"));
        // Refused alone, the catch-all isn't held back (its form shows as it is): the agent isn't told it is.
        assertThat(String.valueOf(refused.get("not_recorded"))).startsWith("Nothing was recorded: the proposals "
                                                                           + "were refused: ")
                .contains("correct the proposals and send them again.")
                .endsWith("Not in the catalogue, so NOT recorded: Update-Nothing: send it as op: add with all its "
                          + "keys.")
                .doesNotContain("catch-all");
        // Every proposal refused with no records needed: none read, so no check.
        assertThat(refused).doesNotContainKey("check");

        // Given no TypeId: the default, the event detail element and the first equals value, its first letter a
        // capital.
        assertThat(map(map(propose(List.of(type(null, "Authenticate", "high", "login"))).get("check"))
                .get("counts"))).containsKey("Authenticate-Login");
    }

    @Test
    void problemsAProposalBringsAreRefusedAndNothingIsRecorded() {
        propose(List.of(soleType()));

        // A second event type beside one recognised by every record: the catalogue's problem, nothing recorded.
        final String reply = JsonUtil.writeValueAsString(propose(List.of(
                type("Authenticate-Logoff", "Authenticate", "high", "logout"))), false);
        assertThat(reply).contains("Nothing recorded", "every record");
        // A field no record has: refused naming it.
        assertThat(JsonUtil.writeValueAsString(propose(List.of(withKeys(type("Export-Report", "Export", "high",
                "export"), "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "acton", "equals",
                "export")), "names", List.of()))))), false)).contains("no record has the field acton");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).singleElement()
                .satisfies(type -> assertThat(type.recognisedBy()).isEmpty());
    }

    @Test
    void aFieldTheGivenReadingExtractsIsOneTheConditionsMayTest() {
        // The records read only as a fresh draft reads them, a field the source's extraction gives would be refused
        // as "no record has the field".
        final List<Map<String, Object>> proposals = List.of(numbered());
        assertThat(JsonUtil.writeValueAsString(propose(proposals), false))
                .contains("no record has the field record_number");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                proposals, "reading", Map.of("extract", List.of(recordNumber()))), plain());

        assertThat(checked).containsEntry("recorded", true);
        assertThat(JsonUtil.writeValueAsString(checked, false)).doesNotContain("no record has the field");
        // Kept for the calls after it (the confirmation's), which don't give it again.
        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());
        assertThat(listed).containsKey("check");
        assertThat(JsonUtil.writeValueAsString(listed.get("check"), false)).doesNotContain("no record has the field");
    }

    @Test
    void theBuildsLatestMappingReadsTheRecordsWhenNoReadingIsGiven() {
        Mockito.when(builds.latestMapping(Mockito.any(), Mockito.eq(BUILD))).thenReturn(Optional.of(Map.of(
                "input", "data_splitter", "extract", List.of(recordNumber()), "events", List.of())));

        final Map<String, Object> checked = propose(List.of(numbered()));

        assertThat(checked).containsEntry("recorded", true);
        assertThat(JsonUtil.writeValueAsString(checked, false)).doesNotContain("no record has the field");
    }

    @Test
    void theReadingAnEarlierCallGaveWinsOverTheBuildsLatestMapping() {
        // The catalogue told to read each item of a batch (reading for_each), a draft made before it reading whole
        // batches: the calls after it mustn't read as the draft did, losing the reading given.
        final List<Map<String, Object>> proposals = List.of(numbered());
        assertThat(call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals", proposals, "reading",
                Map.of("extract", List.of(recordNumber()))), plain())).containsEntry("recorded", true);
        Mockito.when(builds.latestMapping(Mockito.any(), Mockito.eq(BUILD))).thenReturn(Optional.of(Map.of(
                "input", "data_splitter", "events", List.of())));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        assertThat(listed).containsKey("check");
        assertThat(JsonUtil.writeValueAsString(listed.get("check"), false)).doesNotContain("no record has the field");
    }

    @Test
    void theBuildsLatestMappingIsReadOnlyWhenNoCallGaveAReading() {
        // No reading given by any call: the latest mapping's, over the draft's own.
        Mockito.when(builds.latestMapping(Mockito.any(), Mockito.eq(BUILD))).thenReturn(Optional.of(Map.of(
                "input", "data_splitter", "extract", List.of(recordNumber()), "events", List.of())));

        assertThat(JsonUtil.writeValueAsString(propose(List.of(numbered())), false))
                .doesNotContain("no record has the field");
    }

    @Test
    void aReadingIsOnlyHowRecordsAreRead() {
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(7), "reading", Map.of("events", List.of(),
                "json_fields", List.of("msg"))), plain()))
                .contains("reading takes only how a record is read (input, ", "not events");
        assertThat(text(Map.of("build", BUILD, "stream_ids", List.of(7), "reading", Map.of("extract", List.of(
                Map.of("field", "object")))), plain())).contains("reading can't be read");
    }

    @Test
    void anOverlapIsRecordedButRefusesConfirmation() {
        final Map<String, Object> checked = propose(List.of(type("Authenticate-Logon", "Authenticate", "high",
                "login"), withKeys(type("View-Records", "View", "medium", null), "recognised_by", List.of(
                Map.of("when", List.of(Map.of("field", "user", "equals", "user1")), "names", List.of())))));

        assertThat(checked).containsEntry("recorded", true);
        assertThat(list(map(checked.get("check")).get("overlaps"))).isNotEmpty();
        assertThat(String.valueOf(checked.get("hint"))).contains("overlap");
        assertThat(text(Map.of("build", BUILD, "confirm", true), user(McpAnswers.ACCEPT).context()))
                .contains("can't be confirmed", "overlap", "Authenticate-Logon", "View-Records");
    }

    @Test
    void aDropRuleOverlappingSeveralEventTypesIsSaidToBeTheOneToNarrowOrRemove() {
        // One drop rule overlapping several event types is fixed in the drop rule, sent in the same call as the adds,
        // not in each event type.
        final Map<String, Object> noise = Map.of("op", "add", "type_id", "Info noise", "title", "Info noise",
                "description", "Informational records the user doesn't want.", "drop", true, "confidence", "high",
                "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "level", "equals", "INFO")))));

        final Map<String, Object> checked = propose(List.of(type("Authenticate-Logon", "Authenticate", "high",
                "login"), withKeys(type("Authenticate-Logoff", "Authenticate", "high", "logout"), "placements",
                List.of(Map.of("path", "Action", "value", "Logoff"), Map.of("path", "User/Id", "field", "user"))),
                noise));

        assertThat(String.valueOf(checked.get("hint"))).contains("Drop rule 'Info noise' overlaps 2 event types "
                                                                 + "(Authenticate-Logon, Authenticate-Logoff): it is "
                                                                 + "the one to narrow (add conditions to it, op: "
                                                                 + "change) or remove (op: remove), in the same call "
                                                                 + "as the event types you add");
        assertThat(text(Map.of("build", BUILD, "confirm", true), user(McpAnswers.ACCEPT).context()))
                .contains("Drop rule 'Info noise' overlaps 2 event types");
    }

    @Test
    void proposalsAllRefusedWithNoRecordsNeededReadNoStream() {
        // The checks that need no records run first, and where they refuse every proposal no stream is read.
        final Map<String, Object> noteAsBasis = withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"),
                "basis", "the vendor's audit records");
        final Map<String, Object> notVerbObject = type("logon", "Authenticate", "high", "login");
        final Map<String, Object> missing = Map.of("op", "change", "type_id", "View-Nothing", "title", "Nothing");
        final Map<String, Object> unrecognisedOne = withKeys(type("View-Records", "View", "high", "view"),
                "recognised_by", List.of());
        final Map<String, Object> unrecognisedTwo = withKeys(type("Export-Report", "Export", "high", "export"),
                "recognised_by", List.of());

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(noteAsBasis, notVerbObject, missing, unrecognisedOne, unrecognisedTwo)), plain());

        Mockito.verify(sampleStreamTexts, Mockito.never()).read(Mockito.any());
        Mockito.verify(sampleStreamTexts, Mockito.never()).readRecords(Mockito.any());
        assertThat(checked).containsEntry("recorded", false).doesNotContainKey("check");
        assertThat(list(checked.get("refused"))).extracting(one -> one.get("proposal"))
                .containsExactly(0, 1, 2, 3, 4);
        // The basis refused with every basis there is, and what each is for.
        assertThat(String.valueOf(list(checked.get("refused")).getFirst().get("why")))
                .contains("draft (the draft's seed", "agent_knowledge (what you know of the product)",
                        "documentation (the vendor's documentation)", "user_confirmed (the user's",
                        "existing_pipeline (read back");
        assertThat(String.valueOf(list(checked.get("refused")).get(3).get("why"))).contains("recognised_by is empty");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).isEmpty();
    }

    @Test
    void anAddSentAgainOfRecordedTypesIsSaidOnceToBeRecordedAlreadyAndNoStreamIsRead() {
        // The early refusal stays, and says once what to send instead.
        final Map<String, Object> first = propose(List.of(type("View-Records", "View", "high", "view"),
                type("Export-Report", "Export", "high", "export")));
        assertThat(first).containsEntry("recorded", true);
        Mockito.clearInvocations(sampleStreamTexts);

        final Map<String, Object> again = propose(List.of(type("View-Records", "View", "high", "view"),
                type("Export-Report", "Export", "high", "export")));

        Mockito.verify(sampleStreamTexts, Mockito.never()).read(Mockito.any());
        Mockito.verify(sampleStreamTexts, Mockito.never()).readRecords(Mockito.any());
        assertThat(again).containsEntry("recorded", false).doesNotContainKey("check");
        assertThat(list(again.get("refused"))).hasSize(2);
        final String hint = String.valueOf(again.get("hint"));
        assertThat(hint).contains(CatalogueEventTypesTool.ADDED_AGAIN)
                .contains("A type added again is recorded already: send op: change to amend it, or call without "
                          + "proposals to see the check.");
        // Said once in the reply, not once per proposal.
        assertThat(hint.indexOf(CatalogueEventTypesTool.ADDED_AGAIN))
                .isEqualTo(hint.lastIndexOf(CatalogueEventTypesTool.ADDED_AGAIN));
    }

    @Test
    void aProposalRefusedEarlyForAnotherReasonSaysNothingOfAddsSentAgain() {
        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(Map.of("op", "change", "type_id", "View-Nothing", "title", "Nothing"))), plain());

        assertThat(checked).containsEntry("recorded", false).doesNotContainKey("check");
        assertThat(String.valueOf(checked.get("hint"))).doesNotContain(CatalogueEventTypesTool.ADDED_AGAIN);
    }

    @Test
    void aMediumOrLowProposalWithNoDoubtIsRefusedBeforeAnyRead() {
        // Otherwise plain one-to-one event types are proposed as medium, with no reason given.
        final Map<String, Object> medium = type("Authenticate-Logon", "Authenticate", "medium", "login");
        medium.remove("doubt");
        final Map<String, Object> low = type("View-Records", "View", "low", "view");
        low.put("doubt", " ");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(medium, low)), plain());

        Mockito.verify(sampleStreamTexts, Mockito.never()).read(Mockito.any());
        Mockito.verify(sampleStreamTexts, Mockito.never()).readRecords(Mockito.any());
        assertThat(checked).containsEntry("recorded", false).doesNotContainKey("check");
        assertThat(list(checked.get("refused"))).extracting(one -> String.valueOf(one.get("why"))).containsExactly(
                "confidence medium needs doubt='<briefly why you're unsure>' (e.g. the field's values don't name "
                + "the action plainly). If the field's value plainly names what happened and you know the product, "
                + "it is high.",
                "confidence low needs doubt='<briefly why you're unsure>' (e.g. the field's values don't name "
                + "the action plainly). If the field's value plainly names what happened and you know the product, "
                + "it is high.");
    }

    @Test
    void theProposalsSchemaAndTheListingsHintNameTheDoubtKey() {
        // Otherwise a medium one's doubt is sent under another key, and refused again.
        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        assertThat(String.valueOf(listed.get("hint"))).contains("confidence, doubt}")
                .contains("medium or low only with doubt='<briefly why you're unsure>'");
        assertThat(JsonUtil.writeValueAsString(tool.definition(), false)).contains("confidence, doubt (with "
                                                                                    + "medium or low: why you're "
                                                                                    + "unsure), one_type_because}");
    }

    @Test
    void aDoubtedMediumAHighWithNoneAndOneWithNoConfidenceAreRecorded() {
        final Map<String, Object> high = type("Authenticate-Logon", "Authenticate", "high", "login");
        final Map<String, Object> medium = type("Authenticate-Logoff", "Authenticate", "medium", "logout");
        final Map<String, Object> unsaid = type("View-Records", "View", "high", "view");
        unsaid.remove("confidence");
        final Map<String, Object> unsaidDoubted = type("Export-Report", "Export", "high", "export");
        unsaidDoubted.remove("confidence");
        unsaidDoubted.put("doubt", "export may be a print");

        assertThat(propose(List.of(high, medium, unsaid, unsaidDoubted))).containsEntry("recorded", true);

        final Catalogue catalogue = SourceNotes.catalogue(notes());
        assertThat(catalogue.eventType("Authenticate-Logon").confidence()).isEqualTo("high");
        assertThat(catalogue.eventType("Authenticate-Logon").doubt()).isNull();
        assertThat(catalogue.eventType("Authenticate-Logoff").confidence()).isEqualTo("medium");
        assertThat(catalogue.eventType("Authenticate-Logoff").doubt()).isEqualTo("Test: unsure of "
                                                                               + "Authenticate-Logoff");
        // No confidence given: high with no doubt, medium with one.
        assertThat(catalogue.eventType("View-Records").confidence()).isEqualTo("high");
        assertThat(catalogue.eventType("Export-Report").confidence()).isEqualTo("medium");
    }

    @Test
    void aChangeToMediumNeedsADoubtAndAChangeLeavingTheConfidenceDoesNot() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));

        final Map<String, Object> toMedium = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(Map.of("op", "change", "type_id", "Authenticate-Logon", "confidence", "medium"))), plain());
        final Map<String, Object> titled = propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Logon",
                "title", "Logon")));
        final Map<String, Object> doubted = propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Logon",
                "confidence", "medium", "doubt", "login may be a token refresh")));

        assertThat(String.valueOf(list(toMedium.get("refused")).getFirst().get("why")))
                .startsWith("confidence medium needs doubt=");
        assertThat(titled).doesNotContainKey("refused");
        assertThat(doubted).doesNotContainKey("refused");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").doubt())
                .isEqualTo("login may be a token refresh");
    }

    @Test
    void aSeededEventTypeThatMayBeSeveralIsNotPutToTheUserUntilSaidToBeOne() {
        Mockito.when(sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", loggers()), List.of()));
        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(8), "proposals",
                List.of(Map.of("op", "add", "type_id", "Process-SecurityLogger", "title", "Security logger",
                        "event_detail", "Process", "basis", "draft", "confidence", "low", "doubt",
                        CatalogueSeed.SEED_DOUBT, "placements",
                        List.of(Map.of("path", "Action", "value", "Execute"), Map.of("path", "Type", "value",
                                "Application"), Map.of("path", "Command", "field", "logger")), "recognised_by",
                        List.of(Map.of("when", List.of(Map.of("field", "logger", "equals",
                                "com.acme.SecurityLogger")), "names", List.of()))))), plain());
        assertThat(list(map(checked.get("check")).get("several"))).singleElement()
                .satisfies(several -> assertThat(several).containsEntry("blocking", true));

        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        assertThat(text(Map.of("build", BUILD, "confirm", true), user.context()))
                .contains("Process-SecurityLogger", "one_type_because");
        assertThat(user.shown()).isEmpty();

        call(Map.of("build", BUILD, "proposals", List.of(Map.of("op", "change", "type_id",
                "Process-SecurityLogger", "one_type_because", "every security event is translated alike"))),
                plain());
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context()))
                .containsEntry("status", "needs_showing");
    }

    @Test
    void theUserConfirmsTheHighThenTheMediumThenTheLowOnesAFormEachThenTheCatchAll() {
        // A record no event type recognises, for the catch-all's form.
        withAnUncataloguedRecord();
        final List<Map<String, Object>> proposals = new ArrayList<>(List.of(
                type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        proposals.add(type("Export-Report", "Export", "medium", "export"));
        proposals.add(withKeys(type("Delete-Records", "Delete", "low", "purge"), "basis", "draft"));
        propose(proposals);
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);

        // The table first, shown in the chat as it is; then its form, short and plain.
        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(shown).containsEntry("status", "needs_showing");
        // The high-confidence ones summarised, whatever their number; every row in the source notes.
        assertThat(String.valueOf(shown.get("table"))).contains("#### High-confidence event types",
                        "| Authenticate | `Authenticate-Logoff` Authenticate Logoff | 8 | action is logout |\n"
                        + "|  | `Authenticate-Logon` Authenticate Logon | 8 | action is login |", NOTES_LINK)
                .doesNotContain("Export-Report", TABLE_HEADER);
        assertThat(map(map(shown.get("next")).get("call"))).containsEntry("tool", "catalogue_event_types");
        assertThat(user.shown()).isEmpty();

        final Map<String, Object> high = call(Map.of("build", BUILD, "confirm", true), user.context());
        // One short text: the set and its source notes are in the table above.
        assertThat(user.shown()).singleElement().satisfies(form -> assertThat(form)
                .isEqualTo("Accept all 2 event types, or type your amendments, or ask about any of them\n"
                          + Consent.DETAILS_ABOVE));
        assertThat(high).containsEntry("status", "needs_showing").containsEntry("confirmed_now",
                List.of("Authenticate-Logon", "Authenticate-Logoff"));
        // The medium ones as a summary too, each worth a look.
        // Each with the agent's doubt.
        // Worth a look, so not in a table by action, nor said to be high-confidence.
        assertThat(String.valueOf(high.get("table")))
                .contains("| Export | `Export-Report` Export Report | 8 | action is export | Test: unsure of "
                          + "Export-Report |")
                .doesNotContain("Delete-Records", "`Authenticate-Logon`", "High-confidence event types",
                        TABLE_HEADER + "\n")
                // The high ones confirmed already, said in one line.
                .contains("Already confirmed, not asked again: 2 (Authenticate-Logon, Authenticate-Logoff).");

        call(Map.of("build", BUILD, "confirm", true), user.context());
        // The catch-all last: the uncatalogued records.
        final Map<String, Object> catchAll = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(catchAll).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(catchAll.get("table"))).contains("Uncatalogued records");
        final Map<String, Object> done = call(Map.of("build", BUILD, "confirm", true, "catch_all",
                Map.of("allow_unknown", "The user keeps the rest as Unknown")), user.context());

        assertThat(done).containsEntry("status", "confirmed");
        assertThat(user.shown()).hasSize(4);
        assertThat(user.shown().getLast()).contains("uncatalogued records");
        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventTypes()).allSatisfy(type -> assertThat(type.confirmed()).isTrue());
        // The seed's, confirmed by the user, is the user's; the agent's keeps its basis.
        assertThat(kept.eventType("Delete-Records").basis()).isEqualTo("user_confirmed");
        assertThat(kept.eventType("Export-Report").basis()).isEqualTo("agent_knowledge");
        assertThat(kept.catchAll()).isEqualTo(new Catalogue.CatchAll("confirmed",
                "The user keeps the rest as Unknown", null).caughtFor(kept.catchAll().caught()));
        // Kept with the records it was confirmed for, by shape.
        assertThat(kept.catchAll().caught()).isNotEmpty();
    }

    @Test
    void theSetsFormOffersItsAcceptanceAsAnAnswerToChooseNotAFilledBox() {
        // Not a box filled with "Accept all 6 event types", no way to accept but to send it as typed.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        final BuildToolCalls.FormUser user = user(Map.of("amendments", "Accept all 2 event types"));
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> chosen = call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> field = map(map(user.schemas().getFirst().get("properties")).get("amendments"));
        // The acceptance an option chosen to start, another answer showing a box.
        assertThat(field).containsEntry("type", "string")
                .containsEntry("default", "Accept all 2 event types");
        assertThat(FormFields.offered(field)).containsExactly("Accept all 2 event types");
        // Choosing it confirms the set, as accepting the form with the box left empty does.
        assertThat(chosen).containsEntry("confirmed_now", List.of("Authenticate-Logon", "Authenticate-Logoff"));
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).allSatisfy(type -> assertThat(type.confirmed())
                .isTrue());
    }

    @Test
    void withEveryRecordCataloguedTheCatchAllStandsWithNoForm() {
        // No form asking the user to keep 0 uncatalogued records as Unknown.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout"),
                type("Export-Report", "Export", "high", "export"),
                type("Delete-Records", "Delete", "high", "purge")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> done = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(done).containsEntry("status", "confirmed").containsEntry("confirmed_now", List.of(
                "Authenticate-Logon", "Authenticate-Logoff", "Export-Report", "Delete-Records"));
        assertThat(String.valueOf(done.get("hint"))).contains("No sampled record is uncatalogued",
                "the catch-all stands as proposed", "don't ask the user about it");
        assertThat(user.shown()).singleElement().satisfies(form -> assertThat(form).startsWith("Accept all 4"));
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isTrue();
        // Asked again, nothing more is put to the user.
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "confirmed");
        assertThat(user.shown()).hasSize(1);
    }

    @Test
    void withRecordsUncataloguedTheCatchAllIsStillAskedInItsForm() {
        // The purge record left to the catch-all.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout"),
                type("Export-Report", "Export", "high", "export")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final Map<String, Object> catchAll = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(catchAll).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(catchAll.get("table"))).contains("Uncatalogued records");
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isFalse();
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "confirmed");
        assertThat(user.shown()).hasSize(2);
        assertThat(user.shown().getLast()).contains("uncatalogued records");
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isTrue();
    }

    @Test
    void allTheMediumConfidenceOnesArePutToTheUserInOneForm() {
        final StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            lines.append("time=2026-11-06T09:%02d:00Z code=c%02d user=user%d\n".formatted(i, i % 25, i % 4));
        }
        Mockito.when(sampleStreamTexts.read(List.of(9L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", lines.toString()), List.of()));
        final List<Map<String, Object>> proposals = new ArrayList<>();
        for (int k = 0; k < 25; k++) {
            proposals.add(withKeys(type("Process-Code%02d".formatted(k), "Process", "medium", null), "recognised_by",
                    List.of(Map.of("when", List.of(Map.of("field", "code", "equals", "c%02d".formatted(k))),
                            "names", List.of()))));
        }
        assertThat(call(Map.of("build", BUILD, "stream_ids", List.of(9), "proposals", proposals), plain()))
                .as("recorded").containsEntry("recorded", true);

        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        confirmAll(user);

        // 304 kinds would otherwise be some 30 forms in sets of ten.
        assertThat(user.shown().stream().filter(form -> form.startsWith("Accept all")).toList())
                .extracting(form -> form.substring(0, form.indexOf(','))).containsExactly(
                        "Accept all 25 event types");
    }

    @Test
    void aConfidenceWithNoEventTypesIsPassedOver() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Delete-Records", "Delete", "low", "purge")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);

        confirmAll(user);

        assertThat(user.shown()).hasSize(3);
        // The form says the set plainly, its confidence aside.
        // One read as one (not "Accept all 1 event type", "the 1 event type in the chat, as they are").
        assertThat(user.shown().get(0)).isEqualTo("Accept the 1 event type, or type your amendments, or ask about "
                                                   + "it" + "\n" + Consent.DETAILS_ABOVE);
        assertThat(user.shown().get(1)).isEqualTo("Accept the 1 event type, or type your amendments, or ask about "
                                                   + "it" + "\n" + Consent.DETAILS_ABOVE);
        assertThat(user.shown().get(2)).contains("uncatalogued records");
    }

    @Test
    void amendmentsTypedInTheFormComeBackForTheAgentAndTheSetIsPutAgain() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        final String amendment = "logout is a session timeout";
        final Answering user = new Answering(form -> form.contains("event types")
                ? Map.of("amendments", amendment)
                : Map.of("value", true));

        call(Map.of("build", BUILD, "confirm", true), user.context());
        final Map<String, Object> amended = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(amended).containsEntry("status", "needs_confirmation").containsEntry("amendments", amendment);
        assertThat(map(map(amended.get("next")).get("call")).get("arguments")).isEqualTo(Map.of("build", BUILD,
                "proposals", "<the user's amendments>"));
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).noneSatisfy(type -> assertThat(type.confirmed())
                .isTrue());
        // Not put to them again until the amendments are proposed: called again, what they wrote is said again, not
        // refused (refused, the agent would ask the user itself).
        final Map<String, Object> repeated = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(repeated).containsEntry("status", "needs_confirmation").containsEntry("amendments", amendment);

        propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Logoff", "title", "Session timeout")));
        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(again).containsEntry("status", "needs_showing");
        // The amended event type is worth a look, saying what changed, so the user can check it landed; every row
        // is in the source notes, which the summary refers to.
        assertThat(String.valueOf(again.get("table"))).contains(NOTES_LINK,
                "| Authenticate | `Authenticate-Logoff` Session timeout | 8 | action is logout | changed since shown: "
                + "title |");
        assertThat(notesText()).contains("| `Authenticate-Logoff` Session timeout |");
    }

    @Test
    void anAnswerTypedInTheFormThatAcceptsTheSetAsItIsAcceptsIt() {
        // A typed acceptance mustn't be taken for amendments, or the next confirm=true is refused and the set put to
        // the user twice.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        final Answering user = new Answering(form -> form.contains("event types")
                ? Map.of("amendments", "Accept all 2 event types as they are. Timeline roles for Authenticate-Logon "
                                       + "and Authenticate-Logoff are left for the timeline to judge; nothing I know "
                                       + "settles them.")
                : Map.of("value", true));

        call(Map.of("build", BUILD, "confirm", true), user.context());
        final Map<String, Object> accepted = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(accepted).containsEntry("confirmed_now", List.of("Authenticate-Logon", "Authenticate-Logoff"));
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).allSatisfy(type -> assertThat(type.confirmed())
                .isTrue());
    }

    @Test
    void anAcceptanceRecordedAsAmendmentsBeforeIsTakenOnTheNextConfirmation() {
        // A set whose acceptance was recorded as amendments (before typed acceptances were read as such) is accepted
        // when confirm=true is called again, not refused.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final Answering user = new Answering(form -> form.contains("event types")
                ? Map.of("amendments", "Accept it as it is.")
                : Map.of("value", true));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        final Map<String, Object> confirming = CatalogueEventTypesTool.confirming(notes());
        final String digest = String.valueOf(map(confirming.get("shown")).get("digest"));
        confirming.put("amended", Map.of("digest", digest, "amendments", "Accept it as it is."));
        notesTool.recordCatalogue(plain(), BUILD, BUILD, SourceNotes.catalogue(notes()), confirming);

        final Map<String, Object> accepted = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(accepted).containsEntry("confirmed_now", List.of("Authenticate-Logon"));
    }

    @Test
    void anAnswerThatSaysYesButAsksForAChangeIsTheAgentsToRead() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        final String amendment = "Accept them, but rename Authenticate-Logoff to Session timeout";
        final Answering user = new Answering(form -> form.contains("event types")
                ? Map.of("amendments", amendment)
                : Map.of("value", true));

        call(Map.of("build", BUILD, "confirm", true), user.context());
        final Map<String, Object> amended = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(amended).containsEntry("status", "needs_confirmation").containsEntry("amendments", amendment);
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).noneSatisfy(type -> assertThat(type.confirmed())
                .isTrue());
    }

    @Test
    void anAmendmentTheProposalsCannotMakeLeavesTheSetToBePutAgain() {
        // The user amends a rule to a condition the check refuses; the agent asks them in the chat, they choose the
        // rule as it was, and the agent proposes it. The set unchanged, every confirm=true mustn't replay the
        // amendment, or it is replayed again and again and the build stops.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        final String amendment = "logout only where the source is the portal";
        final Answering user = new Answering(form -> form.contains("event types")
                ? Map.of("amendments", amendment)
                : Map.of("value", true));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("amendments",
                amendment);

        // The user's answer in the chat: the rule as it was.
        final Map<String, Object> proposed = propose(List.of(Map.of("op", "change", "type_id",
                "Authenticate-Logoff", "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action",
                        "equals", "logout")), "names", List.of())))));
        assertThat(proposed).containsEntry("recorded", false);
        assertThat(String.valueOf(proposed.get("hint"))).contains("puts the set to the user again");

        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "needs_showing");
    }

    @Test
    void anEventTypeIsExplainedWithExamplesAndNothingIsChanged() {
        propose(List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon",
                        "actor", "user"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout"),
                withKeys(type("Delete-Records", "Delete", "low", "purge"), "doubt", "seen once")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), user.context());
        final String notesBefore = notesText();

        final Map<String, Object> explained = call(Map.of("build", BUILD, "explain", List.of("authenticate-logon",
                "Delete-Records")), user.context());

        assertThat(explained).containsEntry("status", "explained");
        assertThat(list(explained.get("event_types"))).hasSize(2).first().satisfies(one -> {
            assertThat(one).containsEntry("type_id", "Authenticate-Logon")
                    .containsEntry("title", "Authenticate Logon")
                    .containsEntry("description", "Test: Authenticate-Logon")
                    .containsEntry("recognised_by", "action is login")
                    .containsEntry("translated_as", "Authenticate Logon, who acted: user; typed: 'Logon' -> Action; "
                                                    + "user -> User/Id")
                    .containsEntry("records", 8)
                    .containsEntry("status", "proposed, in the set put to the user");
            assertThat(list(one.get("examples"))).hasSize(CatalogueEventTypesTool.EXAMPLES_GIVEN)
                    .allSatisfy(example -> {
                        assertThat(String.valueOf(example.get("text"))).contains("\"action\": \"login\"");
                        assertThat(map(example.get("values"))).containsEntry("action", "login");
                    });
        });
        assertThat(list(explained.get("event_types")).getLast()).containsEntry("doubt", "seen once")
                .containsEntry("records", 1);
        assertThat(String.valueOf(explained.get("hint"))).contains("Nothing was changed", "confirm=true");
        // Where every row is, linked for the answer.
        assertThat(String.valueOf(explained.get("every_row"))).contains(NOTES_LINK);
        assertThat(map(map(explained.get("next")).get("call")).get("arguments")).isEqualTo(Map.of("build", BUILD,
                "confirm", true));
        // No side effect: the notes (catalogue, the set shown and its marks) as they were, and the form follows.
        assertThat(notesText()).isEqualTo(notesBefore);
        call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(user.shown()).singleElement().satisfies(form -> assertThat(form).startsWith("Accept all 2"));
    }

    @Test
    void aGroupOfTheSummaryIsExplainedByItsActionElementWithItsMembers() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout"),
                type("Export-Report", "Export", "high", "export")));

        final Map<String, Object> explained = call(Map.of("build", BUILD, "explain", "authenticate"), plain());

        assertThat(explained).doesNotContainKey("event_types");
        assertThat(list(explained.get("groups"))).singleElement().satisfies(group -> {
            assertThat(group).containsEntry("group", "Authenticate").containsEntry("event_types", 2)
                    .containsEntry("records", 16);
            assertThat(list(group.get("members"))).extracting(member -> member.get("type_id"))
                    .containsExactly("Authenticate-Logon", "Authenticate-Logoff");
            assertThat(list(group.get("members")).getFirst()).containsEntry("recognised_by", "action is login");
        });
        // The uncatalogued records too, by the catch-all's name.
        assertThat(map(call(Map.of("build", BUILD, "explain", "Unknown"), plain()).get("uncatalogued_records")))
                .containsEntry("records", 1).containsEntry("translated_as", "Unknown events, their fields kept as "
                                                                            + "Data");
    }

    @Test
    void aNameExplainDoesNotKnowIsRefusedWithTheNearestAndNothingIsChanged() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        final String notesBefore = notesText();

        assertThat(text(Map.of("build", BUILD, "explain", List.of("Authenticate-Logout")), plain()))
                .contains("No event type or group 'Authenticate-Logout'",
                        "nearest: Authenticate-Logon, Authenticate-Logoff",
                        "Nothing was changed");
        assertThat(text(Map.of("build", BUILD, "explain", "Authenticate-Logon", "confirm", true), plain()))
                .contains("given alone");
        assertThat(notesText()).isEqualTo(notesBefore);
    }

    @Test
    void aMessageTypedInsteadOfTheFormIsTheAgentsToReadAndNeverAnAcceptance() {
        // A question is answered in the chat and the set put again; a change is proposed; acceptance only through
        // the form.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final String question = "What do the logons look like?";
        final PuttingAside user = new PuttingAside(question);
        call(Map.of("build", BUILD, "confirm", true), user.context());

        final String told = text(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(told).contains("sent a message instead", question, "explain=", "confirm=true puts the set to "
                                  + "them again", "ask them", "never take their message as acceptance");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).noneSatisfy(type -> assertThat(type.confirmed())
                .isTrue());
        assertThat(call(Map.of("build", BUILD, "explain", "Authenticate-Logon"), user.context()))
                .containsEntry("status", "explained");

        // The set put to them again: now they accept, in the form.
        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(again).containsEntry("confirmed_now", List.of("Authenticate-Logon"));
        assertThat(user.asked()).isEqualTo(2);
    }

    @Test
    void aQuestionWrittenInTheFormIsAnsweredAndTheSetPutAgainAsItIs() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final String question = "how is a logon recognised?";
        final List<String> answers = new ArrayList<>(List.of(question));
        // The set's form ("Accept the 1 event type, ..."), not the catch-all's.
        final Answering user = new Answering(form -> form.startsWith("Accept ") && !answers.isEmpty()
                ? Map.of("amendments", answers.removeFirst())
                : Map.of("value", true));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        final Map<String, Object> written = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(String.valueOf(written.get("hint"))).contains(question, "A question about any of them",
                "answered=true");

        assertThat(String.valueOf(call(Map.of("build", BUILD, "confirm", true), user.context()).get("hint")))
                .contains(question, "A question about any of them", "answered=true");
        final Map<String, Object> explained = call(Map.of("build", BUILD, "explain", "Authenticate-Logon"),
                user.context());
        assertThat(map(map(explained.get("next")).get("call")).get("arguments")).isEqualTo(Map.of("build", BUILD,
                "confirm", true, "answered", true));

        // answered=true puts the set to them again as it is (shown first), never accepting it for them.
        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true, "answered", true),
                user.context());
        assertThat(again).containsEntry("status", "needs_showing");
        assertThat(SourceNotes.catalogue(notes()).eventTypes().getFirst().confirmed()).isFalse();
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("confirmed_now",
                List.of("Authenticate-Logon"));
    }

    @Test
    void anAcceptanceWordedSoItIsNotTakenForOneCanBePutAgainAsItIs() {
        // An acceptance with a "not" in it is the agent's to read; the agent must be told how to put the set to them
        // again, or, called again with nothing sent, it hears the same answer each time and loops.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final String typed = "Accept it as it is. Do not leave out Authenticate-Logon.";
        final List<String> answers = new ArrayList<>(List.of(typed));
        // The set's form ("Accept the 1 event type, ..."), not the catch-all's.
        final Answering user = new Answering(form -> form.startsWith("Accept ") && !answers.isEmpty()
                ? Map.of("amendments", answers.removeFirst())
                : Map.of("value", true));
        call(Map.of("build", BUILD, "confirm", true), user.context());
        final Map<String, Object> written = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(written).containsEntry("status", "needs_confirmation");
        assertThat(String.valueOf(written.get("hint")))
                .contains(typed, "Not confirmed yet: Authenticate-Logon.", "accepts them as they are",
                        "confirm=true answered=true")
                .doesNotContain("Nothing of the set is confirmed");

        final Map<String, Object> repeated = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(String.valueOf(repeated.get("hint"))).startsWith("Called again with nothing sent")
                .contains(typed, "confirm=true answered=true");

        assertThat(call(Map.of("build", BUILD, "confirm", true, "answered", true), user.context()))
                .containsEntry("status", "needs_showing");
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("confirmed_now",
                List.of("Authenticate-Logon"));
    }

    @Test
    void aFormShownLongAfterItsTableShowsTheTableAgainFirst() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), user.context());

        now.addAndGet(5 * 60_000L);

        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "needs_showing");
        assertThat(user.shown()).isEmpty();
    }

    @Test
    void aTableShownAgainForTakingTooLongSaysWhy() {
        // The same table shown again and again would be taken by the agent for forms not round-tripping in its
        // client: no fallback, the reason said.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        assertThat(overMcp(Map.of("build", BUILD, "confirm", true), user.context()).get("hint").toString())
                .doesNotContain("Shown again");
        now.addAndGet(4 * 60_000L + 10_000L);

        final Map<String, Object> again = overMcp(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(again).containsEntry("status", "needs_showing");
        assertThat(again.get("hint").toString()).startsWith("Shown again: 4 min 10 s passed since it was shown, "
                                                            + "more than 90 s; show it and call catalogue_event_types "
                                                            + "build=" + BUILD + " confirm=true straight after, in "
                                                            + "the same turn. Show the table");
        assertThat(user.shown()).isEmpty();
    }

    @Test
    void aChangedTableShownAgainLateIsNotSaidToBeShownAgain() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        overMcp(Map.of("build", BUILD, "confirm", true), user.context());
        now.addAndGet(5 * 60_000L);
        propose(List.of(type("Authenticate-Logoff", "Authenticate", "high", "logout")));

        final Map<String, Object> changed = overMcp(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(changed).containsEntry("status", "needs_showing");
        assertThat(changed.get("hint").toString()).doesNotContain("Shown again");
    }

    @Test
    void inTheChatOneConfirmPutsEachSetToTheUserItsTableRightAboveItsForm() {
        // Each set's table shown in the chat and its form asked in the one call, set after set, the call made again
        // with each answer as the chat makes it (otherwise an agent given the set's table may say "the form is up"
        // and end its turn, and no form is shown).
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "medium", "logout")));
        final ChatTableUser user = ChatTableUser.suggesting();

        final Map<String, Object> result = inChatOnce(Map.of("build", BUILD, "confirm", true, "catch_all",
                Map.of("allow_unknown", "Test: kept as Unknown")), user);

        assertThat(JsonUtil.writeValueAsString(result, false)).doesNotContain("needs_showing");
        assertThat(result).containsEntry("status", "confirmed");
        // Each table once, right above its form (its details too, shown first), though the call
        // was made again with each answer.
        assertThat(user.chat()).hasSizeGreaterThanOrEqualTo(4);
        assertThat(user.chat().getFirst()).startsWith(ChatTableUser.TABLE);
        for (int i = 0; i < user.chat().size(); i++) {
            if (user.chat().get(i).startsWith(ChatTableUser.FORM)) {
                assertThat(user.chat().get(i - 1)).startsWith(ChatTableUser.TABLE);
            }
        }
        // Each set's table once; the forms' details (shown first) may read alike.
        final List<String> sets = user.tables().stream().filter(table -> !table.startsWith("- **")).toList();
        assertThat(sets).doesNotHaveDuplicates();
        assertThat(sets.getFirst()).contains("Authenticate-Logon").doesNotContain("Authenticate-Logoff");
        assertThat(sets.get(1)).contains("Authenticate-Logoff");
        assertThat(user.forms().getFirst()).startsWith("Accept the 1 event type");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).allSatisfy(type -> assertThat(type.confirmed())
                .isTrue());
    }

    @Test
    void inTheChatEverySetConfirmedInTheOneCallIsSaidInItsResult() {
        // The chat makes the call again with each set's answer, so the sets confirmed before the last one, and the
        // named-otherwise event types their acceptance settled, mustn't be lost from the result the agent is given.
        propose(List.of(type("Move-Records", "Update", "high", "export"),
                type("Authenticate-Logon", "Authenticate", "medium", "login")));
        final ChatTableUser user = ChatTableUser.suggesting();

        final Map<String, Object> result = inChatOnce(Map.of("build", BUILD, "confirm", true, "catch_all",
                Map.of("allow_unknown", "Test: kept as Unknown")), user);

        assertThat(user.forms()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(result).containsEntry("status", "confirmed")
                .containsEntry("confirmed_now", List.of("Move-Records", "Authenticate-Logon"));
        assertThat(result.get("hint").toString()).startsWith("The user accepted Move-Records as they are, named "
                                                             + "for one action element but written as another, or "
                                                             + "questioned by the review: that is their decision; "
                                                             + "don't raise it again.");
        // Kept only while the call is made again: the next call starts afresh.
        assertThat(JsonUtil.writeValueAsString(notes(), false)).doesNotContain("confirmed_in_call");
    }

    @Test
    void inTheChatTheFormFollowsItsTableHoweverLongTheUserTakes() {
        // No time window in Stroom AI's chat: the table and its form come together.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final ChatTableUser user = ChatTableUser.suggesting();
        final ToolCall call = BuildToolCalls.mcpCall(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(Map.of("build", BUILD, "confirm", true), false));
        assertThatThrownBy(() -> ShownFirst.execute(tool, call, user.context()))
                .isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        // The set's table (its form's details only pointing back at it left out), then its form.
        assertThat(user.chat()).hasSize(2);
        assertThat(user.tables().getFirst()).contains("Authenticate-Logon").doesNotContain("- **Event types:**");
        now.addAndGet(5 * 60_000L);

        final Map<String, Object> answered = BuildToolCalls.json(user.run(call, tool::execute, user::context)
                .text());

        // The set confirmed, then the catch-all put in the same call, its own table above its form.
        assertThat(answered).containsEntry("status", "confirmed");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").confirmed()).isTrue();
        // Each table, its form's details under it (one message), once.
        assertThat(user.tables()).hasSize(2).doesNotHaveDuplicates();
        assertThat(user.chat()).hasSize(4);
    }

    @Test
    void overMcpTheFormFollowsATableShownWithinTheWindow() {
        // A client over /mcp keeps the time window: Stroom can't read its conversation.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        overMcp(Map.of("build", BUILD, "confirm", true), user.context());
        now.addAndGet(60_000L);

        assertThat(overMcp(Map.of("build", BUILD, "confirm", true), user.context()))
                .containsEntry("confirmed_now", List.of("Authenticate-Logon"));
    }

    @Test
    void overMcpASetsConfirmStopsOnceItsFormsDetailsWithItsTableThenAsksItsForm() {
        // One stop: the details shown with the table, the call made again asks the form (otherwise confirm=true stops
        // for the set's table, then again, the same call made again, for its form's details, and an agent changing
        // its arguments means the form is never asked).
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        final String arguments = JsonUtil.writeValueAsString(Map.of("build", BUILD, "confirm", true), false);

        final Map<String, Object> first = ShownFirst.once(tool,
                BuildToolCalls.mcpCall(ToolName.CATALOGUE_EVENT_TYPES.id(),
                arguments), user.context());
        final Map<String, Object> again = ShownFirst.once(tool,
                BuildToolCalls.mcpCall(ToolName.CATALOGUE_EVENT_TYPES.id(),
                arguments), user.context());

        assertThat(again).as("asked at once, not stopped again").containsEntry("confirmed_now",
                List.of("Authenticate-Logon"));
        assertThat(first).containsEntry("status", "needs_showing");
        // Its details only pointed at the table (the set "in the chat", the source notes its first line links):
        // left out under it.
        assertThat(String.valueOf(first.get("table"))).contains("`Authenticate-Logon`")
                .doesNotContain("- **Event types:**", "- **Every row:**");
        assertThat(user.shown()).singleElement().asString().startsWith("Accept the 1 event type");
    }

    @Test
    void inTheChatASetsTableShowsNoDetailOnlyPointingBackAtIt() {
        // Under the set's table, "- **Event types:** the 6 event types in the chat, as they are" and "- **Every
        // row:** <source notes>" only repeat it, the table's first line linking the source notes already: such
        // details are left out where joined under the table; the form follows it as before.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        final ChatTableUser user = ChatTableUser.suggesting();

        inChatOnce(Map.of("build", BUILD, "confirm", true, "catch_all", Map.of("allow_unknown",
                "Test: kept as Unknown")), user);

        assertThat(user.tables().getFirst()).contains("Authenticate-Logon")
                .doesNotContain("- **Event types:**", "- **Every row:**");
        assertThat(user.chat().get(1)).startsWith(ChatTableUser.FORM);
        assertThat(user.forms().getFirst()).startsWith("Accept all 2 event types");
    }

    @Test
    void overMcpTheCatchAllStopsOnceItsFormsDetailsWithItsTableThenAsksItsForm() {
        // As a set's (one stop), the call made again giving the reason it proposed.
        withAnUncataloguedRecord();
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), user.context());
        // The set accepted: the catch-all's table next, its form's details with it.
        final Map<String, Object> catchAll = call(Map.of("build", BUILD, "confirm", true), user.context());
        final int forms = user.shown().size();

        final Map<String, Object> again = ShownFirst.once(tool,
                BuildToolCalls.mcpCall(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(Map.of("build", BUILD, "confirm", true), false)), user.context());

        assertThat(again).as("asked at once, not stopped again").doesNotContainEntry("status", "needs_showing");
        assertThat(String.valueOf(catchAll.get("table"))).contains("**Uncatalogued records**",
                "- **Uncatalogued records:** ");
        assertThat(user.shown()).hasSize(forms + 1);
        assertThat(user.shown().getLast()).startsWith("Keep the uncatalogued records");
    }

    @Test
    void aTypedPlacementsDefaultChangedAgainShowsTheTableAgain() {
        // The form's binding is everything it accepts. Otherwise a second change of the same event type's typed
        // fields leaves its "changed since shown" note as it was, so the table bound is too.
        propose(List.of(withKeys(type("Delete-Records", "Delete", "high", "purge"), "placements",
                List.of(placedWithDefault("nobody")))));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        assertThat(overMcp(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "needs_showing");
        propose(List.of(Map.of("op", "change", "type_id", "Delete-Records", "placements",
                List.of(placedWithDefault("someone")))));
        assertThat(overMcp(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "needs_showing");
        propose(List.of(Map.of("op", "change", "type_id", "Delete-Records", "placements",
                List.of(placedWithDefault("anyone")))));

        assertThat(overMcp(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "needs_showing");
        assertThat(user.shown()).isEmpty();
    }

    @Test
    void inTheChatAQuestionWrittenInTheFormIsAnsweredInTheChatBeforeTheSetIsPutAgain() {
        // The agent mustn't explain, read files, then put the set again with answered=true without ever answering
        // the user.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final ChatTalk talk = new ChatTalk();
        final List<String> answers = new ArrayList<>(List.of("how is a logon recognised?"));
        // The set's form ("Accept the 1 event type, ..."), not the catch-all's.
        final Answering user = new Answering(form -> form.startsWith("Accept ") && !answers.isEmpty()
                ? Map.of("amendments", answers.removeFirst())
                : Map.of("value", true));
        inChat(Map.of("build", BUILD, "confirm", true), user.chatContext(talk));
        assertThat(inChat(Map.of("build", BUILD, "confirm", true), user.chatContext(talk))).containsEntry("status",
                "needs_confirmation");
        talk.anotherCall();

        final String refused = ShownFirst.execute(tool, BuildToolCalls.mcpCall(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(Map.of("build", BUILD, "confirm", true, "answered", true), false)),
                user.chatContext(talk)).text();
        assertThat(refused).contains("how is a logon recognised?", "nothing has been said to them since",
                "Answer their question in the chat first");

        talk.agentReplies();
        assertThat(inChat(Map.of("build", BUILD, "confirm", true, "answered", true), user.chatContext(talk)))
                .containsEntry("status", "needs_showing");
    }

    @Test
    void aSetPutAfterOthersWereConfirmedSaysThemInOneLine() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "medium", "logout")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        assertThat(String.valueOf(overMcp(Map.of("build", BUILD, "confirm", true), user.context()).get("table")))
                .doesNotContain("Already confirmed");

        final Map<String, Object> next = overMcp(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(next).containsEntry("confirmed_now", List.of("Authenticate-Logon"));
        assertThat(String.valueOf(next.get("table"))).contains("Already confirmed, not asked again: 1 "
                                                               + "(Authenticate-Logon).");
    }

    @Test
    void anEventTypeNamedForAnotherActionElementIsSettledOnceAccepted() {
        // The plain reason says how to change it; accepting the set settles it.
        propose(List.of(type("Move-Records", "Update", "high", "export")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        final Map<String, Object> shown = overMcp(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(String.valueOf(shown.get("table"))).contains("named Move, written as Update: accept, or type "
                                                                + "'Move-Records as Move'");

        final Map<String, Object> accepted = overMcp(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(accepted).containsEntry("confirmed_now", List.of("Move-Records"));
        assertThat(accepted.get("hint").toString()).startsWith("The user accepted Move-Records as they are, named "
                                                               + "for one action element but written as another, or "
                                                               + "questioned by the review: that is their decision; "
                                                               + "don't raise it again.");
    }

    @Test
    void aSlowCallStillReachesTheFormOverMcp() {
        // On a big feed each call's sample read may take minutes, so every confirm=true over /mcp (a new call id each
        // time) would find its table shown longer ago than the window and show it again: needs_showing again and
        // again, the form never asked. The call's own work is no client's delay: the table it showed last is still
        // in view.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenAnswer(invocation -> {
            now.addAndGet(PAST_THE_WINDOW_MS);
            return new SampleStreamTexts.Texts(Map.of("stream 7", sample()), List.of());
        });
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);

        final List<Object> statuses = confirmedOverMcpUntilAsked(user, 2);

        assertThat(user.shown()).as("a form asked within 2 calls of confirm=true with nothing changed; the "
                                    + "statuses were %s", statuses).isNotEmpty();
    }

    @Test
    void aClientWithoutFormsConfirmsThroughNeedsReviewAndItsReviewId() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));

        final Map<String, Object> review = call(Map.of("build", BUILD, "confirm", true), plain());
        assertThat(review).containsEntry("status", "needs_review").containsKey("review_id");
        // The same summary as a client with forms is shown.
        assertThat(String.valueOf(review.get("table"))).contains("#### High-confidence event types",
                "| Authenticate | `Authenticate-Logon` Authenticate Logon | 8 | action is login |");
        // Not its id: shown again.
        assertThat(call(Map.of("build", BUILD, "confirm", true, "reviewed", "true"), plain()))
                .containsEntry("status", "needs_review");

        final Map<String, Object> catchAll = call(Map.of("build", BUILD, "confirm", true, "reviewed",
                review.get("review_id")), plain());
        assertThat(catchAll).containsEntry("status", "needs_review");
        assertThat(String.valueOf(catchAll.get("table"))).contains("Uncatalogued records");
        assertThat(call(Map.of("build", BUILD, "confirm", true, "reviewed", catchAll.get("review_id")), plain()))
                .containsEntry("status", "confirmed");
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isTrue();
    }

    @Test
    void aChatWhoseUserIsAwayConfirmsNothing() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final ToolCallContext away = ToolCallContext.builder(ToolSession.chat(1))
                .userQuestions(UserQuestions.NONE)
                .build();

        assertThat(text(Map.of("build", BUILD, "confirm", true), away)).contains("away from the chat");
        assertThat(SourceNotes.catalogue(notes()).eventTypes().getFirst().confirmed()).isFalse();
    }

    @Test
    void inStroomsChatAReviewsTableIsTheChatsToShow() {
        // Stroom AI's chat shows a review's table itself (left to the agent, none may be shown): here
        // the user answers the set's form, then is away when the catch-all is put to them.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final UserQuestions answeringOnce = new UserQuestions() {
            private boolean answered;

            @Override
            public boolean canAsk() {
                return !answered;
            }

            @Override
            public ElicitResult ask(final String toolName,
                                    final String callId,
                                    final String intro,
                                    final Map<String, Object> form) {
                answered = true;
                return new ElicitResult(ElicitResult.Action.ACCEPT, McpAnswers.ACCEPT);
            }
        };
        final ToolCallContext chat = ToolCallContext.builder(ToolSession.chat(1))
                .userQuestions(answeringOnce)
                .build();
        assertThat(call(Map.of("build", BUILD, "confirm", true), chat)).containsEntry("status", "needs_showing");

        final Map<String, Object> review = call(Map.of("build", BUILD, "confirm", true), chat);

        assertThat(review).as(String.valueOf(review)).containsEntry("status", "needs_review");
        assertThat(String.valueOf(review.get("table"))).contains("Uncatalogued records");
        assertThat(String.valueOf(review.get("hint"))).startsWith("The chat shows the user this table itself, as it "
                                                                  + "is: don't repeat, restyle or describe it.");
    }

    @Test
    void aDeclinedFormConfirmsNothing() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser declining = BuildToolCalls.declining();
        call(Map.of("build", BUILD, "confirm", true), declining.context());

        assertThat(text(Map.of("build", BUILD, "confirm", true), declining.context())).contains("did not agree");
        assertThat(SourceNotes.catalogue(notes()).eventTypes().getFirst().confirmed()).isFalse();
    }

    @Test
    void aConfirmedCatchAllStaysConfirmedWhenAChangeLeavesFewerUncataloguedAndIsAskedAgainForANewShape() {
        // The catch-all's form isn't asked again at each count of records as event types are added (300, 119, then
        // 28); asked again only where a record it wasn't confirmed for becomes uncatalogued.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), user.context());
        call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "confirmed");
        assertThat(SourceNotes.catalogue(notes()).catchAll().caught()).isNotEmpty();
        final int asked = user.shown().size();

        // The export record catalogued: fewer uncatalogued, the catch-all kept, only the new type put to the user.
        propose(List.of(type("Export-Report", "Export", "high", "export")));
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isTrue();
        call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "confirmed");
        assertThat(user.shown()).hasSize(asked + 1);
        assertThat(user.shown().getLast()).doesNotContain("uncatalogued records");

        // The logon type removed: more records uncatalogued than the catch-all was confirmed for.
        propose(List.of(Map.of("op", "remove", "type_id", "Authenticate-Logon")));
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isFalse();
    }

    @Test
    void confirmingAgainOnceTheSurveyFoundANewUncataloguedShapePutsTheCatchAllToTheUserAgain() {
        // Re-confirmed after the survey found a new kind of event no event type recognises, the catalogue mustn't
        // count as confirmed with its catch-all never put to the user for the new records.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout"),
                type("Export-Report", "Export", "high", "export")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        confirmAll(user);
        final int asked = user.shown().size();
        // Confirmed again with nothing new: done, no form.
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "confirmed");
        assertThat(user.shown()).hasSize(asked);

        withAnUncataloguedRecord();
        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(again).as(String.valueOf(again)).doesNotContainEntry("status", "confirmed");
        assertThat(String.valueOf(again.get("table"))).contains("Uncatalogued records");
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isFalse();
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "confirmed");
        assertThat(user.shown()).hasSize(asked + 1);
        assertThat(user.shown().getLast()).contains("uncatalogued records");
        final Catalogue.CatchAll catchAll = SourceNotes.catalogue(notes()).catchAll();
        assertThat(catchAll.confirmed()).isTrue();
        // The reason the user gave before is kept.
        assertThat(catchAll.allowUnknown()).isEqualTo("Kept as Unknown");
        assertThat(catchAll.caught()).hasSize(2);
    }

    @Test
    void withoutFormsConfirmingAgainOverANewUncataloguedShapeShowsTheCatchAllForReview() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout"),
                type("Export-Report", "Export", "high", "export")));
        confirmAll(user(McpAnswers.ACCEPT));
        withAnUncataloguedRecord();

        final Map<String, Object> again = call(Map.of("build", BUILD, "confirm", true), plain());

        assertThat(again).as(String.valueOf(again)).doesNotContainEntry("status", "confirmed");
        assertThat(String.valueOf(again)).contains("Uncatalogued records");
    }

    @Test
    void aCatchAllConfirmedBeforeItsShapesWereKeptIsNotAskedAgainByConfirming() {
        // Not judged: what it was confirmed for wasn't kept.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Authenticate-Logoff", "Authenticate", "high", "logout"),
                type("Export-Report", "Export", "high", "export")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);
        confirmAll(user);
        final Catalogue confirmed = SourceNotes.catalogue(notes());
        notesTool.recordCatalogue(plain(), BUILD, BUILD, confirmed.withCatchAll(new Catalogue.CatchAll(
                EventType.CONFIRMED, "Kept as Unknown", null)), null);
        withAnUncataloguedRecord();

        assertThat(call(Map.of("build", BUILD, "confirm", true, "stream_ids", List.of(7)), user.context()))
                .containsEntry("status", "confirmed");
    }

    @Test
    void aDeclinedCatchAllTellsTheAgentToAskTheUserAndTheirAnswerIsPutToThemInItsForm() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser accepting = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), accepting.context());
        final Map<String, Object> catchAll = call(Map.of("build", BUILD, "confirm", true), accepting.context());
        assertThat(String.valueOf(catchAll.get("table"))).contains("Uncatalogued records", "Unknown events");

        final String declined = text(Map.of("build", BUILD, "confirm", true), BuildToolCalls.declining().context());

        assertThat(declined).contains("The user declined the catch-all", "Ask the user in the chat what those "
                                      + "records should become", "op: add", "catch_all={translation:",
                "the only place it is confirmed");
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isFalse();

        // Their answer in the chat: another event for those records, put to them in the catch-all's form.
        final Map<String, Object> answer = Map.of("build", BUILD, "confirm", true, "catch_all", Map.of(
                "translation", Map.of("type_id", "Process-Records", "event_detail", "Process", "description",
                        "Other records processed")));
        final Map<String, Object> shown = call(answer, accepting.context());
        assertThat(shown).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(shown.get("table"))).contains("Process-Records events (Process)");
        final Map<String, Object> done = call(answer, accepting.context());

        assertThat(done).containsEntry("status", "confirmed");
        assertThat(accepting.shown().getLast()).contains("Process-Records events (Process)");
        final Catalogue.CatchAll kept = SourceNotes.catalogue(notes()).catchAll();
        assertThat(kept).isEqualTo(new Catalogue.CatchAll("confirmed", null,
                new Catalogue.CatchAll.Translation("Process-Records", "Process", null, "Other records processed"))
                .caughtFor(kept.caught()));
    }

    // A drop mustn't be proposed as an event type ('Drop-PEGAOperational', "sounds like a rule"), nor the
    // catch-all's form say every uncatalogued record would become Unknown, whatever the drops planned.
    @Test
    void dropRulesAreCountedApartAndTheCatchAllSaysWhatIsDroppedAndWhatBecomesUnknown() {
        withAnUncataloguedRecord();
        // The build's latest mapping drops the archive records.
        Mockito.when(builds.latestMapping(Mockito.any(), Mockito.eq(BUILD))).thenReturn(Optional.of(Map.of(
                "drop_when", List.of(Map.of("reason", "archive runs", "when", List.of(Map.of("field", "action",
                        "equals", "archive")))))));
        final Map<String, Object> proposed = propose(List.of(type("Authenticate-Logon", "Authenticate", "high",
                        "login"), type("Authenticate-Logoff", "Authenticate", "high", "logout"),
                withKeys(type(null, null, "high", "export"), "type_id", "Exports", "title", "Exports",
                        "description", "Report exports, not wanted", "drop", true)));
        assertThat(proposed).containsEntry("recorded", true);
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);

        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(String.valueOf(shown.get("table"))).contains("#### High-confidence event types",
                        "| Authenticate | `Authenticate-Logoff` Authenticate Logoff | 8 | action is logout |")
                .doesNotContain("| `Exports`")
                .contains("#### Drop rules (not translated) (1)", "- `Exports` Exports: recognised by action is "
                                                                 + "export; 8 records");
        final Map<String, Object> catchAll = call(Map.of("build", BUILD, "confirm", true), user.context());
        assertThat(user.shown()).singleElement().satisfies(form -> assertThat(form)
                .startsWith("Accept all 2 event types and 1 drop rule, or type your amendments"));
        // The purge and archive records no event type recognises: the archive one dropped by the build's mapping,
        // the purge one Unknown; the exports dropped by the catalogue's drop rule.
        assertThat(String.valueOf(catchAll.get("table")))
                .contains("**Uncatalogued records**: 2 of the sample's records no event type recognises: 1 "
                          + "translated as Unknown events, their fields kept as Data; 1 dropped by the build's "
                          + "mapping's drop rules.")
                .contains("**Drop rules (not translated)**: 8 more of the sample's records, recognised by the "
                          + "catalogue's drop rules.");
        call(Map.of("build", BUILD, "confirm", true, "catch_all", Map.of("allow_unknown", "The user keeps the "
                                                                                          + "rest as Unknown")),
                user.context());
        // Bound to the catch-all's table (above, with what is dropped and what becomes Unknown): its one line.
        assertThat(user.shown().getLast()).isEqualTo("Keep the uncatalogued records (those no event type recognises) "
                                                     + "as Unknown events, their fields kept as Data\n"
                                                     + Consent.DETAILS_ABOVE);
    }

    @Test
    void theCatchAllOverProposalsThatRecordedNothingIsShownAndItsDeclineSendsTheAgentToCorrectThem() {
        // A drop proposal for the uncatalogued records mustn't be refused, the catch-all's form show the same records
        // to become Unknown, the user decline, and the agent be sent back to the same proposal.
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final BuildToolCalls.FormUser accepting = user(McpAnswers.ACCEPT);
        call(Map.of("build", BUILD, "confirm", true), accepting.context());
        assertThat(String.valueOf(call(Map.of("build", BUILD, "confirm", true), accepting.context()).get("table")))
                .contains("Uncatalogued records");

        // Recognised by no condition, though not the only event type: a problem the proposal brings.
        final Map<String, Object> refused = propose(List.of(withKeys(type("Delete-Archives", "Delete", "high",
                null), "recognised_by", List.of(), "drop", true)));

        assertThat(refused).containsEntry("recorded", false);
        assertThat(String.valueOf(refused.get("not_recorded"))).startsWith("Nothing was recorded: the proposals "
                                                                           + "bring problems: ")
                .contains("correct the proposals and send them again")
                .contains("Don't put the catch-all to the user over this catalogue");

        // confirm=true puts the catch-all to the user as ever; declined, the agent is told the proposals were not
        // recorded, and to correct them rather than ask the user again.
        final BuildToolCalls.FormUser declining = BuildToolCalls.declining();
        String declined = text(Map.of("build", BUILD, "confirm", true), declining.context());
        if (!declined.contains("declined")) {
            declined = text(Map.of("build", BUILD, "confirm", true), declining.context());
        }
        assertThat(declined).doesNotContain("isn't put to the user yet");
        assertThat(declining.shown()).anySatisfy(message -> assertThat(message).contains("ncatalogued"));
        assertThat(declined).contains("The user declined the catch-all",
                "Your latest proposals for them were not recorded", "bring problems", "Correct those proposals")
                .doesNotContain("Ask the user in the chat what those records should become");
        assertThat(SourceNotes.catalogue(notes()).catchAll().confirmed()).isFalse();
    }

    @Test
    void aCatchAllTranslationThatCantBeWrittenIsRefused() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));

        assertThat(text(Map.of("build", BUILD, "confirm", true, "catch_all", Map.of("translation",
                Map.of("type_id", "Records"))), user(McpAnswers.ACCEPT).context()))
                .contains("The catch-all's translation can't be written", "type_id", "event_detail")
                .contains("Nothing was changed");
    }

    @Test
    void whatAnEventTypeActsOnIsWrittenOutToTheLeafItsValueGoesIn() {
        // As record_source_notes wrote it for its events: Document becomes Document/Id, as the translation writes it.
        propose(List.of(withKeys(type("Delete-Records", "Delete", "low", "purge"), "affected", "object",
                "affected_as", "Document")));

        assertThat(SourceNotes.catalogue(notes()).eventType("Delete-Records").affectedAs()).isEqualTo("Document/Id");
    }

    @Test
    void anEventTypeNotInTheSampleIsKeptAndSaidToBe() {
        keepDocumentation();
        final Map<String, Object> checked = propose(List.of(type("Authenticate-Logon", "Authenticate", "high",
                "login"), withKeys(type("Unlock-Account", "Update", "high", "unlock"), "basis", "documentation")));

        assertThat(String.valueOf(checked.get("not_in_sample"))).contains("Unlock-Account", "not in the sample");
        assertThat(SourceNotes.catalogue(notes()).eventType("Unlock-Account")).isNotNull();
    }

    @Test
    void documentationAsABasisIsRefusedUntilTheBuildKeepsOrReferencesSome() {
        // Basis documentation needs documentation given (otherwise every event type may be proposed with basis
        // documentation from what the model knew, none given, and promotion then held for documentation that was
        // never there).
        final Map<String, Object> logon = withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"),
                "basis", "documentation");
        final Map<String, Object> logoff = type("Authenticate-Logoff", "Authenticate", "high", "logout");

        final Map<String, Object> refused = propose(List.of(logon, logoff));

        assertThat(refused).containsEntry("recorded", true);
        assertThat(String.valueOf(refused.get("refused"))).contains("Authenticate-Logon",
                "basis documentation is for event types from documentation the build keeps or references",
                "propose it as agent_knowledge", "record_source_notes documents=");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon")).isNull();
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logoff")).isNotNull();

        // Once the build keeps the documentation, the same proposal is recorded.
        keepDocumentation();
        final Map<String, Object> recorded = propose(List.of(logon));
        assertThat(recorded).containsEntry("recorded", true).doesNotContainKey("refused");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").basis())
                .isEqualTo(EventType.DOCUMENTATION);
    }

    @Test
    void aSoleEventTypeIsRecognisedByEveryRecordAndTheCatchAllStillConfirmed() {
        final Map<String, Object> sole = propose(List.of(soleType()));
        assertThat(map(map(sole.get("check")).get("counts"))).containsOnlyKeys("Authenticate-Logon");
        assertThat(list(map(sole.get("check")).get("problems"))).isEmpty();

        confirmAll();

        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.catchAll().confirmed()).isTrue();
        assertThat(kept.eventTypes()).singleElement().satisfies(type -> assertThat(type.confirmed()).isTrue());
    }

    @Test
    void theNotesKeepOneDocWhateverTheSourceIsCalledAndRecordSourceNotesKeepsTheCatalogue() {
        withOwnFeed();
        ShownFirst.execute(notesTool, BuildToolCalls.call(ToolName.RECORD_SOURCE_NOTES.id(),
                JsonUtil.writeValueAsString(Map.of(
                "build", BUILD, "source", BUILD, "summary", "A records app's audit log."), false)), plain());
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        // Notes recorded again afterwards keep the catalogue.
        ShownFirst.execute(notesTool, BuildToolCalls.call(ToolName.RECORD_SOURCE_NOTES.id(),
                JsonUtil.writeValueAsString(Map.of(
                "build", BUILD, "source", BUILD, "summary", "The audit log.", "fields", List.of(Map.of("field",
                        "user", "meaning", "Who acted"))), false)), plain());

        final Map<String, Object> notes = notes();
        assertThat(notes).containsEntry("summary", "The audit log.");
        assertThat(SourceNotes.catalogue(notes).eventType("Authenticate-Logon")).isNotNull();
        assertThat(world.guard().folderContents(BUILD).stream()
                .filter(doc -> FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES))).hasSize(1);
    }


    @Test
    void theListingOfACatalogueReadBackFromAnExistingPipelinePutsItToTheUserNext() {
        // The catalogue read back from the pipeline described in place mustn't be listed with the draft's "propose
        // the source's event types" and its next proposals=, or the agent stops there and the catalogue is never
        // confirmed.
        readBackCatalogue(Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline", Map.of("name", "ACME-Events",
                "uuid", "prod-ev"), InPlaceInduction.IN_PLACE, Map.of(InPlaceInduction.ELEMENT, "translationFilter",
                InPlaceInduction.PRE_PROCESSED, false)));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        assertThat(String.valueOf(listed.get("hint"))).startsWith("These event types are read back from the "
                                                                  + "existing pipeline's XSLT")
                .contains("then confirm=true puts them to the user")
                .doesNotContain("Propose the source's event types");
        assertThat(map(map(map(listed.get("next")).get("call")).get("arguments"))).containsEntry("confirm", true)
                .doesNotContainKey("proposals");
    }

    @Test
    void theListingOfACatalogueTheAgentProposedAsksForProposalsAsBefore() {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        facts.startFrom = Map.of("choice", ExistingTranslations.DRAFT, "pipeline", Map.of("name", "ACME-Events",
                "uuid", "prod-ev"));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        assertThat(String.valueOf(listed.get("hint"))).startsWith("Propose the source's event types");
        assertThat(map(map(map(listed.get("next")).get("call")).get("arguments"))).containsKey("proposals");
    }

    @Test
    void theUncataloguedRecordsOfACatalogueReadBackWithNoCatchAllAreLeftUntranslatedAsTheOriginalLeavesThem() {
        // The catch-all of the catalogue read back from a hand-written pipeline mustn't be put to the user as Unknown
        // events, where the original wrote no Event for them, or the agent adds an Unknown rule to the copy, which
        // writes an extra event.
        withAnUncataloguedRecord();
        readBackCatalogue(Map.of("choice", ExistingTranslations.EXISTING, "pipeline", Map.of("name",
                "ACME-Events", "uuid", "prod-ev")));
        readBackDone();
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);

        Map<String, Object> step = Map.of();
        for (int round = 0; round < 10 && !"confirmed".equals(step.get("status")); round++) {
            step = call(Map.of("build", BUILD, "stream_ids", List.of(7), "confirm", true), user.context());
        }

        assertThat(step).containsEntry("status", "confirmed");
        assertThat(String.join("\n", user.shown())).contains("Leave the uncatalogued records (those no event type "
                                                             + "recognises) untranslated (no Event), as "
                                                             + "'ACME-Events' leaves them")
                .doesNotContain("as Unknown events");
        final Catalogue confirmed = SourceNotes.catalogue(notes());
        assertThat(confirmed.catchAll().confirmed()).isTrue();
        assertThat(confirmed.catchAll().allowUnknown()).isNull();
        // Nothing to draft: the copy's mapping translates the catalogue already.
        assertThat(String.valueOf(step.get("hint"))).contains("The copy's mapping, read back from the existing "
                                                              + "pipeline, translates it already",
                "add no catch-all rule unless the user asks for one").doesNotContain("draft_translation_mapping");
    }

    @Test
    void theUncataloguedRecordsOfACatalogueTheAgentProposedAreKeptAsUnknownAsBefore() {
        withAnUncataloguedRecord();
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login"),
                type("Delete-Records", "Delete", "low", "purge")));
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);

        confirmAll(user);

        assertThat(String.join("\n", user.shown())).contains("Keep the uncatalogued records (those no event type "
                                                             + "recognises) as Unknown events")
                .doesNotContain("untranslated (no Event)");
    }

    @Test
    void aReadBackCatalogueConfirmedWholeIsListedAsAnyOther() {
        readBackCatalogue(Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline", Map.of("name", "ACME-Events",
                "uuid", "prod-ev"), InPlaceInduction.IN_PLACE, Map.of(InPlaceInduction.ELEMENT, "translationFilter",
                InPlaceInduction.PRE_PROCESSED, false)));
        final Catalogue catalogue = SourceNotes.catalogue(notes());
        notesTool.recordCatalogue(plain(), BUILD, BUILD, catalogue.confirmedByUser(Set.of("Authenticate-Logon"))
                .withCatchAllConfirmedByUser(), null);

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        assertThat(String.valueOf(listed.get("hint"))).startsWith("Propose the source's event types");
    }

    // --------------------------------------------------------------------------------


    // Every set confirmed by a user who accepts each form, the catch-all with a reason.
    private void confirmAll() {
        confirmAll(user(McpAnswers.ACCEPT));
    }

    private void confirmAll(final BuildToolCalls.FormUser user) {
        for (int round = 0; round < 40; round++) {
            final Map<String, Object> step = call(Map.of("build", BUILD, "confirm", true, "catch_all",
                    Map.of("allow_unknown", "Kept as Unknown")), user.context());
            if ("confirmed".equals(step.get("status"))) {
                return;
            }
        }
        throw new AssertionError("The catalogue was never confirmed");
    }

    // The build's catalogue as one read back from an existing pipeline's XSLT (proposed, its TypeIds kept), the
    // build starting as given.
    private void readBackCatalogue(final Map<String, Object> startFrom) {
        propose(List.of(type("Authenticate-Logon", "Authenticate", "high", "login")));
        final Catalogue catalogue = SourceNotes.catalogue(notes());
        notesTool.recordCatalogue(plain(), BUILD, BUILD, catalogue.withEventTypes(catalogue.eventTypes().stream()
                .map(EventType::readBack)
                .toList()), null);
        facts.startFrom = startFrom;
    }

    // Four security event types proposed with a drop rule for the operational records mustn't have the whole batch
    // refused again and again for the drop rule alone; nor a lone drop rule with no conditions be recorded, the four
    // sent as changes and lost, and the agent sent on to the translation with no event type kept, a listing of the
    // refused batch showing them as the catalogue.

    @Test
    void whereTheCutHidesASourceTypeTheCatalogueAsksTheLongValuesQuestionOnceAndReadsTheRecordsWhole() {
        // The long values question, asked only by the draft after the catalogue, would come too late: the catalogue
        // would refuse the event type of records whose source type processing's cut hides.
        withCutSourceType();
        final BuildToolCalls.FormUser user = user(Map.of("choice", "Keep them whole (raise the JSON parser's limit "
                                                                   + "to 30,000 characters) (recommended)"));

        // A client over /mcp: the long fields shown first, the form on the next call
        // (within ShownAgain.SHOWN_FRESH_MS of the table being shown, on the clock it is marked by).
        now.set(System.currentTimeMillis());
        final Map<String, Object> showing = call(cutSourceTypeProposal(), user.context());
        assertThat(showing).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(showing.get("table")))
                .startsWith("### Values longer than Stroom's JSON parser keeps");
        assertThat(user.shown()).isEmpty();
        final Map<String, Object> checked = call(cutSourceTypeProposal(), user.context());

        assertThat(user.shown()).singleElement().asString().contains("longer than Stroom's JSON parser keeps")
                .endsWith("The fields are listed above.");
        assertThat(world.records().longValues(BUILD)).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "whole").containsEntry("limit", 30_000));
        assertThat(checked).containsEntry("recorded", true).doesNotContainKey("refused")
                .doesNotContainKey("long_values");
        assertThat(String.valueOf(map(checked.get("check")).get("problems"))).doesNotContain("source type field");

        // Kept: never asked again, by the catalogue (nor by the draft, which reads the same record).
        call(cutSourceTypeProposal(), user.context());
        assertThat(user.shown()).hasSize(1);
    }

    @Test
    void withoutFormsTheCatalogueSaysTheLongValuesQuestionAndTakesTheAnswerAsTheDraftDoes() {
        withCutSourceType();

        final Map<String, Object> asked = call(cutSourceTypeProposal(), plain());

        assertThat(String.valueOf(asked.get("long_values"))).startsWith("Ask the user in the chat: \"Some values "
                                                                        + "are longer than Stroom's JSON parser keeps")
                .contains("then call catalogue_event_types build=acme with long_values=");
        assertThat(world.records().longValues(BUILD)).isEmpty();
        assertThat(asked).containsEntry("recorded", false);

        final Map<String, Object> answered = new LinkedHashMap<>(cutSourceTypeProposal());
        answered.put("long_values", "whole");
        final Map<String, Object> checked = call(answered, plain());

        assertThat(world.records().longValues(BUILD)).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "whole").containsEntry("how", "given"));
        assertThat(checked).containsEntry("recorded", true).doesNotContainKey("long_values");
    }

    @Test
    void withoutFormsTheAnswerSentAloneAsTheQuestionSaysIsKeptAndTheRecordsReadWhole() {
        // The question says to call with the build and long_values alone: that plain call keeps the answer too.
        withCutSourceType();
        call(cutSourceTypeProposal(), plain());

        final Map<String, Object> plainCall = new LinkedHashMap<>(cutSourceTypeProposal());
        plainCall.remove("proposals");
        plainCall.put("long_values", "whole");
        final Map<String, Object> listed = call(plainCall, plain());

        assertThat(world.records().longValues(BUILD)).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "whole").containsEntry("how", "given"));
        assertThat(listed).containsEntry("status", "listed").doesNotContainKey("long_values");
    }

    @Test
    void aChangedLongValuesAnswerIsTakenWithUserChangedWhichTheCatalogueTakes() {
        // A long_values answer other than the one recorded is refused with "call again with user_changed=true": the
        // catalogue takes it, or the call is refused again and again.
        withCutSourceType();
        final Map<String, Object> cut = new LinkedHashMap<>(cutSourceTypeProposal());
        cut.put("long_values", "cut");
        call(cut, plain());
        final Map<String, Object> whole = new LinkedHashMap<>(cutSourceTypeProposal());
        whole.put("long_values", "whole");

        final String refused = text(whole, plain());
        whole.put(DraftTranslationMappingTool.USER_CHANGED_ARG, true);
        final Map<String, Object> changed = call(whole, plain());

        assertThat(refused).contains("call again with user_changed=true");
        assertThat(tool.definition().parameters().properties())
                .containsKey(DraftTranslationMappingTool.USER_CHANGED_ARG);
        assertThat(changed).doesNotContainKey("error");
        assertThat(world.records().longValues(BUILD)).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "whole"));
    }

    // A group of two source types told by a key of the JSON the event field holds, one of whose logons holds a
    // message past the JSON parser's cut: processing can't read that record's source type.
    private void withCutSourceType() {
        Mockito.when(builds.scope(BUILD)).thenReturn(Optional.of(new SourceTypeScope(BUILD, "event>log_type",
                List.of(new SourceTypeRows.Row("Security", SourceTypeRows.VALUE, "Security"),
                        new SourceTypeRows.Row("Integration", SourceTypeRows.VALUE, "Integration")),
                List.of("Security", "Integration"))));
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            final Map<String, Object> event = new LinkedHashMap<>();
            event.put("log_type", i % 2 == 0
                    ? "Security"
                    : "Integration");
            event.put("eventType", "Login");
            event.put("message", "Login failed" + (i == 0
                    ? "p".repeat(10_050)
                    : ""));
            lines.add(pegaLine("login", "user" + i, event));
        }
        Mockito.when(sampleStreamTexts.read(List.of(PEGA_STREAM))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", String.join("\n", lines) + "\n"), List.of()));
    }

    private static Map<String, Object> cutSourceTypeProposal() {
        return Map.of("build", BUILD, "stream_ids", List.of(PEGA_STREAM), "reading", Map.of("input", "json",
                "json_fields", List.of("event")), "proposals", List.of(withKeys(type("Authenticate-Logon",
                "Authenticate", "high", null), "recognised_by", List.of(Map.of("when", List.of(Map.of("field",
                "event", "contains", "Login failed")))))));
    }

    @Test
    void eachProposalIsRecordedOnItsOwnAndOnlyThoseBringingProblemsAreRefused() {
        // The drop rule's condition names a field no record has: it alone is refused, the four recorded.
        final Map<String, Object> checked = proposePega(securityBatch(withKeys(operationalDrop(), "recognised_by",
                List.of(Map.of("when", List.of(Map.of("field", "event.loger_name", "equals", OPERATIONAL)), "names",
                        List.of())))), plain());

        assertThat(checked).containsEntry("recorded", true);
        assertThat(list(checked.get("refused"))).singleElement().satisfies(refused -> assertThat(refused)
                .containsEntry("type_id", "Operational")
                .extractingByKey("why").asString().contains("not recorded", "no record has the field "
                                                                            + "event.loger_name"));
        assertThat(String.valueOf(checked.get("not_recorded"))).startsWith("Not recorded: Operational (refused says "
                                                                           + "why for each)")
                .contains("the rest were recorded");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .containsExactlyInAnyOrder("View-Case", "Update-Case", "Authenticate-Logon", "Delete-Case");
        // Not on to the user while a proposal is refused.
        assertThat(String.valueOf(checked.get("next"))).contains("proposals=<corrections>").doesNotContain("confirm");
    }

    @Test
    void aConditionInsideAHeldFieldTheCutLeavesUnreadableIsRecordedWorthALook() {
        final Map<String, Object> checked = proposePega(securityBatch(operationalDrop()), plain());

        assertThat(checked).containsEntry("recorded", true).doesNotContainKey("not_recorded")
                .doesNotContainKey("refused");
        assertThat(SourceNotes.catalogue(notes()).eventTypes()).extracting(EventType::typeId)
                .contains("View-Case", "Operational");
        // Said as worth a look, naming the tool that asks the user's choice for long values (catalogue_event_types
        // asks it only where the cut hides a source type).
        assertThat(String.valueOf(map(checked.get("check")).get("worth_a_look"))).contains("Operational",
                "couldn't be checked on them", "draft_translation_mapping").doesNotContain("long_values=");
        // Declared for clients without forms, as the draft takes it.
        assertThat(JsonUtil.writeValueAsString(tool.definition(), false)).contains("\"long_values\"",
                "The user's answer to the long values question, where the result asks it without a form.");
        // Kept for the long values' form.
        assertThat(CatalogueEventTypesTool.heldCuts(notes())).singleElement().satisfies(cut -> assertThat(cut)
                .containsEntry("type_id", "Operational").containsEntry("field", "event.logger_name")
                .containsEntry("held", "event").containsEntry("records", 1L).containsEntry("drop", true));
    }

    @Test
    void aLoneDropRuleWithNoConditionsIsRefused() {
        final Map<String, Object> checked = proposePega(List.of(withKeys(operationalDrop(), "recognised_by",
                List.of())), plain());

        assertThat(checked).containsEntry("recorded", false);
        assertThat(String.valueOf(checked.get("not_recorded"))).contains("a drop rule with no conditions drops "
                                                                         + "every record");
        assertThat(SourceNotes.catalogue(notes())).satisfiesAnyOf(
                kept -> assertThat(kept).isNull(),
                kept -> assertThat(kept.eventTypes()).isEmpty());
    }

    @Test
    void changesToEventTypesNeverRecordedSayPlainlyTheyAreNotAndNothingGoesToTheUser() {
        final List<Map<String, Object>> proposals = new ArrayList<>();
        for (final Map<String, Object> type : securityBatch(null)) {
            proposals.add(withKeys(type, "op", "change"));
        }
        proposals.add(operationalDrop());

        final Map<String, Object> checked = proposePega(proposals, plain());

        // The drop rule recorded; the four not, said plainly, with how to send them.
        assertThat(checked).containsEntry("recorded", true);
        assertThat(String.valueOf(checked.get("not_recorded"))).contains("Not in the catalogue, so NOT recorded: "
                                                                         + "View-Case, Update-Case, "
                                                                         + "Authenticate-Logon, Delete-Case: send "
                                                                         + "each as op: add with all its keys.");
        assertThat(list(checked.get("refused"))).hasSize(4).allSatisfy(refused -> assertThat(refused.get("why"))
                .asString().contains("is NOT in the catalogue"));
        assertThat(String.valueOf(checked.get("next"))).doesNotContain("confirm");
    }

    @Test
    void theListingIsOfWhatWasRecordedAndProposalsNotRecordedAreSavedApartMarkedSo() {
        final Map<String, String> files = new LinkedHashMap<>();
        final ToolCallContext context = withWorkspace(files);
        // Every proposal brings a problem: nothing recorded.
        final List<Map<String, Object>> typos = new ArrayList<>();
        for (final Map<String, Object> type : securityBatch(null)) {
            typos.add(withKeys(type, "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "acton",
                    "equals", "x")), "names", List.of()))));
        }

        final Map<String, Object> refused = proposePega(typos, context);

        assertThat(refused).containsEntry("recorded", false).doesNotContainKey("listing");
        assertThat(files).doesNotContainKey("/outputs/catalogue/acme.json");
        assertThat(refused).containsEntry("proposed_listing", "/outputs/catalogue/acme.proposed.json");
        final Map<String, Object> proposed = BuildToolCalls.json(files.get("/outputs/catalogue/acme.proposed.json"));
        assertThat(proposed).containsEntry("recorded", false).containsKey("proposed_catalogue")
                .doesNotContainKey("catalogue");

        // Recorded, the listing is the catalogue's.
        final Map<String, Object> recorded = proposePega(securityBatch(null), context);
        assertThat(recorded).containsEntry("listing", "/outputs/catalogue/acme.json");
        final Map<String, Object> listing = BuildToolCalls.json(files.get("/outputs/catalogue/acme.json"));
        assertThat(listing).containsEntry("recorded", true);
        assertThat(String.valueOf(listing.get("catalogue"))).contains("View-Case");
    }

    @Test
    void aCatalogueKeepingNoEventTypeGoesOnToTheTranslationOnlyOnceTheUserSaysDropEveryRecord() {
        // A drop rule recognising every record by its conditions, recorded alone.
        final Map<String, Object> all = withKeys(operationalDrop(), "recognised_by", List.of(Map.of("when",
                List.of(Map.of("field", "action", "one_of", List.of("view_case", "update_case", "login",
                        "delete_case", "heartbeat"))), "names", List.of())));
        assertThat(proposePega(List.of(all), plain())).containsEntry("recorded", true);
        // The real clock: the drop rules shown first (needs_showing), the form follows on the call made again.
        now.set(System.currentTimeMillis());

        // The user wants records kept: not on to the translation; the agent is to propose event types.
        final BuildToolCalls.FormUser keeping = user(Map.of("value", true, "choice",
                CatalogueEventTypesTool.KEEP_SOME));
        final Map<String, Object> kept = confirmUntilDone(keeping);
        assertThat(kept).containsEntry("status", CatalogueEventTypesTool.NEEDS_EVENT_TYPES);
        assertThat(String.valueOf(kept.get("hint"))).doesNotContain("draft_translation_mapping")
                .contains("Propose the event types to keep");
        assertThat(keeping.shown().getLast()).contains("The catalogue keeps no event type, only a drop rule (listed "
                                                       + "above)", CatalogueEventTypesTool.ALL_DROPPED_QUESTION)
                .doesNotContain("Operational");
        assertThat(world.records().allDropped(BUILD)).isEmpty();
        final StroomBuildFacts facts = stroomFacts();
        assertThat(facts.catalogued(BUILD, notesDocs())).isFalse();
        assertThat(facts.catalogued(notesDocs())).isTrue();

        // They say every record is to be dropped: on to the translation, their answer kept for this catalogue.
        final BuildToolCalls.FormUser dropping = user(Map.of("value", true, "choice",
                CatalogueEventTypesTool.DROP_ALL));
        final Map<String, Object> done = confirmUntilDone(dropping);
        assertThat(done).containsEntry("status", "confirmed");
        assertThat(String.valueOf(done.get("hint"))).contains("draft_translation_mapping");
        assertThat(world.records().allDropped(BUILD)).contains(CatalogueEventTypesTool.droppedDigest(
                SourceNotes.catalogue(notes())));
        assertThat(facts.catalogued(BUILD, notesDocs())).isTrue();

        // The answer is carried with the notes: a build whose record doesn't hold it
        // (a new version's, whose notes were copied) goes on, and isn't asked again.
        final String digest = CatalogueEventTypesTool.droppedDigest(SourceNotes.catalogue(notes()));
        assertThat(CatalogueEventTypesTool.goOnAgreed(notes())).isEqualTo(digest);
        world.records().rememberAllDropped(BUILD, "another catalogue");
        assertThat(facts.catalogued(BUILD, notesDocs())).isTrue();
        assertThat(facts.awaitingGoOn(BUILD, notesDocs())).isFalse();
        assertThat(call(Map.of("build", BUILD, "confirm", true), plain())).containsEntry("status", "confirmed");

        // A changed catalogue asks again: the answer kept is for another.
        final Map<String, Object> confirming = new LinkedHashMap<>(CatalogueEventTypesTool.confirming(notes()));
        confirming.put(CatalogueEventTypesTool.GO_ON, "another catalogue");
        notesTool.recordCatalogue(plain(), BUILD, null, SourceNotes.catalogue(notes()), confirming);
        assertThat(facts.catalogued(BUILD, notesDocs())).isFalse();
        assertThat(facts.awaitingGoOn(BUILD, notesDocs())).isTrue();
    }

    @Test
    void theDropRulesOfACatalogueKeepingNoEventTypeAreListedInTheChatAboveAShortForm() {
        // Form wording short, the drop rules in the chat before the form (not every drop rule named in the form's
        // message, however many).
        final Map<String, Object> all = withKeys(operationalDrop(), "recognised_by", List.of(Map.of("when",
                List.of(Map.of("field", "action", "one_of", List.of("view_case", "update_case", "login",
                        "delete_case", "heartbeat"))), "names", List.of())));
        assertThat(proposePega(List.of(all), plain())).containsEntry("recorded", true);
        final BuildToolCalls.FormUser keeping = user(Map.of("value", true, "choice",
                CatalogueEventTypesTool.KEEP_SOME)).showingTables();

        Map<String, Object> kept = Map.of();
        for (int round = 0; round < 10 && !CatalogueEventTypesTool.NEEDS_EVENT_TYPES.equals(kept.get("status"));
             round++) {
            kept = call(Map.of("build", BUILD, "confirm", true, "catch_all", Map.of("allow_unknown", "Kept")),
                    keeping.chatContext());
        }

        assertThat(kept).containsEntry("status", CatalogueEventTypesTool.NEEDS_EVENT_TYPES);
        final String question = keeping.shown().getLast();
        assertThat(question).startsWith("The catalogue keeps no event type, only a drop rule (listed above)")
                .endsWith(CatalogueEventTypesTool.ALL_DROPPED_QUESTION).doesNotContain("Operational");
        assertThat(question.length()).isLessThan(250);
        assertThat(keeping.chat()).containsSubsequence("table: The catalogue's drop rules:\n\n- Operational",
                "form: " + question);
    }

    @Test
    void aCatalogueOfNothingOrOfDropRulesAloneKeepsNoEventType() {
        final EventType drop = EventType.builder().typeId("Noise").title("Noise").drop(true)
                .basis(EventType.USER_CONFIRMED).confidence("high").status(EventType.CONFIRMED).build();
        final EventType kept = EventType.builder().typeId("View-Case").title("View case")
                .basis(EventType.AGENT_KNOWLEDGE).confidence("high").status(EventType.CONFIRMED).build();

        // No entries: every record the catch-all's, written as Unknown: asked too.
        assertThat(CatalogueEventTypesTool.keepsNoEventType(new Catalogue(List.of(), Catalogue.CatchAll.PROPOSED,
                Catalogue.Scope.NONE))).isTrue();
        assertThat(CatalogueEventTypesTool.keepsNoEventType(new Catalogue(List.of(drop), Catalogue.CatchAll.PROPOSED,
                Catalogue.Scope.NONE))).isTrue();
        assertThat(CatalogueEventTypesTool.keepsNoEventType(new Catalogue(List.of(drop, kept),
                Catalogue.CatchAll.PROPOSED, Catalogue.Scope.NONE))).isFalse();
    }

    @Test
    void anEmptyCatalogueGoesOnToTheTranslationOnlyOnceTheUserSaysEveryRecordIsTheCatchAlls() {
        // No event types catalogued, every record written as Unknown, asked first.
        propose(List.of(type("Export-Report", "Export", "high", "export")));
        assertThat(propose(List.of(Map.of("op", "remove", "type_id", "Export-Report")))).containsEntry("recorded",
                true);
        final BuildToolCalls.FormUser keeping = user(Map.of("value", true, "choice",
                CatalogueEventTypesTool.KEEP_SOME));
        final Map<String, Object> kept = confirmUntilDone(keeping);
        assertThat(kept).as("kept: %s", kept).containsEntry("status", CatalogueEventTypesTool.NEEDS_EVENT_TYPES);
        assertThat(keeping.shown().getLast()).contains("No event types are catalogued: every record would be "
                                                       + "translated as Unknown events. Go on?")
                .containsOnlyOnce("No event types are catalogued");
        assertThat(stroomFacts().catalogued(BUILD, notesDocs())).isFalse();

        final BuildToolCalls.FormUser going = user(Map.of("value", true, "choice",
                CatalogueEventTypesTool.ALL_TO_CATCH_ALL));
        final Map<String, Object> done = confirmUntilDone(going);
        assertThat(done).containsEntry("status", "confirmed");
        assertThat(String.valueOf(done.get("hint"))).contains("draft_translation_mapping");
        assertThat(stroomFacts().catalogued(BUILD, notesDocs())).isTrue();
    }

    @Test
    void aProblemInARecordedEventTypeNamesTheProposalsLikelyToHaveBroughtIt() {
        // Nothing recorded, but the agent told which proposals to send again without or narrow.
        propose(List.of(soleType()));

        final Map<String, Object> refused = propose(List.of(type("Authenticate-Logoff", "Authenticate", "high",
                "logout"), type("Export-Report", "Export", "high", "export")));

        assertThat(refused).containsEntry("recorded", false);
        assertThat(String.valueOf(refused.get("not_recorded"))).contains("The problems are in event types already "
                                                                         + "recorded (Authenticate-Logon)",
                "likely: Authenticate-Logoff (alone it brings them; it overlaps Authenticate-Logon on 8 sample "
                + "records); Export-Report (alone it brings them; it overlaps Authenticate-Logon on 8 sample "
                + "records)", "Send the proposals again without them, or narrow them.");
    }

    @Test
    void withoutFormsDroppingEveryRecordIsAgreedThroughItsReviewId() {
        final Map<String, Object> all = withKeys(operationalDrop(), "recognised_by", List.of(Map.of("when",
                List.of(Map.of("field", "action", "one_of", List.of("view_case", "update_case", "login",
                        "delete_case", "heartbeat"))), "names", List.of())));
        proposePega(List.of(all), plain());
        // Each set agreed through its review id, until the question of dropping every record.
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 10 && !String.valueOf(step.get("hint")).contains("every record is dropped");
             round++) {
            final Map<String, Object> arguments = new LinkedHashMap<>();
            arguments.put("build", BUILD);
            arguments.put("confirm", true);
            arguments.put("catch_all", Map.of("allow_unknown", "Kept"));
            if (step.get("review_id") != null) {
                arguments.put("reviewed", step.get("review_id"));
            }
            step = call(arguments, plain());
        }

        assertThat(String.valueOf(step.get("hint"))).contains("every record is dropped").doesNotContain(
                "draft_translation_mapping follows");
        final Map<String, Object> done = call(Map.of("build", BUILD, "confirm", true, "reviewed",
                step.get("review_id")), plain());
        assertThat(done).containsEntry("status", "confirmed");
        assertThat(world.records().allDropped(BUILD)).isPresent();
    }

    @Test
    void theStreamsGivenAreReadWithinTheCatalogueBudgetAndTheRestAreSaid() {
        // A call's reading is bounded by the catalogue's reading budget (in MB of
        // text, each stream counted at its size up to the most read of a stream), not a fixed number of streams.
        final List<Long> ids = LongStream.rangeClosed(100, 121).boxed().toList();
        Mockito.when(sampleStreamTexts.costs()).thenReturn(costs(1_000_000L, 20_000_000L));
        Mockito.when(sampleStreamTexts.read(ids.subList(0, 20))).thenReturn(
                new SampleStreamTexts.Texts(Map.of("stream 100", sample()), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", ids), plain());

        assertThat(listed).containsEntry("status", "listed");
        assertThat(String.valueOf(listed.get("stream_ids_cut"))).isEqualTo("2 of the stream_ids given not read "
                                                                           + "whole, past the catalogue's reading "
                                                                           + "budget (20 MB): [120, 121]");
        Mockito.verify(sampleStreamTexts).read(ids.subList(0, 20));
    }

    @Test
    void moreThanTwentyStreamsGivenAreReadWhenTheBudgetHoldsThem() {
        final List<Long> ids = LongStream.rangeClosed(100, 129).boxed().toList();
        Mockito.when(sampleStreamTexts.costs()).thenReturn(costs(10_000L, 25_000_000L));
        Mockito.when(sampleStreamTexts.read(ids)).thenReturn(
                new SampleStreamTexts.Texts(Map.of("stream 100", sample()), List.of()));

        final Map<String, Object> listed = call(Map.of("build", BUILD, "stream_ids", ids), plain());

        assertThat(listed).containsEntry("status", "listed").doesNotContainKey("stream_ids_cut");
        Mockito.verify(sampleStreamTexts).read(ids);
    }

    // Every stream costing the same.
    private static SampleCover.Costs costs(final long each, final long budget) {
        return new SampleCover.Costs() {
            @Override
            public long cost(final long streamId) {
                return each;
            }

            @Override
            public long budget() {
                return budget;
            }
        };
    }

    @Test
    void callsWithTheSameInputsShareTheirReadingAndAChangedStreamIsReadAfresh() {
        // Otherwise each re-send of the same proposals reads the same records again, some 9 seconds a call.
        final CatalogueReadings readings = new CatalogueReadings();
        tool.setCatalogueReadings(readings);

        final Map<String, Object> first = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());
        final Map<String, Object> again = call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        assertThat(readings.size()).isEqualTo(1);
        assertThat(again.get("evidence")).isEqualTo(first.get("evidence"));
        // A proposal checked, then sent again: the same result over the reading kept.
        final Map<String, Object> proposed = propose(List.of(type("Authenticate-Logon", "Authenticate", "high",
                "login")));
        assertThat(propose(List.of(Map.of("op", "change", "type_id", "Authenticate-Logon", "title",
                "Authenticate Logon")))).containsEntry("check", proposed.get("check"));
        assertThat(readings.size()).isEqualTo(1);
        // The reading kept is looked up before the streams are read, so nothing is read again.
        Mockito.verify(sampleStreamTexts, Mockito.times(1)).read(List.of(7L));

        withAnUncataloguedRecord();
        call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());
        assertThat(readings.size()).isEqualTo(2);
        Mockito.verify(sampleStreamTexts, Mockito.times(2)).read(List.of(7L));
    }

    @Test
    void aReadingKeptIsNotUsedOnceWhatDecidesTheRecordsReadHasChanged() {
        final CatalogueReadings readings = new CatalogueReadings();
        tool.setCatalogueReadings(readings);
        call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());

        // The survey found more of the feed's kinds of event, whose examples may be read.
        Mockito.when(builds.surveyStatesInBuild(BUILD)).thenReturn(List.of(Map.of("streams_read", List.of(7),
                "shapes", Map.of("kv:action=login", Map.of("count", 8, "locations", List.of(Map.of("stream", 7,
                        "part", 0, "record", 0)))))));
        call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());
        // The user's reading limits, or whose permissions the streams are read with.
        Mockito.when(sampleStreamTexts.readingKey(List.of(7L))).thenReturn(List.of("another user"));
        call(Map.of("build", BUILD, "stream_ids", List.of(7)), plain());
        // A Data Splitter given.
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "splitter", Map.of("kind", "delimited", "delimiter",
                " ", "positional", true)), plain());

        assertThat(readings.size()).isEqualTo(4);
        Mockito.verify(sampleStreamTexts, Mockito.times(4)).read(List.of(7L));
    }

    @Test
    void theCallSaysWhatItIsReadingAndChecking() {
        // A 100 s call mustn't say nothing while it reads and checks.
        final List<String> said = new CopyOnWriteArrayList<>();
        final ToolCallContext context = ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP,
                        "mcp-session-progress", new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .progress(said::add)
                .build();

        call(Map.of("build", BUILD, "stream_ids", List.of(7)), context);

        assertThat(said).contains("Reading 1 sample stream(s)", "Reading the sample's records as processing will")
                .anySatisfy(message -> assertThat(message).matches("Checking \\d+ records"));
    }

    // --------------------------------------------------------------------------------
    // The PEGA sample's records: three records of each security action, and five health checks, one of
    // whose held event is past the JSON parser's cut.

    private Map<String, Object> proposePega(final List<Map<String, Object>> proposals,
                                            final ToolCallContext context) {
        Mockito.when(sampleStreamTexts.read(List.of(PEGA_STREAM))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", pegaSample()), List.of()));
        return call(Map.of("build", BUILD, "stream_ids", List.of(PEGA_STREAM), "proposals", proposals, "reading",
                Map.of("input", "json", "json_fields", List.of("event"))), context);
    }

    // confirm=true until the catalogue is confirmed, or the user is asked about a catalogue keeping no event type.
    private Map<String, Object> confirmUntilDone(final BuildToolCalls.FormUser user) {
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 10; round++) {
            step = call(Map.of("build", BUILD, "confirm", true, "catch_all", Map.of("allow_unknown", "Kept")),
                    user.context());
            if ("confirmed".equals(step.get("status"))
                || CatalogueEventTypesTool.NEEDS_EVENT_TYPES.equals(step.get("status"))) {
                return step;
            }
        }
        return step;
    }

    // The build's facts as Stroom reads them, over the source notes written here.
    private StroomBuildFacts stroomFacts() {
        return new StroomBuildFacts(null, world.records(), world.documentAccess, null, null, null, null, null, null,
                null, null, null, null);
    }

    // The build's source notes doc, as the plan lists the build's docs.
    private List<Map<String, Object>> notesDocs() {
        return world.guard().folderContents(BUILD).stream()
                .filter(doc -> FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES))
                .map(doc -> Map.<String, Object>of("type", doc.docRef().getType(), "name", doc.name(), "uuid",
                        doc.docRef().getUuid()))
                .toList();
    }

    private ToolCallContext withWorkspace(final Map<String, String> files) {
        final ChatWorkspace chatWorkspace = Mockito.mock(ChatWorkspace.class);
        Mockito.when(chatWorkspace.write(Mockito.anyInt(), Mockito.any(WorkspacePath.class), Mockito.anyString(),
                Mockito.any())).thenAnswer(inv -> {
                    files.put(inv.getArgument(1).toString(), inv.getArgument(2));
                    return files.size();
                });
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .workspace(new SessionWorkspace(chatWorkspace, 1))
                .build();
    }

    // The four security event types, and the drop rule given (none: left out).
    private static List<Map<String, Object>> securityBatch(final Map<String, Object> drop) {
        final List<Map<String, Object>> out = new ArrayList<>();
        out.add(securityType("View-Case", "View", "view_case", List.of(Map.of("path", "Object/Id", "field",
                "user"))));
        out.add(securityType("Update-Case", "Update", "update_case", List.of(Map.of("path", "After/Object/Id",
                "field", "user"))));
        out.add(securityType("Authenticate-Logon", "Authenticate", "login", List.of(Map.of("path", "Action", "value",
                "Logon"), Map.of("path", "User/Id", "field", "user"))));
        out.add(securityType("Delete-Case", "Delete", "delete_case", List.of(Map.of("path", "Object/Id", "field",
                "user"))));
        if (drop != null) {
            out.add(drop);
        }
        return out;
    }

    private static Map<String, Object> securityType(final String typeId,
                                                    final String eventDetail,
                                                    final String action,
                                                    final List<Map<String, Object>> placements) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("op", "add");
        out.put("type_id", typeId);
        out.put("title", typeId.replace('-', ' '));
        out.put("description", "Test: " + typeId);
        out.put("event_detail", eventDetail);
        out.put("basis", "agent_knowledge");
        out.put("confidence", "high");
        out.put("placements", placements);
        out.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", action)),
                "names", List.of())));
        return out;
    }

    // The drop rule for the operational records, by their logger inside the held event.
    private static Map<String, Object> operationalDrop() {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("op", "add");
        out.put("type_id", "Operational");
        out.put("title", "Operational");
        out.put("description", "Health checks, not wanted");
        out.put("confidence", "high");
        out.put("drop", true);
        out.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "event.logger_name", "equals",
                OPERATIONAL)), "names", List.of())));
        return out;
    }

    private static String pegaSample() {
        final List<String> lines = new ArrayList<>();
        for (final String action : List.of("view_case", "update_case", "login", "delete_case")) {
            for (int i = 0; i < 3; i++) {
                lines.add(pegaLine(action, "user" + i, Map.of("logger_name", "audit.Security")));
            }
        }
        for (int i = 0; i < 5; i++) {
            final Map<String, Object> event = new LinkedHashMap<>();
            event.put("logger_name", OPERATIONAL);
            event.put("detail", i == 0
                    ? "p".repeat(10_050)
                    : "ok");
            lines.add(pegaLine("heartbeat", "svc", event));
        }
        return String.join("\n", lines) + "\n";
    }

    private static String pegaLine(final String action, final String user, final Map<String, Object> event) {
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("action", action);
        record.put("user", user);
        record.put("event", JsonUtil.writeValueAsString(event, false));
        return JsonUtil.writeValueAsString(record, false);
    }

    // The build's own feed, which its source notes are named for (record_source_notes refuses a build with none).
    private void withOwnFeed() {
        if (facts.docs.stream().noneMatch(doc -> "Feed".equals(doc.get("type")))) {
            facts.docs.add(FakeBuildFacts.doc("Feed", "f", "ACME-OWN"));
        }
    }

    // The build's copy of the existing pipeline, its XSLT read back (its mapping kept): nothing waits for it.
    private void readBackDone() {
        facts.docs.add(FakeBuildFacts.doc("Pipeline", "ev", "ACME-Events-V1.1", "version_of", "prod-ev"));
        facts.docs.add(FakeBuildFacts.doc("XSLT", "x", "ACME-Events-V1.1", "version_of", "prod-x"));
        facts.stages = Map.of("ev", "translation");
        facts.mappings = Map.of("x", FakeBuildFacts.kept("translation", Map.of()));
    }

    // The sample with one more record, whose action no event type the tests propose recognises.
    private void withAnUncataloguedRecord() {
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample() + "time=2026-11-06T09:31:00Z action=archive user=user1 host=web2 "
                                   + "level=INFO src=10.0.0.2 object=rec-98\n"), List.of()));
        // Its text changed as only a stream still being written to changes: its status time with it.
        Mockito.when(sampleStreamTexts.readingKey(List.of(7L))).thenReturn(List.of("stream 7 written to since"));
    }

    // The vendor's documentation the user gave, kept in the build's source notes (of its own feed, as notes are
    // refused for a build with no feed yet).
    private void keepDocumentation() {
        withOwnFeed();
        ShownFirst.execute(notesTool, BuildToolCalls.call(ToolName.RECORD_SOURCE_NOTES.id(),
                JsonUtil.writeValueAsString(Map.of(
                "build", BUILD, "source", BUILD, "summary", "A records app's audit log.", "documents", List.of(Map.of(
                        "title", "Event codes", "text", "unlock: an account unlocked; login: a user logged on"))),
                false)), plain());
    }

    @Test
    void theReviewsQuestionOfAnActionElementIsPutToTheUserWhenTheSetIsConfirmed() {
        // The agent noted the review's question but gave no doubt: the user is asked in the set's Worth a look all the
        // same, and accepting the set settles it.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("action question model", question ->
                question.system().startsWith("You review")
                        ? "{\"action_element\": {\"verdict\": \"change\", \"should_be\": \"Authorise\", "
                          + "\"why\": \"A logon here grants a session.\"}, \"fields\": [], \"missing\": []}"
                        : "{}");
        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));
        assertThat(checked).containsEntry("recorded", true);
        assertThat(String.valueOf(checked.get(CatalogueEventTypesTool.REVIEW)))
                .contains("is Authorise a better action element than Authenticate?");
        final BuildToolCalls.FormUser user = user(McpAnswers.ACCEPT);

        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true), user.context());

        assertThat(shown).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(shown.get("table"))).contains("#### Worth a look (1 high-confidence event type)",
                "the review asks whether Authorise fits better than Authenticate (A logon here grants a session): "
                + "accept, or type 'Authenticate-Logon as Authorise'");
        final List<String> hints = new ArrayList<>();
        for (int round = 0; round < 10; round++) {
            final Map<String, Object> step = call(Map.of("build", BUILD, "confirm", true, "catch_all",
                    Map.of("allow_unknown", "Kept as Unknown")), user.context());
            hints.add(String.valueOf(step.get("hint")));
            if ("confirmed".equals(step.get("status"))) {
                break;
            }
        }
        assertThat(hints).anySatisfy(hint -> assertThat(hint).startsWith("The user accepted Authenticate-Logon as "
                                                                         + "they are"));
    }

    @Test
    void withNoReviewNoQuestionOfAnActionElementIsPutToTheUser() {
        propose(List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon")));

        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true), user(McpAnswers.ACCEPT)
                .context());

        assertThat(String.valueOf(shown.get("table"))).doesNotContain("the review asks");
        assertThat(map(notes().get(RecordSourceNotesTool.CONFIRMING)))
                .doesNotContainKey(CatalogueEventTypesTool.REVIEW_QUESTIONS);
    }

    @Test
    void theReviewsQuestionsAreKeptByTypeAsTheReviewLastAskedThem() {
        final Map<String, Object> confirming = new LinkedHashMap<>();
        confirming.put(CatalogueEventTypesTool.REVIEW_QUESTIONS, Map.of(
                "Gone-Type", Map.of("written", "View", "should_be", "Send", "why", "x"),
                "Kept-Type", Map.of("written", "View", "should_be", "Send", "why", "y"),
                "Answered-Type", Map.of("written", "View", "should_be", "Send", "why", "z")));
        final Catalogue catalogue = Catalogue.fromJson(Map.of("event_types", List.of(eventTypeJson("Kept-Type"),
                eventTypeJson("Answered-Type"), eventTypeJson("New-Type"))));

        final boolean changed = CatalogueEventTypesTool.withReviewQuestions(confirming,
                new FocusedJudge.ActionQuestions(Set.of("Answered-Type", "New-Type"), Map.of("New-Type",
                        new CatalogueSummary.ReviewQuestion("Authorise", "Update", "w"))), catalogue);

        // Gone from the catalogue: removed; not reviewed this time (its review couldn't be had): kept; reviewed with
        // no question now: removed; a new question added.
        assertThat(changed).isTrue();
        assertThat(map(confirming.get(CatalogueEventTypesTool.REVIEW_QUESTIONS))).containsOnlyKeys("Kept-Type",
                "New-Type");
        assertThat(CatalogueEventTypesTool.withReviewQuestions(confirming, new FocusedJudge.ActionQuestions(Set.of(),
                Map.of()), catalogue)).isFalse();
    }

    private static Map<String, Object> eventTypeJson(final String typeId) {
        return Map.of("type_id", typeId, "title", typeId, "description", "An event.", "event_detail", "Authorise",
                "recognised_by", List.of(Map.of("when", List.of(Map.of("field", "Operation", "equals", typeId)),
                        "names", List.of())), "basis", "agent_knowledge", "confidence", "high");
    }

    @Test
    void theReviewsFixedOutcomeIsAppliedForTheAgent() {
        // A failed logon's Success, false by the review, would never be written if only its moves were applied.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("fixed-value model", question ->
                question.system().startsWith("You review")
                        ? "{\"missing\": [{\"path\": \"Outcome/Success\", \"how\": \"a fixed value\", "
                          + "\"value\": \"false\", \"confidence\": \"high\"}]}"
                        : "{}");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-LogonFailed", "Authenticate", "high", "login"), "action",
                        "Logon"))),
                withSideCalls(sideCalls));

        assertThat(checked).containsEntry("recorded", true);
        assertThat(map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW)).get("applied"))
                .isEqualTo(List.of("Authenticate-LogonFailed: the fixed value false -> Outcome/Success"));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-LogonFailed").placements())
                .anySatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Success")
                        .containsEntry("value", "false"));
    }

    @Test
    void theFieldsLeftAsDataWithoutAReasonAreNotShownInTheChat() {
        // The chat shows the set without them.
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample().replace("object=rec-99", "object=rec-99 table=orders reason=retention")),
                List.of()));
        propose(List.of(type("Delete-Records", "Delete", "low", "purge")));

        final Map<String, Object> shown = call(Map.of("build", BUILD, "confirm", true),
                user(McpAnswers.ACCEPT).context());

        assertThat(shown).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(shown.get("table"))).doesNotContain("Fields left as Data without a reason",
                "| Event type | Field | Records |");
    }

    @Test
    void aPlacementToCheckTheCheckRefusesIsHeldBackNotPutToTheUser() {
        // A path the schema hasn't mustn't be put to the user, who couldn't keep it.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("refused-check model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"level\": \"NoSuchElement/Name\"}");
            }
            return question.system().startsWith("You vet")
                    ? "[{\"id\": 1, \"verdict\": \"check\", \"reason\": \"Unsure\"}]"
                    : "{}";
        });

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview).doesNotContainKey("to_check");
        assertThat(String.valueOf(byReview.get("held_back")))
                .startsWith("[Authenticate-Logon: level -> NoSuchElement/Name (");
        assertThat(DoubtedPlacements.open(map(notes().get(RecordSourceNotesTool.CONFIRMING)),
                SourceNotes.catalogue(notes()))).isEmpty();
    }

    @Test
    void aPlacementToCheckThatAloneFillsARequiredElementIsAppliedAndStillPutToTheUser() {
        // Send's required Source filled only by a doubted placement: left as Data every event of the type would be
        // invalid, so the agent places it anyway, and the user mustn't be told it was left as Data.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("required-check model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"object\": \"Object/Id\"}");
            }
            return question.system().startsWith("You vet")
                    ? "[{\"id\": 1, \"verdict\": \"check\", \"reason\": \"Maybe the object\"}]"
                    : "{}";
        });
        final Map<String, Object> view = type("View-Thing", "View", "high", "login");
        view.remove("placements");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(view)), withSideCalls(sideCalls));

        assertThat(map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW))).containsEntry("to_check", List.of(
                "View-Thing: object -> Object/Id (Maybe the object), applied: the schema requires its element"));
        assertThat(SourceNotes.catalogue(notes()).eventType("View-Thing").placements())
                .anySatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Object/Id"));
        // Applied, it isn't asked about again once every set is confirmed, nor listed as not applied.
        assertThat(map(map(notes().get(RecordSourceNotesTool.CONFIRMING))
                .get(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK))).isEmpty();
    }

    @Test
    void aPlacementToCheckForARequiredElementThatSomeRecordsLeaveEmptyIsNotApplied() {
        // Applied, the records without the field fail the schema, and a made-up default is the agent's way out.
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample().replace("object=rec-3\n", "\n")), List.of()));
        final ModelSideCalls sideCalls = new AnsweringSideCalls("required-partial model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"object\": \"Object/Id\"}");
            }
            return question.system().startsWith("You vet")
                    ? "[{\"id\": 1, \"verdict\": \"check\", \"reason\": \"Maybe the object\"}]"
                    : "{}";
        });
        final Map<String, Object> view = type("View-Thing", "View", "high", "login");
        view.remove("placements");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(view)), withSideCalls(sideCalls));

        assertThat(map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW))).containsEntry("to_check", List.of(
                "View-Thing: object -> Object/Id (Maybe the object)"));
        assertThat(SourceNotes.catalogue(notes()).eventType("View-Thing").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Object/Id"));
    }

    @Test
    void aKeptPlacementThatAloneFillsARequiredElementInOnlySomeRecordsIsPutToTheUserNotApplied() {
        // Applied, the records without it fail the schema (an inbox rule's MoveToFolder, held only by rules that move
        // mail, placed as Create's object).
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample().replace("object=rec-3\n", "\n")), List.of()));
        final ModelSideCalls sideCalls = new AnsweringSideCalls("required-partial-kept model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"object\": \"Object/Id\"}");
            }
            return question.system().startsWith("You vet")
                    ? "[{\"id\": 1, \"verdict\": \"keep\", \"reason\": \"The object\"}]"
                    : "{}";
        });
        final Map<String, Object> view = type("View-Thing", "View", "high", "login");
        view.remove("placements");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(view)), withSideCalls(sideCalls));

        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview).as(String.valueOf(byReview)).doesNotContainKey("applied");
        assertThat(JsonValues.strings(byReview.get("to_check"))).singleElement().asString()
                .startsWith("View-Thing: object -> Object/Id (fills an element the schema requires in only ")
                .contains(" records: the rest would fail the schema");
        assertThat(SourceNotes.catalogue(notes()).eventType("View-Thing").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Object/Id"));
    }

    @Test
    void aKeptPlacementThatEveryRecordFillsIsStillApplied() {
        final ModelSideCalls sideCalls = new AnsweringSideCalls("required-whole-kept model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"object\": \"Object/Id\"}");
            }
            return question.system().startsWith("You vet")
                    ? "[{\"id\": 1, \"verdict\": \"keep\", \"reason\": \"The object\"}]"
                    : "{}";
        });
        final Map<String, Object> view = type("View-Thing", "View", "high", "login");
        view.remove("placements");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(view)), withSideCalls(sideCalls));

        assertThat(map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW))).containsEntry("applied", List.of(
                "View-Thing: object -> Object/Id"));
    }

    @Test
    void anUnvettedPlacementForARequiredElementThatSomeRecordsLeaveEmptyStaysNotVetted() {
        Mockito.when(sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", sample().replace("object=rec-3\n", "\n")), List.of()));
        final ModelSideCalls sideCalls = new AnsweringSideCalls("required-partial-unvetted model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"object\": \"Object/Id\"}");
            }
            if (question.system().startsWith("You vet")) {
                throw new ModelSideCalls.SideCallException("the model is down");
            }
            return "{}";
        });
        final Map<String, Object> view = type("View-Thing", "View", "high", "login");
        view.remove("placements");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(view)), withSideCalls(sideCalls));

        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview).as(String.valueOf(byReview)).doesNotContainKey("to_check")
                .containsEntry("not_vetted", List.of("View-Thing: object -> Object/Id"));
        assertThat(SourceNotes.catalogue(notes()).eventType("View-Thing").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Object/Id"));
    }

    @Test
    void aPlacementAppliedForTheAgentThatItRemovesIsNotAppliedAgain() {
        // An override sticks. The side call's answer is kept by its question, so unless the
        // removal is remembered the next check would apply the same placement again.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("undo model", question ->
                question.system().startsWith("You review")
                        ? "{\"missing\": [{\"path\": \"Outcome/Success\", \"how\": \"a fixed value\", "
                          + "\"value\": \"false\", \"confidence\": \"high\"}]}"
                        : "{}");
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-LogonFailed", "Authenticate", "high", "login"), "action",
                        "Logon"))),
                withSideCalls(sideCalls));

        final Map<String, Object> undone = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(Map.of("op", "change", "type_id", "Authenticate-LogonFailed", "placements",
                        List.of(Map.of("path", "Outcome/Success", "remove", true))))),
                withSideCalls(sideCalls));

        assertThat(undone).containsEntry("recorded", true);
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-LogonFailed").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Success"));
    }

    @Test
    void theLooksPlacementTheVettingDoubtsIsPutToTheUserNotAppliedAndNotSuggestedAgain() {
        // One doubted is listed above the set's table, applied only if the user keeps it, and not suggested again
        // once set aside.
        final ModelSideCalls sideCalls = vettingSideCalls("doubting model", "check", "A level, not a description");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        assertThat(checked).containsEntry("recorded", true);
        assertThat(map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW))).doesNotContainKey("applied")
                .containsEntry("to_check", List.of("Authenticate-Logon: level -> Outcome/Description (A level, not "
                                                   + "a description)"));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
        assertThat(DoubtedPlacements.open(map(notes().get(RecordSourceNotesTool.CONFIRMING)),
                SourceNotes.catalogue(notes()))).singleElement().satisfies(one -> {
                    assertThat(one.field()).isEqualTo("level");
                    assertThat(one.element()).isEqualTo("Outcome/Description");
                    assertThat(one.why()).isEqualTo("A level, not a description");
                });

        final Map<String, Object> again = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(Map.of("op", "change", "type_id", "Authenticate-Logon", "description", "A logon."))),
                withSideCalls(sideCalls));

        assertThat(again).doesNotContainKey(CatalogueEventTypesTool.APPLIED_BY_REVIEW);
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
    }

    @Test
    void theDoubtedPlacementsAreAskedInOneFormOnceEverySetIsConfirmedAndAppliedByDefault() {
        // Not asked set by set: one short form once every set and the catch-all are confirmed, its table shown
        // first, applying them the default.
        final ModelSideCalls sideCalls = vettingSideCalls("doubting model", "check", "A level, not a description");
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));
        // The real clock: the table shown first (needs_showing), the form follows on the call made again.
        now.set(System.currentTimeMillis());
        final BuildToolCalls.FormUser user = user(Map.of("value", true, "amendments", "Accept all 1 event types",
                DoubtedPlacements.ARG, ""));

        final List<Map<String, Object>> steps = new ArrayList<>();
        for (int round = 0; round < 10 && (steps.isEmpty() || !"confirmed".equals(steps.getLast().get("status")));
             round++) {
            steps.add(call(Map.of("build", BUILD, "confirm", true, "catch_all", Map.of("allow_unknown", "Kept")),
                    user.context()));
        }
        final Map<String, Object> done = steps.getLast();

        assertThat(done).containsEntry("status", "confirmed");
        assertThat(map(done.get(DoubtedPlacements.ARG))).containsEntry("applied",
                List.of("Authenticate-Logon: level -> Outcome/Description"));
        final EventType logon = SourceNotes.catalogue(notes()).eventType("Authenticate-Logon");
        assertThat(logon.placements())
                .anySatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
        assertThat(logon.confirmed()).isTrue();
        // Not listed set by set.
        assertThat(steps).noneSatisfy(step -> assertThat(String.valueOf(step.get("table")))
                .contains("Placements to check"));
        // The table shown first, above the form, the form's own words short and plain.
        assertThat(steps.get(steps.size() - 2)).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(steps.get(steps.size() - 2).get("table"))).contains(
                "| Event type | Field | Suggested element | Why it's doubtful |",
                "| `Authenticate-Logon` | level | Outcome/Description | A level, not a description |");
        final String message = user.shown().getLast();
        assertThat(message).doesNotContain("|", "**");
        assertThat(message.length()).isLessThan(250);
        // Giving corrections last, showing the box: no "Another answer".
        assertThat(options(map(map(user.schemas().getLast().get("properties")).get(DoubtedPlacements.ARG))))
                .containsExactly("Apply it (recommended)", "Leave them as Data", "Give corrections");
        // Asked once: confirmed again, no form.
        final int forms = user.shown().size();
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "confirmed");
        assertThat(user.shown()).hasSize(forms);
    }

    @Test
    void theDoubtedPlacementsLeftAsDataAreNotAskedAgainAndStayListedForTheDocumentation() {
        final ModelSideCalls sideCalls = vettingSideCalls("doubting model", "check", "A level, not a description");
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));
        // The real clock: the table shown first (needs_showing), the form follows on the call made again.
        now.set(System.currentTimeMillis());
        final BuildToolCalls.FormUser user = user(Map.of("value", true, "amendments", "Accept all 1 event types",
                DoubtedPlacements.ARG, DoubtedPlacements.LEAVE_AS_DATA));

        final Map<String, Object> done = confirmUntilDone(user);

        assertThat(done).containsEntry("status", "confirmed");
        assertThat(map(done.get(DoubtedPlacements.ARG))).containsEntry("left_as_data",
                List.of("Authenticate-Logon: level -> Outcome/Description"));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
        assertThat(FieldMappingSections.suggestedNotApplied(notes())).containsExactly(Map.entry("Authenticate-Logon",
                List.of("level -> Outcome/Description (A level, not a description)")));
        final int forms = user.shown().size();
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context())).containsEntry("status",
                "confirmed");
        assertThat(user.shown()).hasSize(forms);
    }

    @Test
    void theUsersCorrectionsToTheDoubtedPlacementsGoToTheAgentAndStandOnARepeatCall() {
        final ModelSideCalls sideCalls = vettingSideCalls("doubting model", "check", "A level, not a description");
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));
        // The real clock: the table shown first (needs_showing), the form follows on the call made again.
        now.set(System.currentTimeMillis());
        final BuildToolCalls.FormUser user = user(Map.of("value", true, "amendments", "Accept all 1 event types",
                DoubtedPlacements.ARG, "Put level under Outcome/Reason instead"));

        final Map<String, Object> corrected = confirmUntilCorrections(user);

        assertThat(corrected).containsEntry("status", CatalogueEventTypesTool.NEEDS_CORRECTIONS)
                .containsEntry("user_wrote", "Put level under Outcome/Reason instead");
        assertThat(String.valueOf(corrected.get("hint"))).contains("op: change", "kept_as_data");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
        // Called again with nothing sent: what they wrote stands, not asked again.
        final int forms = user.shown().size();
        assertThat(call(Map.of("build", BUILD, "confirm", true), user.context()))
                .containsEntry("status", CatalogueEventTypesTool.NEEDS_CORRECTIONS)
                .containsEntry("user_wrote", "Put level under Outcome/Reason instead");
        assertThat(user.shown()).hasSize(forms);
        // The agent keeps the field as Data: nothing left to ask, so the catalogue goes on.
        assertThat(call(Map.of("build", BUILD, "proposals", List.of(Map.of("op", "change", "type_id",
                "Authenticate-Logon", "kept_as_data", Map.of("level", "The user wants it kept as Data")))),
                user.context())).containsEntry("recorded", true);
        assertThat(confirmUntilDone(user)).containsEntry("status", "confirmed");
    }

    @Test
    void theCorrectionsTypedInTheBoxGiveCorrectionsShowsGoToTheAgent() {
        final ModelSideCalls sideCalls = vettingSideCalls("doubting model", "check", "A level, not a description");
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));
        // The real clock: the table shown first (needs_showing), the form follows on the call made again.
        now.set(System.currentTimeMillis());
        final BuildToolCalls.FormUser user = user(Map.of("value", true, "amendments", "Accept all 1 event types",
                DoubtedPlacements.ARG, DoubtedPlacements.CORRECTIONS, DoubtedPlacements.ARG + Consent.TYPED_SUFFIX,
                "Keep level as Data"));

        final Map<String, Object> corrected = confirmUntilCorrections(user);

        assertThat(corrected).containsEntry("status", CatalogueEventTypesTool.NEEDS_CORRECTIONS)
                .containsEntry("user_wrote", "Keep level as Data");
        assertThat(String.valueOf(corrected.get("hint"))).contains("without putting the placements to them again in "
                                                                   + "a form");
        // The box is the one "Give corrections" shows, required for it: no separate "Another answer".
        final Map<?, ?> properties = map(user.schemas().getLast().get("properties"));
        assertThat(options(map(properties.get(DoubtedPlacements.ARG))))
                .containsExactly("Apply it (recommended)", "Leave them as Data", "Give corrections");
        assertThat(map(map(properties.get(DoubtedPlacements.ARG + Consent.TYPED_SUFFIX)).get(Consent.TYPED_FOR)))
                .containsEntry("options", List.of(DoubtedPlacements.CORRECTIONS))
                .containsEntry("required_for", List.of(DoubtedPlacements.CORRECTIONS));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
    }

    @Test
    void giveCorrectionsWithNothingTypedAppliesNoneAndAsksTheAgentToAskInOneQuestion() {
        // Otherwise the empty box stood for the default, applying them all.
        final ModelSideCalls sideCalls = vettingSideCalls("doubting model", "check", "A level, not a description");
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));
        now.set(System.currentTimeMillis());
        final BuildToolCalls.FormUser user = user(Map.of("value", true, "amendments", "Accept all 1 event types",
                DoubtedPlacements.ARG, DoubtedPlacements.CORRECTIONS));

        final Map<String, Object> corrected = confirmUntilCorrections(user);

        assertThat(corrected).containsEntry("status", CatalogueEventTypesTool.NEEDS_CORRECTIONS)
                .doesNotContainKey("user_wrote");
        assertThat(String.valueOf(corrected.get("hint"))).contains("didn't say which", "in one short question",
                "not a form going through each placement");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
    }

    @Test
    void withoutFormsTheDoubtedPlacementsAreShownForReviewAndAppliedOnceTheUserAgrees() {
        final ModelSideCalls sideCalls = vettingSideCalls("doubting model", "check", "A level, not a description");
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 10 && !"confirmed".equals(step.get("status"))
                                         && !String.valueOf(step.get("table")).contains("Suggested element");
             round++) {
            final Map<String, Object> args = new LinkedHashMap<>(Map.of("build", BUILD, "confirm", true,
                    "catch_all", Map.of("allow_unknown", "Kept")));
            if (step.get("review_id") != null) {
                args.put("reviewed", step.get("review_id"));
            }
            step = call(args, plain());
        }
        assertThat(step).containsEntry("status", "needs_review");
        assertThat(String.valueOf(step.get("hint"))).contains(DoubtedPlacements.ARG + "=" + DoubtedPlacements.APPLY);

        final Map<String, Object> done = call(Map.of("build", BUILD, "confirm", true, "reviewed",
                step.get("review_id"), DoubtedPlacements.ARG, DoubtedPlacements.APPLY), plain());

        assertThat(done).containsEntry("status", "confirmed");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .anySatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
    }

    @Test
    void aDoubtedPlacementTheCheckRefusesIsNotAppliedAndSaidSo() {
        // A doubted placement the check refuses now is not applied with the rest, but said to the agent and kept for
        // the documentation with why.
        final ModelSideCalls sideCalls = vettingSideCalls("doubting model", "check", "A level, not a description");
        call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));
        final Map<String, Object> confirming = new LinkedHashMap<>(CatalogueEventTypesTool.confirming(notes()));
        final Map<String, Object> entries = new LinkedHashMap<>(map(confirming.get(
                CatalogueEventTypesTool.PLACEMENTS_TO_CHECK)));
        entries.put("Authenticate-Logon NoSuchElement/Name", Map.of("placement",
                "Authenticate-Logon: login -> NoSuchElement/Name", "why", "Unsure", "field", "login", "change",
                Map.of("op", "change", "type_id", "Authenticate-Logon", "placements", List.of(Map.of("path",
                        "NoSuchElement/Name", "field", "login")))));
        confirming.put(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK, entries);
        notesTool.recordCatalogue(plain(), BUILD, null, SourceNotes.catalogue(notes()), confirming);
        // The real clock: the table shown first (needs_showing), the form follows on the call made again.
        now.set(System.currentTimeMillis());
        final BuildToolCalls.FormUser user = user(Map.of("value", true, "amendments", "Accept all 1 event types",
                DoubtedPlacements.ARG, "Apply all 2 (recommended)"));

        final Map<String, Object> done = confirmUntilDone(user);

        assertThat(done).containsEntry("status", "confirmed");
        final Map<String, Object> said = map(done.get(DoubtedPlacements.ARG));
        assertThat(said).containsEntry("applied", List.of("Authenticate-Logon: level -> Outcome/Description"));
        assertThat(String.valueOf(said.get("not_applied"))).startsWith("[Authenticate-Logon: login -> "
                                                                       + "NoSuchElement/Name (");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "NoSuchElement/Name"));
        assertThat(FieldMappingSections.suggestedNotApplied(notes()).get("Authenticate-Logon")).singleElement()
                .asString().startsWith("login -> NoSuchElement/Name (Unsure; not applied: ");
    }

    // Every option of a form's choice, the last (the one showing the box) included.
    private static List<String> options(final Map<?, ?> field) {
        return ((List<?>) field.get("oneOf")).stream()
                .map(option -> String.valueOf(((Map<?, ?>) option).get("const")))
                .toList();
    }

    // confirm=true until the user's corrections to the doubted placements come back, or the catalogue is confirmed.
    private Map<String, Object> confirmUntilCorrections(final BuildToolCalls.FormUser user) {
        Map<String, Object> step = Map.of();
        for (int round = 0; round < 10; round++) {
            step = call(Map.of("build", BUILD, "confirm", true, "catch_all", Map.of("allow_unknown", "Kept")),
                    user.context());
            if ("confirmed".equals(step.get("status"))
                || CatalogueEventTypesTool.NEEDS_CORRECTIONS.equals(step.get("status"))) {
                return step;
            }
        }
        return step;
    }

    @Test
    void theLooksPlacementTheVettingRejectsIsSaidToTheAgentAndNotApplied() {
        // Advice to the agent, with the vetting's reason.
        final ModelSideCalls sideCalls = vettingSideCalls("rejecting model", "reject", "Not a description");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        assertThat(map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW))).doesNotContainKey("to_check")
                .containsEntry("not_applied", List.of("Authenticate-Logon: level -> Outcome/Description (Not a "
                                                      + "description)"));
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
        assertThat(DoubtedPlacements.open(map(notes().get(RecordSourceNotesTool.CONFIRMING)),
                SourceNotes.catalogue(notes()))).isEmpty();
    }

    // The look placing level at Outcome/Description, and the vetting's verdict on it.
    private static ModelSideCalls vettingSideCalls(final String via, final String verdict, final String reason) {
        return new AnsweringSideCalls(via, question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"level\": \"Outcome/Description\"}");
            }
            return question.system().startsWith("You vet")
                    ? "[{\"id\": 1, \"verdict\": \"" + verdict + "\", \"reason\": \"" + reason + "\"}]"
                    : "{}";
        });
    }

    @Test
    void aSuggestedPlacementBringingAProblemHoldsBackNoOtherOfItsEventType() {
        // A problem is put down to a proposal by its TypeId, so one bad suggested placement mustn't hold back every
        // suggestion of its event type, the good ones too.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("same-type model", question ->
                question.system().startsWith("You place")
                        ? TestFocusedLooks.answer("{\"level\": \"Outcome/Description\", \"src\": "
                                                  + "\"NoSuchElement/Name\", \"object\": \"NoSuchElement/Name\", "
                                                  + "\"host\": \"NoSuchElement/Name\"}")
                        : "{}");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        assertThat(checked).containsEntry("recorded", true);
        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview.get("applied")).as(String.valueOf(byReview))
                .isEqualTo(List.of("Authenticate-Logon: level -> Outcome/Description"));
        assertThat(String.valueOf(byReview.get("held_back"))).startsWith("[Authenticate-Logon: ")
                .contains(" -> NoSuchElement/Name (").doesNotContain("level");
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements())
                .anySatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"))
                .noneSatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "NoSuchElement/Name"));
    }

    @Test
    void eachHeldBackPlacementSaysItsOwnProblem() {
        // The problems are put down to the event type, so the team's Type and Id placements mustn't be held back
        // with the Name placement's problem.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("own-problem model", question ->
                question.system().startsWith("You place")
                        ? TestFocusedLooks.answer("{\"level\": \"NoSuchElement/Name\", \"object\": "
                                                  + "\"NoSuchElement/Id\"}")
                        : "{}");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview.get("held_back")).as(String.valueOf(byReview))
                .asInstanceOf(InstanceOfAssertFactories.LIST).hasSize(2)
                .anySatisfy(held -> assertThat(String.valueOf(held)).startsWith("Authenticate-Logon: level -> ")
                        .contains("placement 'NoSuchElement/Name'").doesNotContain("placement 'NoSuchElement/Id'"))
                .anySatisfy(held -> assertThat(String.valueOf(held)).startsWith("Authenticate-Logon: object -> ")
                        .contains("placement 'NoSuchElement/Id'").doesNotContain("placement 'NoSuchElement/Name'"));
    }

    @Test
    void theFocusedLooksPlacementsAreAppliedForTheAgentAndOneBringingAProblemIsHeldNeverTheAgentsOwnProposal() {
        // Placements a focused look makes are applied for the agent, which may undo them. A problem a suggested
        // change brings mustn't be put down to the agent's add of that type by its TypeId, the add held silently,
        // and the catalogue never have it.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("held-test model", question -> {
            if (!question.system().startsWith("You place")) {
                return "{}";
            }
            return question.user().contains("Authenticate-Logon")
                    ? TestFocusedLooks.answer("{\"level\": \"Outcome/Description\"}")
                    : TestFocusedLooks.answer("{\"level\": \"NoSuchElement/Name\"}");
        });

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"),
                        type("Export-Report", "Export", "high", "export"))), withSideCalls(sideCalls));

        assertThat(checked).containsEntry("recorded", true).doesNotContainKey("refused");
        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview.get("applied")).isEqualTo(List.of("Authenticate-Logon: level -> Outcome/Description"));
        assertThat(String.valueOf(byReview.get("held_back")))
                .startsWith("[Export-Report: level -> NoSuchElement/Name (").contains("NoSuchElement");
        final Catalogue kept = SourceNotes.catalogue(notes());
        assertThat(kept.eventTypes()).extracting(EventType::typeId).containsExactly("Authenticate-Logon",
                "Export-Report");
        assertThat(kept.eventType("Authenticate-Logon").placements()).anySatisfy(placement ->
                assertThat(placement.entry()).containsEntry("path", "Outcome/Description").containsEntry("field",
                        "level"));
        assertThat(kept.eventType("Export-Report").placements()).noneSatisfy(placement ->
                assertThat(placement.entry()).containsEntry("path", "NoSuchElement/Name"));
    }

    @Test
    void aSuggestedPlacementIntoATrueOrFalseElementIsAppliedWithTheValueMapASideCallGives() {
        // Result -> Outcome/Success applied unmapped would write nothing.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("value-map-test model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"level\": \"Outcome/Success\"}");
            }
            return question.system().startsWith("You map")
                    ? "{\"map\": {\"INFO\": true, \"WARN\": false}}"
                    : "{}";
        });

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        assertThat(checked).containsEntry("recorded", true);
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements()).anySatisfy(
                placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Success")
                        .containsEntry("map", Map.of("INFO", "true", "WARN", "false")));
    }

    @Test
    void aPlacementWhoseVettingCouldntBeHadIsHeldBackAsNotVettedAndSaid() {
        // Applied unvetted and listed as applied for the agent, a third of such placements are doubtful or wrong.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("vetting-down model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"level\": \"Outcome/Description\"}");
            }
            if (question.system().startsWith("You vet")) {
                throw new ModelSideCalls.SideCallException("the model is down");
            }
            return "{}";
        });

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview).as(String.valueOf(byReview)).doesNotContainKey("applied")
                .containsEntry("not_vetted", List.of("Authenticate-Logon: level -> Outcome/Description"));
        assertThat(String.valueOf(byReview.get("vetted"))).contains("not_vetted: the vetting couldn't be had");
        assertThat(checked.get(CatalogueEventTypesTool.SIDE_CALLS_UNANSWERED)).asInstanceOf(
                InstanceOfAssertFactories.LIST).contains("The vetting couldn't be had for 1 placement(s) (the model "
                                                          + "is down): " + TestSuggestedPlacements.HELD_BACK);
        assertThat(SourceNotes.catalogue(notes()).eventType("Authenticate-Logon").placements()).noneSatisfy(
                placement -> assertThat(placement.entry()).containsEntry("path", "Outcome/Description"));
        // Not set aside: the next check vets it again.
        assertThat(JsonValues.strings(map(notes().get(RecordSourceNotesTool.CONFIRMING))
                .get(CatalogueEventTypesTool.VETTED_OUT))).isEmpty();
    }

    @Test
    void aPlacementWhoseVettingCouldntBeHadThatAloneFillsARequiredElementIsAppliedAndPutToTheUser() {
        // Held back, every event of the type would be invalid until the agent placed it itself.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("required-unvetted model", question -> {
            if (question.system().startsWith("You place")) {
                return TestFocusedLooks.answer("{\"object\": \"Object/Id\"}");
            }
            if (question.system().startsWith("You vet")) {
                throw new ModelSideCalls.SideCallException("the model is down");
            }
            return "{}";
        });
        final Map<String, Object> view = type("View-Thing", "View", "high", "login");
        view.remove("placements");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(view)), withSideCalls(sideCalls));

        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview).as(String.valueOf(byReview)).doesNotContainKey("not_vetted")
                .containsEntry("to_check", List.of("View-Thing: object -> Object/Id (not vetted: the vetting "
                                                   + "couldn't be had), applied: the schema requires its element"));
        assertThat(SourceNotes.catalogue(notes()).eventType("View-Thing").placements())
                .anySatisfy(placement -> assertThat(placement.entry()).containsEntry("path", "Object/Id"));
        assertThat(map(map(notes().get(RecordSourceNotesTool.CONFIRMING))
                .get(CatalogueEventTypesTool.PLACEMENTS_TO_CHECK))).isEmpty();
    }

    @Test
    void aLookOrReviewThatCouldntBeHadIsSaid() {
        // Otherwise the agent reads no look or review as one that found nothing.
        final ModelSideCalls sideCalls = new AnsweringSideCalls("unreadable model", question -> "I can't tell.");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        assertThat(checked).as("checked: %s", checked).containsEntry("recorded", true);
        assertThat(checked.get(CatalogueEventTypesTool.SIDE_CALLS_UNANSWERED)).asInstanceOf(
                        InstanceOfAssertFactories.list(String.class))
                .anySatisfy(line -> assertThat(line).startsWith("The focused look couldn't be had for 1 event "
                                                                + "type(s): Authenticate-Logon (the model's answer "
                                                                + "couldn't be read, twice)"))
                .anySatisfy(line -> assertThat(line).startsWith("The review couldn't be had for 1 event type(s): "
                                                                + "Authenticate-Logon ("));
    }

    @Test
    void aSuggestedPlacementWithNoValueMapToBeHadIsHeldBackWithWhy() {
        final ModelSideCalls sideCalls = new AnsweringSideCalls("no-map model", question ->
                question.system().startsWith("You place")
                        ? TestFocusedLooks.answer("{\"level\": \"Outcome/Success\"}")
                        : "{}");

        final Map<String, Object> checked = call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals",
                List.of(withKeys(type("Authenticate-Logon", "Authenticate", "high", "login"), "action", "Logon"))),
                withSideCalls(sideCalls));

        final Map<String, Object> byReview = map(checked.get(CatalogueEventTypesTool.APPLIED_BY_REVIEW));
        assertThat(byReview.get("held_back")).as(String.valueOf(byReview)).isEqualTo(List.of(
                "Authenticate-Logon: level -> Outcome/Success (held back: its element takes only true or false, and "
                + "no value map could be given for its field's values)"));
    }

    @Test
    void withNoModelToCallNothingIsAppliedLookedAtOrReviewed() {
        final Map<String, Object> checked = propose(List.of(withKeys(type("Authenticate-Logon", "Authenticate",
                "high", "login"), "action", "Logon")));

        assertThat(checked).containsEntry("recorded", true).doesNotContainKeys(
                CatalogueEventTypesTool.APPLIED_BY_REVIEW, CatalogueEventTypesTool.FOCUSED_LOOK,
                CatalogueEventTypesTool.REVIEW);
    }

    private static ToolCallContext withSideCalls(final ModelSideCalls sideCalls) {
        return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-1",
                        new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                .userQuestions(UserQuestions.NONE)
                .sideCalls(sideCalls)
                .build();
    }

    private Map<String, Object> propose(final List<Map<String, Object>> proposals) {
        return call(Map.of("build", BUILD, "stream_ids", List.of(7), "proposals", proposals), plain());
    }

    // An event type as the agent proposes it, recognised by its action's value (none: no way given).
    private static Map<String, Object> type(final String typeId,
                                            final String eventDetail,
                                            final String confidence,
                                            final String action) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("op", "add");
        if (typeId != null) {
            out.put("type_id", typeId);
        }
        out.put("title", typeId == null
                ? eventDetail
                : typeId.replace('-', ' '));
        out.put("description", "Test: " + typeId);
        out.put("event_detail", eventDetail);
        out.put("basis", "agent_knowledge");
        out.put("confidence", confidence);
        if (!"high".equals(confidence)) {
            // A medium or low proposal gives why.
            out.put("doubt", "Test: unsure of " + typeId);
        }
        // What the schema requires of the action element, placed (a set isn't put to the user while an event type
        // leaves one empty).
        required(eventDetail, out);
        if (action != null) {
            out.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", action)),
                    "names", List.of())));
        }
        return out;
    }

    // The placements (and Action) the schema requires of an action element, for the tests whose subject is
    // something else: the user field every sample has as the object.
    private static void required(final String eventDetail, final Map<String, Object> type) {
        switch (String.valueOf(eventDetail)) {
            case "Authenticate" -> type.put("placements", List.of(Map.of("path", "Action", "value", "Logon"),
                    Map.of("path", "User/Id", "field", "user")));
            case "View", "Create", "Delete" -> type.put("placements", List.of(Map.of("path", "Object/Id", "field",
                    "user")));
            case "Update" -> type.put("placements", List.of(Map.of("path", "After/Object/Id", "field", "user")));
            case "Process" -> type.put("placements", List.of(Map.of("path", "Action", "value", "Execute"),
                    Map.of("path", "Type", "value", "Application"), Map.of("path", "Command", "value", "code")));
            default -> {
                // Nothing required.
            }
        }
    }

    // An event type recognised by the number an extraction reads from the record's object (by its start: an equals
    // on a number each record has its own is refused).
    private static Map<String, Object> numbered() {
        return withKeys(type("Delete-Records", "Delete", "low", null), "recognised_by", List.of(Map.of("when",
                List.of(Map.of("field", "record_number", "starts_with", "99")), "names", List.of())));
    }

    // The extraction reading the record's number from its object (rec-99).
    private static Map<String, Object> recordNumber() {
        return Map.of("field", "object", "regex", "^rec-(\\d+)$", "names", List.of("record_number"));
    }

    // The only event type, recognised by every record.
    private static Map<String, Object> soleType() {
        return withKeys(type("Authenticate-Logon", "Authenticate", "high", null), "recognised_by", List.of());
    }

    private static Map<String, Object> withKeys(final Map<String, Object> proposal, final Object... pairs) {
        final Map<String, Object> out = new LinkedHashMap<>(proposal);
        for (int i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return out;
    }

    private Map<String, Object> call(final Map<String, Object> arguments, final ToolCallContext context) {
        final String text = text(arguments, context);
        // A refusal is text, not JSON: said as the failure.
        assertThat(text).as("a JSON result").startsWith("{");
        return BuildToolCalls.json(text);
    }

    private String text(final Map<String, Object> arguments, final ToolCallContext context) {
        return ShownFirst.execute(tool, BuildToolCalls.call(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(arguments,
                false)), context).text();
    }

    // As Stroom's /mcp endpoint makes it: a new call id every call.
    private Map<String, Object> overMcp(final Map<String, Object> arguments, final ToolCallContext context) {
        final String text = ShownFirst.execute(tool, BuildToolCalls.mcpCall(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(arguments, false)), context).text();
        assertThat(text).as("a JSON result").startsWith("{");
        return BuildToolCalls.json(text);
    }

    // As Stroom AI's chat makes a call, its tables shown in the chat: made again, with the same id,
    // each time a form stops it, once the user has answered.
    private Map<String, Object> inChatOnce(final Map<String, Object> arguments, final ChatTableUser user) {
        final String text = user.run(BuildToolCalls.mcpCall(ToolName.CATALOGUE_EVENT_TYPES.id(),
                JsonUtil.writeValueAsString(arguments, false)), tool::execute, user::context).text();
        assertThat(text).as("a JSON result").startsWith("{");
        return BuildToolCalls.json(text);
    }

    // As Stroom AI's chat makes a call: an id of its own each call (a call made again with a form's answer keeps
    // its id, which these tests never do).
    private Map<String, Object> inChat(final Map<String, Object> arguments, final ToolCallContext context) {
        return overMcp(arguments, context);
    }

    // A typed placement of the records' user at the object's id, through a map with a default.
    private static Map<String, Object> placedWithDefault(final String fallback) {
        return Map.of("path", "Object/Id", "field", "user", "map", Map.of("user0", "admin"), "default", fallback);
    }

    // confirm=true made again over /mcp (a new call id each time), nothing changed, until a form is asked or the
    // calls run out: each call's status (the form's call has none of its own).
    private List<Object> confirmedOverMcpUntilAsked(final BuildToolCalls.FormUser user, final int calls) {
        final List<Object> statuses = new ArrayList<>();
        for (int i = 0; i < calls && user.shown().isEmpty(); i++) {
            final String text = ShownFirst.execute(tool, BuildToolCalls.mcpCall(ToolName.CATALOGUE_EVENT_TYPES.id(),
                    JsonUtil.writeValueAsString(Map.of("build", BUILD, "confirm", true), false)),
                    user.context()).text();
            statuses.add(text.startsWith("{")
                    ? BuildToolCalls.json(text).get("status")
                    : text);
        }
        return statuses;
    }

    private static ToolCallContext plain() {
        return BuildToolCalls.context();
    }

    private static BuildToolCalls.FormUser user(final Map<String, Object> answer) {
        return BuildToolCalls.user(answer);
    }

    private Map<String, Object> notes() {
        return notesTool.notesOf(BUILD);
    }

    private String notesText() {
        return world.guard().folderContents(BUILD).stream()
                .filter(doc -> FeedDocNames.isNamed(doc.name(), FeedDocNames.SOURCE_NOTES))
                .map(doc -> world.body(doc.docRef().getUuid()))
                .findFirst()
                .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(final Object value) {
        return (List<Map<String, Object>>) value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Object value) {
        return (Map<String, Object>) value;
    }

    // The values the listing's evidence counts for the records' action field, as it read them.
    private static Map<String, Object> actionValues(final Map<String, Object> listed) {
        assertThat(listed).as("listed: %s", listed).containsEntry("status", "listed");
        return list(map(listed.get("evidence")).get("fields")).stream()
                .filter(field -> "action".equals(field.get("field")))
                .findFirst()
                .map(field -> map(field.get("values")))
                .orElseThrow(() -> new AssertionError("no action field in " + listed.get("evidence")));
    }

    // 25 records: login, logout and export eight each, purge once (rare); hosts and levels that tell nothing.
    private static String sample() {
        final List<String> lines = new ArrayList<>();
        final List<String> actions = List.of("login", "logout", "export");
        for (int i = 0; i < 24; i++) {
            lines.add(("time=2026-11-06T09:%02d:00Z action=%s user=user%d host=web%d level=%s src=10.0.0.%d "
                       + "object=rec-%d").formatted(i, actions.get(i % actions.size()), i % 5, i % 3, i % 2 == 0
                    ? "INFO"
                    : "WARN", 1 + i % 9, i));
        }
        lines.add("time=2026-11-06T09:30:00Z action=purge user=user0 host=web1 level=INFO src=10.0.0.1 "
                  + "object=rec-99");
        return String.join("\n", lines) + "\n";
    }

    // A security logger writing three event types told apart by op (four records each), and a request logger.
    private static String loggers() {
        final List<String> lines = new ArrayList<>();
        final List<String> ops = List.of("password_change", "group_change", "ruleset_unlock");
        for (int i = 0; i < 12; i++) {
            lines.add("time=2026-11-06T09:%02d:00Z logger=com.acme.SecurityLogger op=%s user=user%d".formatted(i,
                    ops.get(i % ops.size()), i % 3));
            lines.add("time=2026-11-06T10:%02d:00Z logger=com.acme.RequestLogger path=/p%d user=user%d".formatted(i,
                    i % 4, i % 3));
        }
        return String.join("\n", lines) + "\n";
    }

    private static EventSchema schema() {
        try (final InputStream in = TestCatalogueEventTypesTool.class.getResourceAsStream(
                "event-logging-v4.1.0.xsd")) {
            return EventSchema.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }


    // --------------------------------------------------------------------------------


    // The answers the tests' users give.
    private static final class McpAnswers {

        // A form accepted as it is: a yes, an editable value left as proposed.
        private static final Map<String, Object> ACCEPT = Map.of("value", true);

        private McpAnswers() {
            // Constants only.
        }
    }


    // --------------------------------------------------------------------------------


    // A user of a client that shows forms, answering each form by its message.
    private static final class Answering implements UserQuestions {

        private final Function<String, Map<String, Object>> answers;

        private Answering(final Function<String, Map<String, Object>> answers) {
            this.answers = answers;
        }

        private ToolCallContext context() {
            return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-2",
                            new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                    .userQuestions(this)
                    .build();
        }

        private ToolCallContext chatContext(final ChatPlace talk) {
            return ToolCallContext.builder(ToolSession.chat(1))
                    .userQuestions(this)
                    .chatPlace(talk)
                    .build();
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            return new ElicitResult(ElicitResult.Action.ACCEPT, answers.apply(intro));
        }
    }


    // --------------------------------------------------------------------------------


    // A user of Stroom AI's chat who types a message instead of answering the first catalogue form, then answers
    // every form.
    private static final class PuttingAside implements UserQuestions {

        private final String typed;
        private int asked;

        private PuttingAside(final String typed) {
            this.typed = typed;
        }

        private ToolCallContext context() {
            return ToolCallContext.builder(new ToolSession(ToolSession.Kind.MCP, "mcp-session-3",
                            new ToolCaller(ToolCaller.Kind.EXTERNAL_CLIENT, "A test client")))
                    .userQuestions(this)
                    .build();
        }

        private int asked() {
            return asked;
        }

        @Override
        public boolean canAsk() {
            return true;
        }

        @Override
        public ElicitResult ask(final String toolName,
                                final String callId,
                                final String intro,
                                final Map<String, Object> form) {
            asked++;
            return asked == 1
                    ? new ElicitResult(ElicitResult.Action.CANCEL, null, Map.of(McpElicitations.SENT_INSTEAD, typed))
                    : new ElicitResult(ElicitResult.Action.ACCEPT, Map.of("value", true));
        }
    }

    // Side calls answering each question as the function given says.
    private static final class AnsweringSideCalls implements ModelSideCalls {

        private final String name;
        private final Function<Question, String> answer;

        // The name keeps each test's answers its own: side-call answers are kept by model, build and question.
        private AnsweringSideCalls(final String name, final Function<Question, String> answer) {
            this.name = name;
            this.answer = answer;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String via() {
            return name;
        }

        @Override
        public Answer ask(final Question question) {
            final String given = answer.apply(question);
            // A vetting the test leaves unanswered keeps every placement it is asked about.
            return new Answer("{}".equals(given) && question.system().startsWith("You vet")
                    ? TestPlacementVetting.keepAll(question.user())
                    : given, 0, 0);
        }
    }

}
