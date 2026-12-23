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

import stroom.ai.impl.AiChatRunManager;
import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.LargeResults;
import stroom.ai.impl.tools.NeedsShowing;
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.ToolResult;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.GroupCatalogues;
import stroom.ai.impl.tools.draft.SourceNotes;
import stroom.ai.impl.tools.draft.SplitterXml;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.ai.impl.tools.validation.EventSchema;
import stroom.ai.impl.tools.validation.XsltCompileCheck;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.TextConverterDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.json.JsonUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.xmlschema.shared.XmlSchemaDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

/// build_translation_xslt, the tool: generating and saving from a mapping, the feedback on a mapping that doesn't
/// generate, changes= on a draft or a saved mapping, and the guards around them.
class TestBuildTranslationXsltTool {

    private static final String SAMPLE = """
            time,action,user,result,sid,host,port
            2026-09-28T10:00:00.000Z,login,alice,ok,s1,ws01,22
            2026-09-28T10:01:00.000Z,status,,,,ws01,0
            2026-09-28T10:02:00.000Z,status,,,,ws02,0
            2026-09-28T10:03:00.000Z,login,bob,fail,s2,ws03,22
            """;
    // Logons alone, each translated by TranslationWorld.MAPPING's logon rule.
    private static final String LOGONS = """
            time,action,user,result,sid,host
            2026-09-28T10:00:00.000Z,login,alice,ok,s1,ws01
            2026-09-28T10:03:00.000Z,login,bob,fail,s2,ws03
            """;
    // A JSON mapping that generates.
    private static final String GOOD = """
            {"input": "json", "common": [{"path": "EventTime/TimeCreated", "field": "ts"},
                                         {"path": "EventSource/System/Name", "value": "Acme"},
                                         {"path": "EventSource/System/Environment", "value": "Test"},
                                         {"path": "EventSource/Generator", "value": "acme"},
                                         {"path": "EventSource/Device/HostName", "field": "host"}],
             "events": [{"name": "logon",
                         "fields": [{"path": "EventDetail/TypeId", "value": "Logon"},
                                    {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                    {"path": "EventDetail/Authenticate/User/Id", "field": "user"}]}]}""";
    // A firewall's JSON lines, and the field inventory drafted from them.
    private static final String FW_JSON = "{\"timestamp\":\"2026-10-01T09:00:12+10:00\",\"device\":\"FW-EDGE-01\","
                                          + "\"event_type\":\"TRAFFIC\",\"severity\":\"INFO\","
                                          + "\"src_ip\":\"192.0.2.10\","
                                          + "\"src_port\":54321,\"dst_ip\":\"198.51.100.20\",\"dst_port\":443,"
                                          + "\"protocol\":\"TCP\",\"action\":\"ALLOW\",\"rule_id\":1001,"
                                          + "\"bytes_sent\":1520,\"bytes_received\":8450,\"username\":\"\","
                                          + "\"message\":\"Outbound HTTPS connection allowed\"}\n"
                                          + "{\"timestamp\":\"2026-10-01T09:01:00+10:00\",\"device\":\"FW-EDGE-01\","
                                          + "\"event_type\":\"LOGIN\",\"severity\":\"INFO\","
                                          + "\"src_ip\":\"192.0.2.11\","
                                          + "\"src_port\":1,\"dst_ip\":\"198.51.100.1\",\"dst_port\":22,"
                                          + "\"protocol\":\"TCP\",\"action\":\"ALLOW\",\"rule_id\":7,"
                                          + "\"bytes_sent\":0,"
                                          + "\"bytes_received\":0,\"username\":\"alice\","
                                          + "\"message\":\"Admin login\"}\n";
    // A change of the mapping's Generator, as the user gave it.
    private static final List<Map<String, Object>> GENERATOR_CHANGE = List.of(Map.of("path",
            "EventSource/Generator", "value", "Acme gateway"));
    private static final List<Map<String, Object>> SYSTEM = List.of(Map.of("path", "EventSource/System/Name",
            "value", "FortiOS"));
    // The EventSource values the user gave in the chat, which a draft given no environment or source name lacks.
    private static final Map<String, Object> CHOSEN = Map.of("System/Environment", "Test", "Generator", "FortiGate");

    // A sample's first records, read only part way into its stream.
    private static final String CUT_HEAD = """
            {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "alice"}
            {"ts": "2026-09-28T10:01:00.000Z", "host": "ws02", "user": "bob"}
            """;

    // The sample with logins only: every record a rule's of the world's mapping.
    private static final String LOGINS = SAMPLE.replace(",status,,,,", ",login,carol,ok,s3,");

    private static final String FORK_NS = "file://xml/schema/test-fork/events";
    private static final String FORK_SYSTEM_ID = "file://xml/schema/test-fork/events";

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(TestBuildTranslationXsltTool.class);

    private final TranslationWorld world = new TranslationWorld();
    private final BuildTranslationXsltTool tool = world.buildTool();
    // The build's source notes document, once confirmedNotes made it.
    private String notesUuid;

    @BeforeEach
    void setUp() {
        // The build's own sample stream, logons alone: a save given neither sample nor stream_ids is checked against
        // it (TranslationWorld.MAPPING's logon rule takes every record).
        world.facts.ownRaw = List.of(1L);
        Mockito.when(world.sampleStreamTexts.read(List.of(1L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 1", LOGONS), List.of()));
    }

    @Test
    void anUnsavedXsltIsGivenByItsSizeAndWorkspacePathUnlessAskedFor() {
        // Otherwise the whole XSLT comes back on every call that doesn't save, most of the results spilled to a file by
        // the client.
        final Map<String, Object> result = world.call(tool, Map.of("mapping", TranslationWorld.mapping()));
        final Map<String, Object> asked = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "include_xslt", true));

        final String xslt = (String) asked.get("xslt");
        assertThat(xslt).startsWith("<?xml");
        assertThat(result).doesNotContainKey("xslt")
                .containsEntry("xslt_chars", xslt.length())
                .containsEntry("xslt_path", "/outputs/build_translation_xslt/result.xsl");
        Mockito.verify(world.chatWorkspace).write(Mockito.anyInt(),
                Mockito.eq(WorkspacePath.parse("/outputs/build_translation_xslt/result.xsl")), Mockito.eq(xslt),
                Mockito.isNull());
        // Measured for the record: the result without the XSLT, and with it.
        LOGGER.info("build_translation_xslt result: {} characters, {} with include_xslt",
                JsonUtil.writeValueAsString(result, false).length(),
                JsonUtil.writeValueAsString(asked, false).length());
    }

    @Test
    void noFieldMappingWithoutASample() {
        final Map<String, Object> result = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "include_xslt", true));

        assertThat(result.get("ok")).isEqualTo(true);
        assertThat((String) result.get("xslt")).startsWith("<?xml");
        // A table from the mapping alone shows how values are computed, and would be copied into docs as it is.
        assertThat(result).doesNotContainKey("field_mapping");
        assertThat((String) result.get("field_mapping_needs")).contains("pipeline_uuid and stream_ids");
    }

    @Test
    void aPromotedXsltIsNotChangedInPlaceButThroughACopyInABuild() {
        // A promoted document is production's: its uuid given outside any build, it is refused, pointing at
        // copy_pipeline (promotion takes the managed tag off, keeping the generated one).
        world.world.add(XsltDoc.TYPE, "ACME-V1.0-XSLT", world.world.folder("System/Feeds/Acme").uuid, "promoted-x",
                WriteGuard.GENERATED);
        world.world.docs.put("promoted-x", XsltDoc.builder().uuid("promoted-x").name("ACME-V1.0-XSLT").version("v0")
                .data("<xsl:stylesheet/>").build());

        final Map<String, Object> refused = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "uuid", "promoted-x"));

        assertThat(String.valueOf(refused.get("error"))).contains("was not created by this server")
                .contains("copy_pipeline");
        assertThat(world.xslt("promoted-x").getData()).isEqualTo("<xsl:stylesheet/>");
    }

    @Test
    void anXsltOutsideEveryBuildIsNotWrittenWhateverItsTags() {
        // Moved out of its build (or promoted with its tag left on): still production's, changed only through a copy
        // in a build.
        world.world.add(XsltDoc.TYPE, "ACME-V1.0-XSLT", world.world.folder("System/Feeds/Acme").uuid, "moved-x",
                WriteGuard.MANAGED, WriteGuard.GENERATED);
        world.world.docs.put("moved-x", XsltDoc.builder().uuid("moved-x").name("ACME-V1.0-XSLT").version("v0")
                .data("<xsl:stylesheet/>").build());

        final Map<String, Object> refused = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "uuid", "moved-x"));

        assertThat(String.valueOf(refused.get("error"))).contains("is not in a build folder")
                .contains("copy_pipeline");
        assertThat(world.xslt("moved-x").getData()).isEqualTo("<xsl:stylesheet/>");
    }

    @Test
    void aSingleStreamIdIsTakenAsAListOfOne() {
        // Clients send the model's arguments as they are; one sample stream often arrives as a bare number, which
        // failed validation ("invalid input") and left the documentation to be written by hand.
        Mockito.when(world.sampleStreamTexts.read(any())).thenReturn(new SampleStreamTexts.Texts(Map.of(), List.of()));
        final SteppedPipeline pipeline = Mockito.mock(SteppedPipeline.class);
        Mockito.when(pipeline.defaultOutputs()).thenReturn(List.of("translationFilter"));
        Mockito.when(world.stepping.load("p-1")).thenReturn(pipeline);
        Mockito.when(world.stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of(), false));

        final Map<String, Object> result = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "pipeline_uuid", "p-1", "stream_ids", 15783601, "field_mapping", true));

        assertThat(result).doesNotContainKey("error");
        Mockito.verify(world.stepping).outputs(any(), eq(pipeline), eq(List.of(15783601L)), eq("translationFilter"),
                any(), eq(50));
    }

    @Test
    void aTranslationSavedInABuildWithSourceNotesLinksToThemAndARebuildKeepsTheLink() {
        final DocRef notes = world.inBuild("acme-v1", DocumentationDoc.TYPE, "ACME - Source notes");

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "build", "acme-v1", "name", "ACME-Events"));
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));

        assertThat(KeptMapping.readSourceNotes(world.xslt(uuid).getDescription()).orElseThrow().getUuid())
                .isEqualTo(notes.getUuid());
        // Written again from its mapping: still linked, once.
        world.call(tool, Map.of("uuid", uuid));
        assertThat(world.xslt(uuid).getDescription()).containsOnlyOnce("source notes: kept by the server");
        assertThat(KeptMapping.readSourceNotes(world.xslt(uuid).getDescription())).isPresent();
    }

    @Test
    void savingReturnsTheDocumentNotTheCode() {
        // The XSLT need not pass through the model: generated, saved with its mapping, referred to by uuid.
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "build", "acme-v1", "name", "ACME-Events"));

        assertThat(saved).doesNotContainKey("xslt");
        final Map<String, Object> doc = map(saved.get("saved"));
        assertThat(doc).containsEntry("type", XsltDoc.TYPE).containsEntry("name", "ACME-Events");
        final String uuid = String.valueOf(doc.get("uuid"));
        assertThat((String) saved.get("hint")).contains("uuid='" + uuid + "'");
        final XsltDoc xslt = world.xslt(uuid);
        assertThat(xslt.getData()).startsWith("<?xml");
        // Kept with its mapping, and tagged so a mapping deleted later is noticed.
        assertThat(KeptMapping.readMapping(xslt.getDescription()).orElseThrow().kind()).isEqualTo("translation");
        assertThat(world.world.tags(uuid)).contains(WriteGuard.KEPT_MAPPING);

        final Map<String, Object> again = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "uuid", uuid, "include_xslt", true));
        assertThat((String) again.get("xslt")).startsWith("<?xml");
        assertThat(map(again.get("saved")).get("version")).isNotEqualTo(doc.get("version"));

        final Map<String, Object> broken = new LinkedHashMap<>(TranslationWorld.mapping());
        broken.put("events", List.of(Map.of("name", "bare", "fields", List.of(Map.of("path", "EventDetail/Nope",
                "value", "x")))));
        final Map<String, Object> failed = world.call(tool, Map.of("mapping", broken, "build", "acme-v1",
                "name", "Other"));
        assertThat(failed.get("ok")).isEqualTo(false);
        assertThat(failed).doesNotContainKey("saved");

        assertThat(world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build", "acme-v1")).get("error"))
                .asString().contains("give name");
    }

    @Test
    void aSaveThatKeepsNoneOfTheCurrentTranslationsLookupsWarnsNamingThem() {
        // A next version written anew would otherwise lose the lookups, with nothing said. Unless the user chose to
        // drop them, the save says what the current translation looks up.
        Mockito.when(world.currentTranslations.current("acme-v1")).thenReturn(Optional.of(currentTranslation()));

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "build", "acme-v1", "name", "ACME-Events"));

        assertThat(saved).containsKey("saved");
        assertThat(String.valueOf(saved.get("warnings")))
                .contains("This mapping keeps none of the current translation's lookups. The feed is translated now "
                          + "by 'FG-V1.2' (v12)");
        // Nothing to keep: no warning.
        Mockito.when(world.currentTranslations.current("acme-v1")).thenReturn(Optional.of(Map.of("pipeline",
                Map.of("name", "FG-V1.2", "uuid", "v12"))));
        assertThat(String.valueOf(world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "build", "acme-v1", "name", "ACME-Events-2")).get("warnings")))
                .doesNotContain("keeps none of the current translation's lookups");
    }

    @Test
    void anXsltThatDoesNotCompileIsNotSavedAndSaysWhy() {
        // Saved ok:true with an xpath of $kv, then every record failed at stepping ("Variable kv has not been
        // declared"). Compiled here as Stroom compiles it.
        Mockito.when(world.compileCheck.compile(anyString())).thenReturn(new XsltCompileCheck.Compiled(List.of(
                "XPST0008 Variable $device_name has not been declared")));

        final Map<String, Object> result = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "build", "acme-v1", "name", "ACME-Events"));

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(result).doesNotContainKey("saved");
        assertThat((List<?>) result.get("problems")).anySatisfy(p -> assertThat(String.valueOf(p))
                .contains("doesn't compile").contains("XPST0008 Variable $device_name has not been declared"));
    }

    @Test
    void toolsReadTheSampleFromItsStreamsInsteadOfItsText() {
        // The text goes through the model once, to upload_sample; the tools after it take stream_ids.
        final String csv = "time,user,action\n2026-10-01T10:00:00Z,alice,login\n2026-10-01T10:05:00Z,bob,logout\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", csv), List.of()));
        final Map<String, Object> typo = TranslationWorld.mapping();
        final List<Object> common = new ArrayList<>(list(typo.get("common")));
        common.set(0, Map.of("path", "EventTime/TimeCreated", "field", "tiem"));
        typo.put("common", common);

        final Map<String, Object> checked = world.call(tool, Map.of("mapping", typo, "stream_ids", List.of(7),
                "splitter", Map.of("kind", "delimited", "header", true)));

        // Checked against the stream's records: a near miss of a sample field is a problem, so nothing is generated.
        assertThat(checked.get("ok")).isEqualTo(false);
        assertThat((List<?>) checked.get("problems")).anySatisfy(p -> assertThat(String.valueOf(p))
                .contains("'tiem'").contains("did you mean ['time']"));
        Mockito.verify(world.sampleStreamTexts).read(List.of(7L));
    }

    @Test
    void anEmptySampleIsNoSampleSoASaveIsCheckedAgainstTheBuildsOwnSampleStreams() {
        // Saved with "sample": [] and no stream_ids, the empty list was taken as the sample, 0 records were checked,
        // the save returned ok, and every form the check drives was skipped.
        world.facts.ownRaw = List.of(8L, 9L);
        Mockito.when(world.sampleStreamTexts.read(List.of(9L, 8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", LOGONS), List.of()));

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "sample", List.of(), "splitter", Map.of("kind", "delimited", "header", true), "build", "acme-v1",
                "name", "ACME-Events"));

        assertThat(saved).containsKey("saved");
        assertThat(map(saved.get("sample_check")).get("records")).isEqualTo(2);
        assertThat(list(saved.get("warnings"))).contains("sample: checked against the build's sample streams "
                                                         + "[9, 8] (neither sample nor stream_ids was given)");
        Mockito.verify(world.sampleStreamTexts).read(List.of(9L, 8L));
    }

    @Test
    void aSaveGivenNoSampleIsCheckedAgainstTheSurveysExampleStreams() {
        // A build on an existing feed has no sample stream of its own: the fewest of the streams its survey's examples
        // are from that hold every kind of event it found (the catalogue reads the same), not the newest it read.
        world.facts.ownRaw = List.of();
        surveyed(List.of(3, 4, 5));
        Mockito.when(world.sampleStreamTexts.read(List.of(3L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 3", LOGONS), List.of()));

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "splitter", Map.of("kind", "delimited", "header", true), "build", "acme-v1", "name",
                "ACME-Events"));

        assertThat(saved).containsKey("saved");
        assertThat(map(saved.get("sample_check")).get("records")).isEqualTo(2);
        Mockito.verify(world.sampleStreamTexts).read(List.of(3L));
    }

    @Test
    void aSaveGivenNoSampleIsCheckedOnTheStreamsTheCatalogueWasCheckedAgainst() {
        // Once the survey read on over new streams, a save given no sample was checked on the newest streams it named,
        // which the catalogue never judged.
        world.facts.ownRaw = List.of(8L, 9L);
        surveyed(List.of(3, 4, 5));
        catalogueCheckedOn(List.of(6, 7));
        Mockito.when(world.sampleStreamTexts.read(List.of(6L, 7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 6", LOGONS), List.of()));

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "splitter", Map.of("kind", "delimited", "header", true), "build", "acme-v1", "name",
                "ACME-Events"));

        assertThat(list(saved.get("warnings"))).contains("sample: checked against the build's sample streams "
                                                         + "[6, 7] (neither sample nor stream_ids was given)");
        Mockito.verify(world.sampleStreamTexts).read(List.of(6L, 7L));
    }

    @Test
    void aSaveCheckedOnOtherRecordsThanTheCataloguesSaysSo() {
        catalogueCheckedOn(List.of(6, 7));
        Mockito.when(world.sampleStreamTexts.read(Mockito.anyList())).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", LOGONS), List.of()));
        final Map<String, Object> arguments = new LinkedHashMap<>(Map.of("mapping", TranslationWorld.mapping(),
                "splitter", Map.of("kind", "delimited", "header", true), "build", "acme-v1", "name",
                "ACME-Events", "stream_ids", List.of(9)));

        final Map<String, Object> other = world.call(tool, arguments);

        assertThat(list(other.get("warnings"))).contains("sample: checked against streams [9], not the streams the "
                                                         + "catalogue was checked against [6, 7]: its event types "
                                                         + "were judged on those (leave out stream_ids and sample "
                                                         + "to check against them)");

        // The catalogue's own streams, in any order: nothing said.
        arguments.put("stream_ids", List.of(7, 6));
        arguments.put("name", "ACME-Events-2");
        final Map<String, Object> same = world.call(tool, arguments);
        assertThat(same).containsKey("saved");
        assertThat(String.valueOf(same.get("warnings"))).doesNotContain("not the streams");

        // A draft (not saved) is checked on what it is given, without a word.
        final Map<String, Object> draft = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "splitter", Map.of("kind", "delimited", "header", true), "stream_ids", List.of(9)));
        assertThat(draft).doesNotContainKey("saved");
        assertThat(String.valueOf(draft.get("warnings"))).doesNotContain("not the streams");
    }

    // The build's survey, its examples from the streams given.
    private void surveyed(final List<Integer> streams) {
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, SurveyDoc.docName("ACME")).getUuid();
        final List<Object> examples = new ArrayList<>();
        streams.forEach(stream -> examples.add(Map.of("text", "2026-09-28T10:00:00.000Z,login,alice,ok,s1,ws01",
                "location", Map.of("stream", stream, "part", 0, "record", 0))));
        final Map<String, Object> state = Map.of("feed", "ACME", "format", "csv", "streams_read", List.of(1, 2, 3, 4,
                5, 10, 11), "surveys", List.of(), "shapes", Map.of("row:action=login", Map.of("count", 3,
                "examples", examples, "streams", streams)));
        world.world.docs.put(uuid, ((DocumentationDoc) world.world.docs.get(uuid)).copy()
                .data(SurveyDoc.render(state)).build());
    }

    // The build's catalogue, checked against the streams given.
    private void catalogueCheckedOn(final List<Integer> streams) {
        final Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", "Acme");
        block.put("fields", List.of());
        block.put("event_types", List.of(confirmedType("Logon", "Logon", "A user logged on", "login", "Logon")));
        block.put("catch_all", Map.of("status", "confirmed", "allow_unknown", "other lines carry no activity"));
        block.put("confirming", Map.of("streams", streams));
        final String notes = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(notes, DocumentationDoc.builder().uuid(notes).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n" + SourceNotes.block(GroupCatalogues.stored(block)) + "\n")
                .build());
    }

    @Test
    void aSaveGivenNoSampleIsRefusedWhenTheBuildHasNoSampleStreams() {
        // Saved unchecked, the forms the check drives were skipped without a word.
        world.facts.ownRaw = List.of();
        final Map<String, Object> refused = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "sample", List.of(), "build", "acme-v1", "name", "ACME-Events"));

        assertThat(String.valueOf(refused.get("error"))).contains("has no sample streams of its own")
                .contains("Give stream_ids (the sample streams) or sample");
        assertThat(refused).doesNotContainKey("saved");
        Mockito.verifyNoInteractions(world.sampleStreamTexts);
    }

    @Test
    void aSaveWhoseCheckReadNoRecordIsNotSaved() {
        // 0 records checked says nothing of the mapping: a problem, not ok.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", ""), List.of()));

        final Map<String, Object> result = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "stream_ids", List.of(7), "splitter", Map.of("kind", "delimited", "header", true), "build",
                "acme-v1", "name", "ACME-Events"));

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(result).doesNotContainKey("saved");
        assertThat((List<?>) result.get("problems")).anySatisfy(p -> assertThat(String.valueOf(p))
                .contains("no sample record was checked").contains("give stream_ids"));
        // Not saving, a call made for the code alone still comes back with it.
        final Map<String, Object> unsaved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "stream_ids", List.of(7), "splitter", Map.of("kind", "delimited", "header", true)));
        assertThat(unsaved.get("ok")).isEqualTo(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void fieldsOnlyInRecordsTheSurveyFoundPastTheSamplesCutAreChecked() {
        // A sample read to its 4,004th record of 25,000: a file upload's name, only in records near the end, was
        // refused as in none of the sample's records, so the agent read it through raw XPath.
        final String head = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "alice"}
                {"ts": "2026-09-28T10:01:00.000Z", "host": "ws02", "user": "bob"}
                """;
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", head), List.of("stream 7 is read up to its first 172 characters"),
                List.of(new SampleStreamTexts.Cut("stream 7", 7L, 0))));
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace(
                "{\"path\": \"EventDetail/Authenticate/User/Id\", \"field\": \"user\"}",
                "{\"path\": \"EventDetail/Authenticate/User/Id\", \"field\": \"user\"}, "
                + "{\"path\": \"EventDetail/Authenticate/Data\", \"data_name\": \"fname\", \"field\": \"fname\"}"),
                Map.class);
        final Map<String, Object> arguments = Map.of("mapping", mapping, "stream_ids", List.of(7), "build",
                "acme-v1", "name", "ACME-Events");

        final Map<String, Object> unchecked = world.call(tool, arguments);
        assertThat(findings(unchecked)).as("without the survey").anyMatch(p -> p.contains("'fname'"));

        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, SurveyDoc.docName("ACME"))
                .getUuid();
        final Map<String, Object> state = Map.of("feed", "ACME", "format", "json lines", "streams_read", List.of(7),
                "surveys", List.of(), "shapes", Map.of("upload", Map.of("count", 1, "streams", List.of(7),
                "examples", List.of(Map.of("text", "{\"ts\": \"2026-09-28T23:59:00.000Z\", \"host\": \"ws09\", "
                                                   + "\"user\": \"erin\", \"fname\": \"report.pdf\"}",
                        "location", Map.of("stream", 7, "part", 0, "record", 24_000))))));
        world.world.docs.put(uuid, ((DocumentationDoc) world.world.docs.get(uuid)).copy()
                .data(SurveyDoc.render(state)).build());
        final Map<String, Object> checked = world.call(tool, Map.of("mapping", mapping, "stream_ids", List.of(7),
                "build", "acme-v1", "name", "ACME-Events-2"));

        assertThat(findings(checked)).noneMatch(p -> p.contains("'fname'"));
        assertThat(list(checked.get("warnings"))).contains("sample: 1 record(s) the survey found further into "
                                                           + "streams [7] than the sample is read to are checked "
                                                           + "too");
    }

    @Test
    void aSampleCutShortIsCheckedOutsideABuild() {
        // A translation checked with no build, its sample read only part way, failed with a NullPointerException
        // looking for the build's survey.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CUT_HEAD), List.of("stream 7 is read up to its first 172 characters"),
                List.of(new SampleStreamTexts.Cut("stream 7", 7L, 0))));

        final Map<String, Object> checked = world.call(tool, Map.of("mapping", JsonUtil.readValue(GOOD, Map.class),
                "stream_ids", List.of(7)));

        assertThat(checked).doesNotContainKey("error");
        assertThat(checked.get("ok")).isEqualTo(true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSavedXsltChangedByItsUuidAloneReadsItsBuildsSurvey() {
        // A change to a saved XSLT given by its uuid, without build, and a sample cut short: the records the build's
        // survey found past the cut are checked, as they are when build is given.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace(
                "{\"path\": \"EventDetail/Authenticate/User/Id\", \"field\": \"user\"}",
                "{\"path\": \"EventDetail/Authenticate/User/Id\", \"field\": \"user\"}, "
                + "{\"path\": \"EventDetail/Authenticate/Data\", \"data_name\": \"fname\", \"field\": \"fname\"}"),
                Map.class);
        // Saved first with a sample holding fname, so the change below is checked against the cut stream alone.
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1", "name",
                "ACME-Events", "sample", CUT_HEAD + "{\"ts\": \"2026-09-28T23:59:00.000Z\", \"host\": \"ws09\", "
                                         + "\"user\": \"erin\", \"fname\": \"report.pdf\"}\n"));
        final String xsltUuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        final String surveyUuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, SurveyDoc.docName("ACME"))
                .getUuid();
        final Map<String, Object> state = Map.of("feed", "ACME", "format", "json lines", "streams_read", List.of(7),
                "surveys", List.of(), "shapes", Map.of("upload", Map.of("count", 1, "streams", List.of(7),
                "examples", List.of(Map.of("text", "{\"ts\": \"2026-09-28T23:59:00.000Z\", \"host\": \"ws09\", "
                                                   + "\"user\": \"erin\", \"fname\": \"report.pdf\"}",
                        "location", Map.of("stream", 7, "part", 0, "record", 24_000))))));
        world.world.docs.put(surveyUuid, ((DocumentationDoc) world.world.docs.get(surveyUuid)).copy()
                .data(SurveyDoc.render(state)).build());
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CUT_HEAD), List.of("stream 7 is read up to its first 172 characters"),
                List.of(new SampleStreamTexts.Cut("stream 7", 7L, 0))));

        final Map<String, Object> checked = world.call(tool, Map.of("mapping", mapping, "stream_ids", List.of(7),
                "uuid", xsltUuid));

        assertThat(checked).doesNotContainKey("error");
        assertThat(findings(checked)).noneMatch(p -> p.contains("'fname'"));
        assertThat(list(checked.get("warnings"))).contains("sample: 1 record(s) the survey found further into "
                                                           + "streams [7] than the sample is read to are checked "
                                                           + "too");
    }

    @Test
    void anUpdatesTargetsWrittenAsGroupsOfNameAndValueDataAreWrittenPerPropertyInBothSnapshots() {
        // Each target in After alone, its modifiedProperties a for_each group of name and value Data (the values JSON
        // text), and no old value written anywhere.
        final Map<String, Object> mapping = JsonUtil.readValue("""
                {"input": "json", "json_layout": "lines",
                 "common": [{"path": "EventTime/TimeCreated", "field": "ts"},
                            {"path": "EventSource/System/Name", "value": "Directory"},
                            {"path": "EventSource/System/Environment", "value": "Test"},
                            {"path": "EventSource/Generator", "value": "audit"},
                            {"path": "EventSource/Device/HostName", "value": "dir01"}],
                 "events": [{"name": "update_user", "fields": [
                     {"path": "EventDetail/TypeId", "value": "Update-User"},
                     {"path": "EventDetail/Update/After/User", "for_each": {"array": "targetResources"},
                      "fields": [{"path": "Id", "field": "id"},
                                 {"path": "Data", "data_name": "modifiedProperty",
                                  "for_each": {"array": "modifiedProperties"},
                                  "fields": [{"path": "Data", "data_name": "name", "field": "displayName"},
                                             {"path": "Data", "data_name": "value", "field": "newValue"}]}]}]}]}""",
                Map.class);
        final String sample = String.join("\n",
                target("u-1", "DisplayName", "[\\\"Sam T\\\"]", "[\\\"Sam Taylor\\\"]", "JobTitle", "[]",
                        "[\\\"Lead\\\"]"),
                target("u-2", "AccountEnabled", "[true]", "[false]", "DisplayName", "[\\\"Kate\\\"]",
                        "[\\\"Kate J\\\"]"),
                target("u-3", "AccountEnabled", "[false]", "[true]", "JobTitle", "[\\\"Lead\\\"]",
                        "[\\\"Manager\\\"]"),
                target("u-4", "DisplayName", "[\\\"Al\\\"]", "[\\\"Al Smith\\\"]", "JobTitle", "[]",
                        "[\\\"Analyst\\\"]")) + "\n";

        final Map<String, Object> result = world.call(tool, Map.of("mapping", mapping, "sample", sample,
                "include_xslt", true));

        assertThat(findings(result)).anySatisfy(warning -> assertThat(warning)
                .startsWith(BuildTranslationXsltTool.SNAPSHOT_CHANGES)
                .contains("EventDetail/Update/Before/User too (its old values there)"));
        assertThat(String.valueOf(result.get("xslt")))
                .contains("<Before>")
                .contains("*[normalize-space(@key)='oldValue']")
                .doesNotContain("modifiedProperty'");
    }

    // A JSON line of one target, two properties changed.
    private static String target(final String id,
                                 final String name1,
                                 final String old1,
                                 final String new1,
                                 final String name2,
                                 final String old2,
                                 final String new2) {
        return "{\"ts\": \"2026-09-28T10:00:00.000Z\", \"targetResources\": [{\"id\": \"" + id + "\", "
               + "\"modifiedProperties\": [{\"displayName\": \"" + name1 + "\", \"oldValue\": \"" + old1
               + "\", \"newValue\": \"" + new1 + "\"}, {\"displayName\": \"" + name2 + "\", \"oldValue\": \""
               + old2 + "\", \"newValue\": \"" + new2 + "\"}]}]}";
    }

    @Test
    void aCallWithNoMappingChangesOrUuidSaysChangesNoneBuildsTheDraftAsDrafted() {
        // The saved draft is the mapping itself (jq ".mapping" gives null): the refusal says changes={} builds it.
        assertThat(String.valueOf(world.call(tool, Map.of("build", "acme-v1")).get("error")))
                .contains("changes={} builds it as drafted", "with jq \".mapping\" it gives none");
    }

    @Test
    void aGroupWithNeitherBuildNorUuidIsRefused() {
        // It failed with a NullPointerException rather than saying what to give.
        final Map<String, Object> result = world.call(tool, Map.of("mapping", JsonUtil.readValue(GOOD, Map.class),
                "group", "Messaging"));

        assertThat(String.valueOf(result.get("error"))).contains("give build");
    }

    // A result's problems and warnings, as text.
    private static List<String> findings(final Map<String, Object> result) {
        assertThat(result).as("a result, not a refusal").doesNotContainKey("error");
        final List<String> out = new ArrayList<>();
        JsonValues.listOrEmpty(result.get("problems")).forEach(p -> out.add(String.valueOf(p)));
        JsonValues.listOrEmpty(result.get("warnings")).forEach(w -> out.add(String.valueOf(w)));
        return out;
    }

    @Test
    void theRuleForTheRestKeptUnknownIsPutAsTheRecordsNoOtherRuleMatches() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Object> events = new ArrayList<>(list(mapping.get("events")));
        final Map<String, Object> rest = new LinkedHashMap<>(map(events.get(1)));
        rest.put("allow_unknown", "status lines carry no activity");
        events.set(1, rest);
        mapping.put("events", events);
        final String sample = "time,action,user,result,sid,host,port\n2026-09-28T10:00:00.000Z,login,alice,ok,s1,ws01,"
                              + "22\n2026-09-28T10:01:00.000Z,status,,,,ws01,0\n";

        final Map<String, Object> shown = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1", "name", "N",
                "sample", sample));

        assertThat(shown.get("status")).isEqualTo("needs_review");
        assertThat((String) shown.get("show_user")).contains("#### Records no other rule matches (rule `other`)\n\n- 1 "
                                                             + "of the 2 sample records\n");
    }

    @Test
    void inStroomsChatTheChatShowsWhatAReviewShows() {
        // Told to show show_user itself, the agent didn't, and the form spoke of what was shown in the chat. Stroom
        // AI's chat shows it; any other client's agent is told to.
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        final Map<String, Object> args = Map.of("mapping", kept, "build", "acme-v1", "name", "N", "sample", SAMPLE);

        final Map<String, Object> elsewhere = world.call(tool, args);
        world.sessionKind = ToolSession.Kind.CHAT;
        world.sessionId = "42";
        final Map<String, Object> inChat = world.call(tool, args);

        assertThat(elsewhere.get("status")).isEqualTo("needs_review");
        assertThat(String.valueOf(elsewhere.get("hint"))).startsWith(TranslationBuilds.SHOW_USER_FIRST
                                                                     + " call build_translation_xslt again");
        assertThat(inChat.get("status")).isEqualTo("needs_review");
        assertThat(inChat.get("show_user")).isEqualTo(elsewhere.get("show_user"));
        assertThat(String.valueOf(inChat.get("hint"))).startsWith(TranslationBuilds.SHOW_USER_SHOWN
                                                                  + " call build_translation_xslt again")
                .doesNotContain("Show the user show_user");
    }

    @Test
    void inStroomsChatOneCallShowsTheRecordsKeptAsUnknownRightAboveTheirFormAndSavesOnItsAnswer() {
        final Map<String, Object> kept = keptAsUnknown();
        world.sessionKind = ToolSession.Kind.CHAT;
        world.sessionId = "42";
        world.forms = true;
        world.showsTables = true;
        world.answers.put("Translate these records", "yes");

        final Map<String, Object> done = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));

        assertThat(done).as(String.valueOf(done)).containsKey("saved").doesNotContainEntry("status", "needs_review")
                .doesNotContainKey("review_id");
        assertThat(world.chat).hasSize(2);
        assertThat(world.chat.getFirst()).isEqualTo("table: ### Records to translate as Unknown events");
        assertThat(world.chat.getLast()).startsWith("form: Translate these records as Unknown events");
    }

    @Test
    void overMcpTheRecordsKeptAsUnknownStopTheCallOnceThenTheSameCallAsksTheirForm() {
        final Map<String, Object> kept = keptAsUnknown();
        world.forms = true;
        world.answers.put("Translate these records", "yes");
        final Map<String, Object> args = Map.of("mapping", kept, "build", "acme-v1", "name", "N", "sample", SAMPLE);

        assertThatThrownBy(() -> world.callOnce(tool, args)).isInstanceOfSatisfying(NeedsShowing.class, stop -> {
            assertThat(stop.result()).containsEntry("status", "needs_showing").doesNotContainKey("review_id");
            assertThat(String.valueOf(stop.result().get("table")))
                    .startsWith("### Records to translate as Unknown events");
        });
        assertThat(world.shown).isEmpty();
        final Map<String, Object> done = world.callOnce(tool, args);
        assertThat(done).as(String.valueOf(done)).containsKey("saved");
        assertThat(world.shown).hasSize(1);
    }

    @Test
    void inStroomsChatOneCallShowsAConfirmedEventTypeTranslatedOtherwiseRightAboveItsForm() {
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        world.sessionKind = ToolSession.Kind.CHAT;
        world.sessionId = "42";
        world.forms = true;
        world.showsTables = true;
        world.answers.put("This mapping translates event types you confirmed otherwise", "Keep the mapping's change");
        world.answers.put("Translate these records", "yes");

        final Map<String, Object> done = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));

        assertThat(done).as(String.valueOf(done)).containsKey("saved").doesNotContainKey("review_id");
        assertThat(world.chat).hasSize(4);
        assertThat(world.chat.getFirst()).isEqualTo("table: ### Event types you confirmed that this mapping translates "
                                                    + "otherwise");
        assertThat(world.chat.get(1)).startsWith("form: This mapping translates event types you confirmed otherwise");
        assertThat(world.chat.get(2)).isEqualTo("table: ### Records to translate as Unknown events");
        assertThat(world.chat.get(3)).startsWith("form: Translate these records as Unknown events");
    }

    @Test
    void anEventTypeTheUserConfirmedThatTheMappingTranslatesOtherwiseIsPutToThemBeforeSaving() {
        // Logoffs the user confirmed went to Unknown, unsaid.
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();

        // Saving, it's shown in the chat first, before the Unknown review.
        final Map<String, Object> shown = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        assertThat(shown.get("status")).isEqualTo("needs_review");
        assertThat((String) shown.get("show_user")).startsWith("### Event types you confirmed that this mapping "
                                                               + "translates otherwise")
                .contains("| Authenticate-Logoff (status check) | action = status | Authenticate, Action Logoff, "
                          + "TypeId Authenticate-Logoff | 2 | Unknown | status |");
        world.forms = true;
        world.answers.put("This mapping translates event types you confirmed otherwise", "Keep the mapping's change");
        world.answers.put("Translate these records", "yes");

        // With forms, one call: the change shown right above its form, then the records kept as Unknown right above
        // theirs, saying what the user confirmed of them; no review round.
        final Map<String, Object> done = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        assertThat(world.shown).hasSize(2).first().asString()
                .isEqualTo("This mapping translates event types you confirmed otherwise.");
        assertThat(world.shownFirst).hasSize(2);
        assertThat(world.shownFirst.getFirst()).contains("Event types you confirmed that this mapping translates "
                                                        + "otherwise");
        assertThat(world.shownFirst.getLast()).contains("Authenticate-Logoff (status check) (2 records), confirmed as "
                                                       + "Authenticate, Action Logoff, TypeId Authenticate-Logoff");

        // Agreed to once, the change isn't asked about again on the way to saving, nor saved again.
        assertThat(done).as(String.valueOf(done)).containsKey("saved");
        assertThat(ToolJson.dumps(done.get("warnings"))).doesNotContain("confirmed event type");
        final String uuid = String.valueOf(map(done.get("saved")).get("uuid"));
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        assertThat(world.call(tool, Map.of("mapping", kept, "uuid", uuid, "build", "acme-v1", "sample", SAMPLE)))
                .containsKey("saved");
        assertThat(world.asked).isEmpty();
    }

    @Test
    void theBuildsLatestMappingIsTheOneSentForItsTranslationThenItsDraftThenTheOneKept() {
        // What catalogue_event_types reads the records with: the build's translation as it is now.
        assertThat(world.builds.latestMapping(world.context(), "acme-v1")).isEmpty();
        final Map<String, Object> draft = Map.of("input", "json", "events", List.of());
        SentMappings.remember(world.context(), SentMappings.DRAFT + "acme-v1", draft);
        assertThat(world.builds.latestMapping(world.context(), "acme-v1")).contains(draft);

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(),
                "build", "acme-v1", "name", "ACME-Events"));
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        assertThat(world.builds.latestMapping(world.context(), "acme-v1").orElseThrow())
                .containsEntry("input", TranslationWorld.mapping().get("input"))
                .containsKey("events")
                .isEqualTo(SentMappings.sent(world.context(), uuid).orElseThrow());
        // A session without a workspace: the one kept with the XSLT.
        assertThat(world.builds.latestMapping(BuildToolCalls.context(), "acme-v1").orElseThrow())
                .containsEntry("input", TranslationWorld.mapping().get("input"));
    }

    @Test
    void aGroupsTranslationGivenNoNameIsSentForTheXsltNamedAfterTheGroup() {
        // A group's call gave build and group but no name, so its target was "" and the user's answer to the
        // confirmed-changed form was kept nowhere; the Unknown review that followed took the only reviewed=, and the
        // two reviews were asked in turn for ever.
        final BuildTranslationXsltTool.Request request = BuildTranslationXsltTool.Request.of(new ToolCall("1",
                ToolName.BUILD_TRANSLATION_XSLT.id(), ToolJson.dumps(Map.of("mapping", Map.of(), "build", "walk-1",
                        "group", "Directory"))), tool);

        assertThat(request.target()).isEqualTo("walk-1/Directory");
    }

    @Test
    void withoutFormsAConfirmedChangeWhoseReviewIdComesBackIsKeptAsAgreed() {
        // With no form to ask, the review's id coming back is the user's agreement, kept in the build record as a
        // form's "Keep the mapping's change" is. The logins confirmed as Action Other; the mapping's logon rule writes
        // Logon.
        confirmedNotes(confirmedType("Authenticate-Logon", "new session", "A session began", "login", "Other"));
        final String logins = SAMPLE.replace(",status,,,,", ",login,carol,ok,s3,");
        final Map<String, Object> shown = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", logins));
        assertThat(shown.get("status")).isEqualTo("needs_review");

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", logins, "reviewed", shown.get("review_id")));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        // Agreed, the change is no longer the agent's to act on.
        assertThat(JsonValues.strings(saved.get("warnings")))
                .noneMatch(warning -> warning.startsWith("confirmed event type Authenticate-Logon"));
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        assertThat(world.builds.agreed(TranslationBuilds.CONFIRMED_CHANGED, uuid, "acme-v1", "N"))
                .containsEntry("Authenticate-Logon in logon", "Authenticate, Action Logon");
        // Kept with the XSLT: saved again, the change is neither shown nor asked about.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "uuid", uuid,
                "build", "acme-v1", "sample", logins));
        assertThat(again).as(String.valueOf(again)).containsKey("saved").doesNotContainEntry("status", "needs_review");
        assertThat(world.asked).isEmpty();
    }

    @Test
    void withoutFormsTheTwoReviewsAreEachShownOnceNotInTurnForEver() {
        // Both reviews take the one reviewed argument; without forms the confirmed-changed review, passed, kept
        // nothing, so the Unknown review's id brought it back, and the two were asked in turn for up to 40 rounds.
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        final List<Object> reviewIds = new ArrayList<>();
        Map<String, Object> reply = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        for (int round = 0; round < 6 && "needs_review".equals(reply.get("status")); round++) {
            reviewIds.add(reply.get("review_id"));
            reply = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N", "sample", SAMPLE,
                    "reviewed", reply.get("review_id")));
        }

        assertThat(reviewIds).hasSize(2).doesNotHaveDuplicates();
        // The Unknown agreement is a confirmation, given only in a form: refused, saying no form can be shown.
        assertThat(reply).as(String.valueOf(reply)).containsKey("error").doesNotContainKey("saved");
    }

    @Test
    void withoutFormsAConfirmedChangeAgreedIsKeptForItsOwnTargetOnly() {
        // The review's id come back is the user's agreement, kept as a form's is: for the XSLT it was shown for, not
        // another.
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        final Map<String, Object> first = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        final Map<String, Object> unknown = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name",
                "N", "sample", SAMPLE, "reviewed", first.get("review_id")));
        assertThat((String) unknown.get("show_user")).startsWith("### Records to translate as Unknown events");

        // Another target (another XSLT's name) has had no review: shown to it too.
        final Map<String, Object> other = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N2",
                "sample", SAMPLE, "reviewed", unknown.get("review_id")));
        assertThat(other).containsEntry("status", "needs_review");
        assertThat((String) other.get("show_user")).startsWith("### Event types you confirmed that this mapping "
                                                               + "translates otherwise");
    }

    @Test
    void aSavedTranslationKeepsTheCatalogueItFollowsSoAChangedOneReopensIt() {
        final InputDigests inputs = new InputDigests(world.world::records, world.world::guard,
                world.world.documentAccess, () -> Mockito.mock(EventsFreshness.class));
        tool.setInputDigests(() -> inputs);
        confirmedNotes(confirmedType("Logon", "new session", "A session began", "login", "Logon"));

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", LOGONS));
        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        assertThat(inputs.changed("acme-v1", InputDigests.translation(uuid), null)).isEmpty();

        confirmedNotes(confirmedType("Logon", "new session", "A session began", "login", "Other"));
        assertThat(inputs.changed("acme-v1", InputDigests.translation(uuid), null))
                .map(InputDigests.Changed::input).contains(InputDigests.CATALOGUE_CONTENT);
    }

    @Test
    void changesToATranslationSavedBeforeTheCatalogueChangedAreRefusedAndTheRedraftIsSavedWhole() {
        // Changes merged into the mapping saved before the catalogue was confirmed again, the redraft never sent; then
        // the redraft, saved whole, lost the user's Generator and Device.
        final InputDigests inputs = new InputDigests(world.world::records, world.world::guard,
                world.world.documentAccess, () -> Mockito.mock(EventsFreshness.class));
        tool.setInputDigests(() -> inputs);
        world.facts.inputs = inputs;
        confirmedNotes(confirmedType("Logon", "new session", "A session began", "login", "Logon"));
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", LOGONS));
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        final String code = world.xslt(uuid).getData();
        confirmedNotes(confirmedType("Logon", "new session", "A session started", "login", "Logon"));
        assertThat(inputs.changed("acme-v1", InputDigests.translation(uuid), null)).isPresent();

        final Map<String, Object> refused = world.call(tool, Map.of("uuid", uuid, "changes", Map.of("common",
                GENERATOR_CHANGE), "sample", LOGONS));

        assertThat(String.valueOf(refused.get("error"))).contains("Nothing was saved", "catalogue was confirmed again",
                "uuid=" + uuid + " mapping=<the draft>");
        assertThat(world.xslt(uuid).getData()).isEqualTo(code);

        // Saved whole: the result's next step read over the save (its inputs recorded), so it no longer says the
        // translation predates the catalogue; and changes go on from it.
        final BuildPlan plan = Mockito.spy(world.plan);
        final List<Boolean> staleWhenRead = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            staleWhenRead.add(inputs.changed("acme-v1", InputDigests.translation(uuid), null).isPresent());
            return inv.callRealMethod();
        }).when(plan).withNext(Mockito.any(), Mockito.any(), Mockito.any());
        final BuildTranslationXsltTool saving = new BuildTranslationXsltTool(world.docs, world.builds,
                world.eventVersions, world.requiredImports, world.consent, world.sampleStreamTexts, world.stepping,
                world.agentInstructions, () -> world.auditLog, world.currentTranslations, world.groups,
                Mockito.mock(LookupKeyCounts.class), plan, world.clock);
        saving.setInputDigests(() -> inputs);
        final Map<String, Object> whole = world.call(saving, Map.of("uuid", uuid, "mapping",
                TranslationWorld.mapping(), "sample", LOGONS));
        assertThat(whole).as("%s", whole).containsKey("saved");
        assertThat(staleWhenRead).isNotEmpty().last().isEqualTo(false);
        assertThat(world.call(tool, Map.of("uuid", uuid, "changes", Map.of("common", GENERATOR_CHANGE), "sample",
                LOGONS))).containsKey("saved");
    }

    @Test
    void changesToATranslationSavedBeforeTheBuildWasDraftedAgainAreRefused() {
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", LOGONS));
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        assertThat(world.call(tool, Map.of("uuid", uuid, "changes", Map.of("common", GENERATOR_CHANGE), "sample",
                LOGONS))).containsKey("saved");
        // Saved a minute ago, as Stroom stamps a save (the test's store doesn't).
        world.world.docs.put(uuid, world.xslt(uuid).copy().updateTimeMs(System.currentTimeMillis() - 60_000L)
                .build());
        final Map<String, Object> draft = world.call(world.draftTool(), Map.of("build", "acme-v1", "samples",
                List.of(LOGONS), "schema_version", TranslationWorld.VERSION));
        assertThat(draft).as("%s", draft).containsKey("mapping");

        final Map<String, Object> refused = world.call(tool, Map.of("uuid", uuid, "changes", Map.of("common",
                GENERATOR_CHANGE), "sample", LOGONS));

        assertThat(String.valueOf(refused.get("error"))).contains("Nothing was saved",
                "drafted the build's mapping again", "mapping=<the draft>");
    }

    @Test
    void whatTheUserConfirmedFollowedSaysTheChangesHeldUnsavedThatAWholeMappingReplaces() {
        // The user's Generator and Device, sent as changes and held unsaved on "Follow what I confirmed", were lost
        // when the agent sent the redraft whole.
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        final Map<String, Object> shown = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        world.forms = true;
        world.answers.put("This mapping translates event types you confirmed otherwise", "Follow what I confirmed");

        final Map<String, Object> followed = world.call(tool, Map.of("changes", Map.of("common", GENERATOR_CHANGE),
                "build", "acme-v1", "name", "N", "sample", SAMPLE, "reviewed", shown.get("review_id")));

        assertThat(followed).as("%s", followed).containsEntry("ok", false).containsKey("next_changes_apply_to");
        assertThat(JsonValues.strings(followed.get("unsaved_changes"))).isNotEmpty()
                .anySatisfy(change -> assertThat(change).contains("EventSource/Generator"));
        assertThat((String) followed.get("hint")).contains("Changes not saved are held for this XSLT",
                "A whole mapping= replaces them", "carry them into it");

        // Called again unchanged: refused, not asked again, saying the same.
        final Map<String, Object> refused = world.call(tool, Map.of("changes", Map.of(), "build", "acme-v1",
                "name", "N", "sample", SAMPLE));
        assertThat((String) refused.get("error")).contains("not asked again", "Changes not saved are held",
                "A whole mapping= replaces them");
    }

    @Test
    void aRefusedBuildSaysItsChangesAreKeptAndWhatTheNextChangesApplyTo() {
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", LOGONS));
        final String uuid = String.valueOf(((Map<?, ?>) saved.get("saved")).get("uuid"));
        // The Device's only element removed, with no form to ask the user for it: refused.
        final Map<String, Object> changes = Map.of("common", List.of(Map.of("path", "EventSource/Device/HostName",
                "remove", true)));

        final Map<String, Object> refused = world.call(tool, Map.of("uuid", uuid, "changes", changes, "sample",
                LOGONS));

        assertThat((String) refused.get("error")).as("%s", refused)
                .contains("This call's changes are kept, not saved:", "EventSource/Device/HostName",
                        "Next changes apply to: this call's mapping (with any changes it applied), kept for XSLT "
                        + uuid);
        assertThat(SentMappings.sent(world.context(), uuid)).isPresent();
    }

    @Test
    void aBuildWhoseExtractionTakesTooLongNamesItAndSaysWhatTheNextChangesApplyTo() {
        final String words = "the quarterly results for the regional sales team and the auditors please review "
                             + "attached";
        final String sample = "time,action,user,result,sid,host\n"
                              + "2026-09-28T10:00:00.000Z,login,alice,ok," + words + ",ws01\n";
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", LOGONS));
        final String uuid = String.valueOf(((Map<?, ?>) saved.get("saved")).get("uuid"));
        // An extraction whose regex backtracks for far longer than the check's time limit on the sample's text.
        final Map<String, Object> changes = Map.of("extract", List.of(Map.of("field", "sid", "regex",
                "^(\\w+?\\s?)*?:\\s*(.*?)$", "names", List.of("prefix", "rest"))));

        final Map<String, Object> failed = world.call(tool, Map.of("uuid", uuid, "changes", changes, "sample",
                sample));

        assertThat(failed).as("%s", failed).containsEntry("ok", false).doesNotContainKey("error");
        assertThat(JsonValues.strings(failed.get("problems")))
                .filteredOn(problem -> problem.contains("took too long to match"))
                .singleElement().asString()
                .startsWith("sample: extract[0] (sid): The pattern '^(\\w+?\\s?)*?:\\s*(.*?)$' took too long");
        assertThat((String) failed.get("next_changes_apply_to"))
                .startsWith("this call's mapping (with any changes it applied), kept for XSLT " + uuid);
    }

    @Test
    void theSampleChecksProblemsAreSaidOnceInTheResultsProblems() {
        // Said in both, a problem for each of 2,000 entries came to some 12,000 characters twice over.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("\"field\": \"user\"",
                "\"field\": \"usr\""), Map.class);

        final Map<String, Object> checked = world.call(tool, Map.of("mapping", mapping, "sample", CUT_HEAD));

        assertThat(JsonValues.strings(checked.get("problems")))
                .filteredOn(problem -> problem.contains("'usr'"))
                .singleElement().asString()
                .startsWith("sample: ");
        final Map<String, Object> check = JsonValues.map(checked.get("sample_check"));
        assertThat(check).doesNotContainKey("problems").containsKey("records");
        assertThat(String.valueOf(check.get("problems_note"))).contains("the result's problems");
        assertThat(JsonUtil.writeValueAsString(checked, false).split("'usr'", -1)).hasSize(2);
    }

    @Test
    void whatTheUserConfirmedFollowedWithNoChangesHeldSaysNoneAreHeld() {
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        final Map<String, Object> shown = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        world.forms = true;
        world.answers.put("This mapping translates event types you confirmed otherwise", "Follow what I confirmed");

        final Map<String, Object> followed = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name",
                "N", "sample", SAMPLE, "reviewed", shown.get("review_id")));

        assertThat(followed).doesNotContainKey("unsaved_changes");
        assertThat((String) followed.get("hint")).doesNotContain("Changes not saved");
    }

    @Test
    void aRequiredElementLeftOutWhenEmptyIsExplainedForTheAgentToPassOnStillAWarning() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Object> events = new ArrayList<>(list(mapping.get("events")));
        events.add(0, JsonUtil.readValue("{\"name\": \"launch\", \"when\": [{\"field\": \"action\", "
                                         + "\"equals\": \"exec\"}], \"fields\": [{\"path\": "
                                         + "\"EventDetail/TypeId\", \"value\": \"Launch\"}, {\"path\": "
                                         + "\"EventDetail/Process/Action\", \"value\": \"Execute\"}, {\"path\": "
                                         + "\"EventDetail/Process/Type\", \"value\": \"Application\"}, "
                                         + "{\"path\": \"EventDetail/Process/Command\", \"field\": \"sid\"}]}",
                Map.class));
        mapping.put("events", events);

        final Map<String, Object> built = world.call(tool, Map.of("mapping", mapping, "sample", LOGONS));

        assertThat(JsonValues.strings(built.get("warnings"))).as("%s", built).anySatisfy(warning ->
                assertThat(warning).contains("launch", "] required [", "'EventDetail/Process/Command'",
                        "are left out when their input fields are empty"));
        assertThat(JsonValues.strings(built.get(BuildTranslationXsltTool.REQUIRED_EXPLAINED))).anySatisfy(said ->
                assertThat(said).contains("Event type 'launch'", "EventDetail/Process/Command",
                        "The sample has no records of this event type"));
        assertThat((String) built.get("hint")).contains(BuildTranslationXsltTool.REQUIRED_EXPLAINED,
                "default value per element", "not a form");
        assertThat(world.asked).isEmpty();
    }

    @Test
    void aDataFieldNamedWithAnotherActionElementIsWorthALookForTheAgentAtTheSave() {
        // A field added after the catalogue, named with another action element (a SearchString on a View), is noted at
        // the save, never refused.
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", viewing("SearchString"), "build",
                "acme-v1", "name", "N", "sample", VIEWS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(JsonValues.strings(saved.get("warnings"))).anySatisfy(warning -> assertThat(warning)
                .startsWith("worth a look: rule 'view': its Data field SearchString is named with Search"));
    }

    @Test
    void aDataFieldOfNumbersOrNamedWithNoOtherElementIsNotNotedAtTheSave() {
        for (final String field : List.of("port", "host")) {
            final Map<String, Object> saved = world.call(tool, Map.of("mapping", viewing(field), "build",
                    "acme-v1", "name", "N-" + field, "sample", VIEWS));
            assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
            assertThat(ToolJson.dumps(saved.get("warnings"))).as(field).doesNotContain("worth a look: rule");
        }
    }

    // Views of a page, each with a search string and a port.
    private static final String VIEWS = """
            time,action,user,host,port,SearchString
            2026-09-28T10:00:00.000Z,view,alice,ws01,443,invoices
            2026-09-28T10:01:00.000Z,view,bob,ws02,443,payroll 2026
            """;

    // TranslationWorld.MAPPING's common fields, and one rule writing a View with the field as Data.
    private static Map<String, Object> viewing(final String field) {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        mapping.put("events", List.of(JsonUtil.readValue("""
                {"name": "view", "when": [{"field": "action", "equals": "view"}],
                 "fields": [{"path": "EventDetail/TypeId", "value": "View"},
                            {"path": "EventDetail/View/Resource/URL", "value": "https://portal"},
                            {"path": "EventDetail/View/Data", "data_name": "%s", "field": "%s"}]}"""
                .formatted(field, field), Map.class)));
        return mapping;
    }

    @Test
    void aSaveByUuidAloneIsCheckedAgainstTheBuildsCatalogueAsASaveByBuildIs() {
        // Found profiling: a save naming only the XSLT's uuid read no catalogue (the notes were looked up by the
        // call's build, which it doesn't give), so a confirmed event type translated otherwise was saved unsaid.
        final String logins = SAMPLE.replace(",status,,,,", ",login,carol,ok,s3,");
        final Map<String, Object> first = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", logins));
        assertThat(first).as(String.valueOf(first)).containsKey("saved");
        final String uuid = String.valueOf(map(first.get("saved")).get("uuid"));
        // The logins confirmed as Action Other since; the mapping's logon rule writes Logon.
        confirmedNotes(confirmedType("Authenticate-Logon", "new session", "A session began", "login", "Other"));

        final Map<String, Object> byBuild = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build",
                "acme-v1", "name", "N", "sample", logins));
        final Map<String, Object> byUuid = world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "uuid",
                uuid, "sample", logins));

        assertThat(byBuild.get("status")).isEqualTo("needs_review");
        assertThat(byUuid).as(String.valueOf(byUuid)).doesNotContainKey("saved")
                .containsEntry("status", "needs_review");
        assertThat((String) byUuid.get("show_user")).isEqualTo(byBuild.get("show_user"))
                .startsWith("### Event types you confirmed that this mapping translates otherwise");
    }

    @Test
    void theUserMayHaveWhatTheyConfirmedFollowedInstead() {
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        final Map<String, Object> shown = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        world.forms = true;
        world.answers.put("This mapping translates event types you confirmed otherwise", "Follow what I confirmed");

        final Map<String, Object> followed = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name",
                "N", "sample", SAMPLE, "reviewed", shown.get("review_id")));

        assertThat(followed).containsEntry("ok", false).doesNotContainKey("user_says");
        assertThat(followed.get("saved")).isNull();
        assertThat(JsonValues.strings(followed.get("confirmed"))).containsExactly("Authenticate-Logoff (status "
                                                                                  + "check) (recognised by action = "
                                                                                  + "status): confirmed as "
                                                                                  + "Authenticate, Action Logoff, "
                                                                                  + "TypeId Authenticate-Logoff; now "
                                                                                  + "Unknown in rule 'status'");
        assertThat((String) followed.get("hint")).startsWith("Nothing saved. The user wants what they confirmed "
                                                             + "followed");
    }

    @Test
    void theUsersOwnWordsAreActedOnAndTheSameFormIsNotPutToThemAgain() {
        // The user typed their own answer to "keep the mapping's change or follow what you confirmed"; each call after,
        // the mapping unchanged, showed the same table and asked the same form, five to eight times, until the agent
        // wrote the XSLT by hand.
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        final Map<String, Object> shown = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        world.forms = true;
        final String words = "Status checks are a later build's: leave them out of this one";
        world.answers.put("This mapping translates event types you confirmed otherwise", words);
        final Map<String, Object> again = Map.of("mapping", kept, "build", "acme-v1", "name", "N", "sample", SAMPLE,
                "reviewed", shown.get("review_id"));

        // Their words, for the agent to act on: what they mean for each kind, and that nothing is asked again.
        final Map<String, Object> said = world.call(tool, again);
        assertThat(said).containsEntry("ok", false).containsEntry("user_says", words);
        assertThat((String) said.get("hint")).contains("in their own words", "choosing neither", "drop it",
                "asked once more, to pick keep or follow");
        assertThat(world.asked).filteredOn(intro -> intro.startsWith("This mapping translates")).hasSize(1);

        // Called again unchanged: not the same form, but once, a choice of the two answers, their words quoted.
        world.answers.put("You answered", "Follow what I confirmed");
        final Map<String, Object> chosen = world.call(tool, again);
        assertThat(chosen).containsEntry("ok", false).doesNotContainKey("user_says");
        assertThat((String) chosen.get("hint")).startsWith("Nothing saved. The user wants what they confirmed "
                                                           + "followed");
        assertThat(world.asked).filteredOn(intro -> intro.startsWith("This mapping translates")).hasSize(1);
        assertThat(world.asked).filteredOn(intro -> intro.startsWith("You answered: \"" + words + "\"")).hasSize(1);

        // And again, still unchanged, with or without the review: refused, saying to act on their answer; no form,
        // and not the table to show again.
        final int asked = world.asked.size();
        for (final Map<String, Object> call : List.of(again, Map.<String, Object>of("mapping", kept, "build",
                "acme-v1", "name", "N", "sample", SAMPLE))) {
            final Map<String, Object> refused = world.call(tool, call);
            assertThat((String) refused.get("error")).contains("not asked again", "Authenticate-Logoff",
                    "Their answer: \"Follow what I confirmed\"", "Act on it");
        }
        assertThat(world.asked).hasSize(asked);
    }

    @Test
    void anAnswerStartingWithASuggestedOneIsThatAnswer() {
        confirmedStatusAsLogoff();
        final Map<String, Object> kept = keptAsUnknown();
        final Map<String, Object> shown = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        world.forms = true;
        world.answers.put("This mapping translates event types you confirmed otherwise", "follow what I confirmed: "
                                                                                         + "status checks are "
                                                                                         + "logoffs");

        final Map<String, Object> followed = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name",
                "N", "sample", SAMPLE, "reviewed", shown.get("review_id")));

        assertThat(followed).containsEntry("user_says", "follow what I confirmed: status checks are logoffs");
        assertThat((String) followed.get("hint")).startsWith("Nothing saved. The user wants what they confirmed "
                                                             + "followed, as they say (user_says)");
    }

    @Test
    void aTranslationIsNotSavedIntoABuildWhoseCatalogueIsToDo() {
        // Otherwise the catalogue is skipped after three prompts, and a 28k-character mapping saved. The plan's
        // catalogue step says whether it is to do.
        world.facts.catalogued = false;
        world.facts.docs = List.of(FakeBuildFacts.doc("Feed", "f", "Acme"),
                FakeBuildFacts.doc("Documentation", "s", "Acme - Survey"));
        world.facts.ownRaw = List.of(7L);
        world.facts.survey = Map.of("saturated", true, "streams", List.of(7L));

        final ToolResult refused = ShownFirst.execute(tool, BuildToolCalls.call(ToolName.BUILD_TRANSLATION_XSLT.id(),
                        JsonUtil.writeValueAsString(Map.of("mapping", TranslationWorld.mapping(), "build", "acme-v1",
                                "name", "N", "sample", SAMPLE), false)), BuildToolCalls.context());

        assertThat(refused.isError()).isTrue();
        assertThat(refused.text()).startsWith("Nothing saved: build 'acme-v1' has no catalogue of event types the "
                                              + "user has confirmed")
                .contains("catalogue_event_types build=acme-v1");
        assertThat(world.world.created).isEmpty();

        // Catalogued: past the gate, to the mapping's own checks.
        world.facts.catalogued = true;
        assertThat(world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "build", "acme-v1", "name", "N",
                "sample", SAMPLE))).containsKey("sample_check");
    }

    @Test
    void theCatchAllTheUserAgreedToInTheCatalogueIsNotPutToThemAgain() {
        // The catch-all confirmed in catalogue_event_types's form, then the same records put to the user again by the
        // save's "Translate these records as Unknown events".
        final Map<String, Object> notCaught = confirmedType("Authenticate-Logoff", "Logoff", "A user logged off",
                "logout", "Logoff");
        final Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", "Acme");
        block.put("fields", List.of());
        block.put("event_types", List.of(notCaught));
        block.put("catch_all", Map.of("status", "confirmed", "allow_unknown", "status lines carry no activity"));
        final String notes = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(notes, DocumentationDoc.builder().uuid(notes).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n" + SourceNotes.block(GroupCatalogues.stored(block)) + "\n")
                .build());

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", caughtAll("status lines carry no "
                                                                                       + "activity"),
                "build", "acme-v1", "name", "N", "sample", SAMPLE));
        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.shown).isEmpty();

        // A reason the user didn't agree to is put to them, as before.
        final Map<String, Object> other = world.call(tool, Map.of("mapping", caughtAll("the agent's own reason"),
                "build", "acme-v1", "name", "N2", "sample", SAMPLE));
        assertThat(other.get("status")).isEqualTo("needs_review");
    }

    // Logons, and the catch-all for the rest (the status lines) as Unknown, with the reason given.
    private static Map<String, Object> caughtAll(final String reason) {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Object> events = list(mapping.get("events"));
        final Map<String, Object> catchAll = new LinkedHashMap<>();
        catchAll.put("name", "uncatalogued");
        catchAll.put("catch_all", true);
        catchAll.put("allow_unknown", reason);
        catchAll.put("fields", List.of(Map.of("path", "EventDetail/TypeId", "value", "Unknown"),
                Map.of("path", "EventDetail/Unknown/Data", "data_name", "action", "field", "action")));
        mapping.put("events", List.of(events.get(0), catchAll));
        return mapping;
    }

    @Test
    void keepingUnknownNeedsTheUsersConfirmationBeforeSaving() {
        final Map<String, Object> kept = keptAsUnknown();
        // Asked with "no sample records checked", the user couldn't see what went to Unknown. A build with no sample
        // stream of its own: nothing to check against, so refused.
        world.facts.ownRaw = List.of();
        assertThat(world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N")).get("error")).asString()
                .contains("Give stream_ids (the sample streams) or sample");
        // "Keep rest as Unknown (what happened is not known) in the saved XSLT: rest:" was cryptic, and the detail too
        // much tiny text in a form: shown in the chat first, the form short.
        final Map<String, Object> shown = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        assertThat(shown.get("status")).isEqualTo("needs_review");
        final String reviewId = String.valueOf(shown.get("review_id"));
        assertThat((String) shown.get("hint")).contains("reviewed='" + reviewId + "'");
        // Not passed by saying it was reviewed: only by the id of what was shown (as in promote_build).
        final Map<String, Object> again = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE, "reviewed", true));
        assertThat(again.get("status")).isEqualTo("needs_review");
        assertThat((String) again.get("hint")).contains("true is not one");
        final String md = String.valueOf(shown.get("show_user"));
        assertThat(md).startsWith("### Records to translate as Unknown events\n\nAn Unknown event says what happened "
                                  + "isn't known: it has no Authenticate, Create or other action.\n\n#### Records rule "
                                  + "`status` matches\n\n- 2 of the 4 sample records\n- What they hold:\n  - ")
                .contains("  - action: status\n")
                .endsWith("- Reason given: status lines carry no activity\n");
        // Without a form the user can't agree: nothing is saved, and no id is given to pass back.
        final Map<String, Object> refused = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE, "reviewed", reviewId));
        assertThat(refused.get("error")).asString()
                .startsWith("Not done: Translate these records as Unknown events")
                .doesNotContain("confirmation_id");
        world.forms = true;
        world.answers.put("Translate these records", "yes");
        // With forms, one call: the records shown first, right above the form (over /mcp the call stops once), no
        // review round.
        final Map<String, Object> done = world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N",
                "sample", SAMPLE));
        // The form says in plain words which records, without the review id ("rule 'SEGOther': 1651 of 21503 sample
        // records" and "as shown in the chat: e998d10dadc5" left the user unsure which). Bound to the records shown
        // right above it: the form is its one line.
        assertThat(world.shown).singleElement().asString()
                .isEqualTo("Translate these records as Unknown events (what happened in them isn't known; listed in "
                           + "full above)\n" + Consent.DETAILS_ABOVE)
                .doesNotContain(reviewId);
        assertThat(world.shownFirst).singleElement().asString().contains("Records to translate as Unknown events")
                .contains("2 of the 4 sample records");
        assertThat(done).as(String.valueOf(done)).containsKey("saved");
        final String uuid = String.valueOf(map(done.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid)).isNotNull();
        // Checking without saving asks nothing.
        assertThat(world.call(tool, Map.of("mapping", kept))).doesNotContainKey("status");
        // A rule keeping none of the sample Unknown holds nothing to agree to: saved without asking (otherwise the user
        // is asked to keep 'other' as Unknown for "none of the 1000" records).
        final String logins = SAMPLE.replace(",status,,,,", ",login,carol,ok,s3,");
        assertThat(world.call(tool, Map.of("mapping", kept, "build", "acme-v1", "name", "N2", "sample", logins)))
                .containsKey("saved");

        // Asked once per rule, not again on every save. Saved again with the same rule, nothing is asked; with its
        // conditions or reason changed, it is.
        final Map<String, Object> resaved = world.call(tool, Map.of("mapping", kept, "uuid", uuid, "sample",
                SAMPLE));
        assertThat(map(resaved.get("saved")).get("uuid")).isEqualTo(uuid);
        // Not asked, but on the record: kept on the user's earlier answer.
        Mockito.verify(world.auditLog).processed(any(), any(), eq("confirmation"), anyString(),
                eq("granted (earlier): [status]"), eq(true));
        final List<Object> events = new ArrayList<>(list(kept.get("events")));
        final Map<String, Object> status = new LinkedHashMap<>(map(events.get(1)));
        status.put("allow_unknown", "heartbeats only");
        events.set(1, status);
        final Map<String, Object> changed = new LinkedHashMap<>(kept);
        changed.put("events", events);
        assertThat(world.call(tool, Map.of("mapping", changed, "uuid", uuid, "sample", SAMPLE))).containsKey("saved");
        assertThat(world.shown).hasSize(2);
    }

    @Test
    void theSampleIsReadWithTheBuildsDataSplitterWhenTheCallNamesOnlyTheXslt() {
        // A call naming only the XSLT's uuid, with no splitter, had its sample read with a spec guessed from it, and
        // the Unknown gate had no records to show.
        final DocRef converter = world.inBuild("acme-v1", TextConverterDoc.TYPE, "ACME-Splitter");
        world.world.docs.put(converter.getUuid(), TextConverterDoc.builder().uuid(converter.getUuid())
                .name("ACME-Splitter").version("v0").converterType(TextConverterDoc.TextConverterType.DATA_SPLITTER)
                .data(SplitterXml.converter(SplitterSpec.fromMap(Map.of("kind", "key_value", "delimiter", " "))))
                .build());
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"data_splitter\","), Map.class);
        final String sample = """
                ts=2026-09-28T10:00:00.000Z host=ws01 user=alice
                ts=2026-09-28T10:01:00.000Z host=ws02 user=bob
                """;
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "N", "sample", sample));
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));

        final Map<String, Object> again = world.call(tool, Map.of("uuid", uuid, "sample", sample, "changes",
                Map.of("common", List.of(Map.of("path", "EventSource/Generator", "value", "acme2")))));

        assertThat(list(again.get("warnings")))
                .anyMatch(w -> String.valueOf(w).startsWith("sample: read with the build's Data Splitter "
                                                            + "'ACME-Splitter'"));
    }

    @Test
    void splittingTheDomainOffAUsersIdIsPutToTheUserBeforeSaving() {
        // SecretServer's Ids would otherwise keep their domain (domain.com\sam.lee), the warning to the agent
        // never acted on.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "ACME\\\\alice"}
                {"ts": "2026-09-28T10:01:00.000Z", "host": "ws02", "user": "bob"}
                """;
        final String warned = "sample: EventDetail/Authenticate/User/Id takes field 'user', whose values are "
                              + "domain-qualified";

        // Without forms the warning is the agent's, as before.
        final Map<String, Object> unasked = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "N0", "sample", sample));
        assertThat(unasked).containsKey("saved");
        assertThat(list(unasked.get("warnings"))).anyMatch(w -> String.valueOf(w).startsWith(warned));

        world.forms = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);
        final Map<String, Object> split = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "N", "sample", sample));
        // The fields shown first, over /mcp too, the question short.
        assertThat(world.shownFirst).singleElement().asString()
                .contains("| user | EventDetail/Authenticate/User/Id | ACME\\alice |");
        assertThat(world.asked).singleElement().asString()
                .isEqualTo("Split the domain off the users' Ids (e.g. ACME\\alice: Id alice, Domain ACME)? The "
                           + "fields are listed above.");
        assertThat(split).as(String.valueOf(split)).containsKey("saved");
        assertThat(list(split.get("changes_applied"))).containsExactly("the domain split off 'user', as the user "
                + "chose: EventDetail/Authenticate/User/Id: strip_domain, and EventDetail/Authenticate/User/Domain "
                + "from 'user' (domain)");
        assertThat(list(split.get("warnings"))).noneMatch(w -> String.valueOf(w).startsWith(warned));
        final String uuid = String.valueOf(map(split.get("saved")).get("uuid"));
        final String kept = JsonUtil.writeValueAsString(KeptMapping.readMapping(world.xslt(uuid).getDescription())
                .orElseThrow().payload(), false);
        assertThat(kept).contains("\"path\":\"EventDetail/Authenticate/User/Id\",\"field\":\"user\","
                                  + "\"transform\":\"strip_domain\"",
                "\"path\":\"EventDetail/Authenticate/User/Domain\",\"field\":\"user\",\"transform\":\"domain\"");

        // Asked once: the whole mapping sent again unsplit is split again, as the user chose, without asking.
        final Map<String, Object> again = world.call(tool, Map.of("mapping", mapping, "uuid", uuid, "sample",
                sample));
        assertThat(world.asked).hasSize(1);
        assertThat(list(again.get("changes_applied"))).hasSize(1);

        // Kept whole, as the user chose: nothing changed, no warning, and not asked again.
        world.answers.put("Split the domain off", DomainSplits.KEEP);
        final Map<String, Object> whole = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "N2", "sample", sample));
        assertThat(world.asked).hasSize(2);
        assertThat(whole).doesNotContainKey("changes_applied");
        assertThat(list(whole.get("warnings"))).noneMatch(w -> String.valueOf(w).startsWith(warned));
        final String wholeUuid = String.valueOf(map(whole.get("saved")).get("uuid"));
        assertThat(world.call(tool, Map.of("mapping", mapping, "uuid", wholeUuid, "sample", sample)))
                .doesNotContainKey("changes_applied");
        assertThat(world.asked).hasSize(2);
    }

    @Test
    void theUsersIdsThatCarryADomainAreShownInTheChatAboveTheirShortForm() {
        // Form wording short, the fields and their Ids shown in the chat before the form, never in it (not four fields
        // with their paths in a 360-character message).
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "ACME\\\\alice"}
                """;
        world.forms = true;
        world.showsTables = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);

        final Map<String, Object> split = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "N", "sample", sample));

        final String message = "Split the domain off the users' Ids (e.g. ACME\\alice: Id alice, Domain ACME)? The "
                               + "fields are listed above.";
        assertThat(split).as(String.valueOf(split)).containsKey("saved");
        assertThat(world.asked).singleElement().isEqualTo(message);
        assertThat(world.chat).containsSubsequence("table: ### Users' Ids that carry a domain", "form: " + message);
        assertThat(list(split.get("changes_applied"))).singleElement().asString()
                .startsWith("the domain split off 'user', as the user chose");
    }

    @Test
    void aClientOverMcpIsGivenTheUsersIdsToShowAndTheShortFormFollowsOnTheNextCall() {
        // The same, for a client over /mcp: the two-call needs_showing of the other tables shown before a form.
        tool.setBuildRecords(world.world::records);
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "ACME\\\\alice"}
                """;
        final Map<String, Object> args = Map.of("mapping", mapping, "build", "acme-v1", "name", "N", "sample",
                sample);
        world.forms = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);

        // Called once, as the client makes it: the needs_showing as it comes.
        final Map<String, Object> shown = world.callOnce(tool, args);

        assertThat(shown).as(String.valueOf(shown)).containsEntry("status", "needs_showing")
                .doesNotContainKey("saved");
        assertThat(String.valueOf(shown.get("table")))
                .contains("| user | EventDetail/Authenticate/User/Id | ACME\\alice |");
        assertThat(String.valueOf(shown.get("hint"))).contains("build_translation_xslt again with the same arguments");
        assertThat(world.asked).isEmpty();

        world.callId = "2";
        final Map<String, Object> saved = world.callOnce(tool, args);

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.asked).singleElement().asString()
                .startsWith("Split the domain off the users' Ids (e.g. ACME\\alice:");
    }

    @Test
    void aTableShownFirstOverMcpDoesNotRepeatALargeMappingOrSampleAndTheCallMadeAgainSaves() {
        // Its next repeating the call's arguments whole, a mapping and its sample came back as 397,000 characters.
        tool.setBuildRecords(world.world::records);
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final StringBuilder sample = new StringBuilder();
        for (int i = 0; i < 1_000; i++) {
            sample.append("{\"ts\": \"2026-09-28T10:00:00.000Z\", \"host\": \"ws").append(i)
                    .append("\", \"user\": \"ACME\\\\alice").append(i).append("\"}\n");
        }
        final Map<String, Object> args = Map.of("mapping", mapping, "build", "acme-v1", "name", "N", "sample",
                sample.toString());
        assertThat(LargeResults.length(args)).isGreaterThan(LargeResults.WHOLE_RESULT_CHARS);
        world.forms = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);

        final Map<String, Object> shown = world.callOnce(tool, args);

        assertThat(shown).as(String.valueOf(shown)).containsEntry("status", "needs_showing");
        assertThat(LargeResults.length(shown)).isLessThan(5_000);
        assertThat(String.valueOf(shown.get("hint"))).contains("build_translation_xslt again with the same arguments");
        final Map<String, Object> next = JsonValues.map(shown.get("next"));
        assertThat(next).containsEntry("tool", "build_translation_xslt")
                .containsEntry("arguments", Map.of("mapping", "<as in this call>", "build", "acme-v1", "name", "N",
                        "sample", "<as in this call>"))
                .containsEntry("then", "asks the user in a short form");

        world.callId = "2";
        final Map<String, Object> saved = world.callOnce(tool, args);

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.asked).singleElement().asString().startsWith("Split the domain off the users' Ids");
    }

    @Test
    void aRepeatedUsersIdIsSplitInAGroupAndSavedWithNoAgentWork() {
        // "Split" answered, the tool put a Domain beside a repeated recipient's Id; its own check refused the User
        // written once per value with two elements below it, and the agent rewrote the rule as a group by hand.
        final Map<String, Object> mapping = JsonUtil.readValue("""
                {"input": "json", "json_layout": "lines",
                 "common": [{"path": "EventTime/TimeCreated", "field": "ts"},
                            {"path": "EventSource/System/Name", "value": "Acme"},
                            {"path": "EventSource/System/Environment", "value": "Test"},
                            {"path": "EventSource/Generator", "value": "acme"},
                            {"path": "EventSource/Device/HostName", "field": "host"}],
                 "events": [{"name": "send_mail",
                             "fields": [{"path": "EventDetail/TypeId", "value": "Send"},
                                        {"path": "EventDetail/Send/Source/Device/HostName", "field": "host"},
                                        {"path": "EventDetail/Send/Destination/User/Id", "field": "recipients",
                                         "repeat": true}]}]}""", Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "mx01", "recipients": ["sam@acme.example", "jo@acme.ex"]}
                """;
        world.forms = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);

        final Map<String, Object> split = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "N", "sample", sample));

        // The fields shown first, over /mcp too, the question short.
        assertThat(world.shownFirst).singleElement().asString().contains("| recipients | "
                                                                         + "EventDetail/Send/Destination/User/Id | "
                                                                         + "sam@acme.example |");
        assertThat(world.asked).singleElement().asString().isEqualTo("Split the domain off the users' Ids (e.g. "
                + "sam@acme.example: Id sam, Domain acme.example)? The fields are listed above.");
        assertThat(split).as(String.valueOf(split)).containsKey("saved");
        assertThat(list(split.get("problems"))).isEmpty();
        assertThat(list(split.get("changes_applied"))).containsExactly("the domain split off 'recipients', as the "
                + "user chose: EventDetail/Send/Destination/User/Id: a for_each group over 'recipients' at "
                + "EventDetail/Send/Destination/User, each User with its Id (strip_domain) and Domain (domain), in "
                + "place of the repeat");
        final String uuid = String.valueOf(map(split.get("saved")).get("uuid"));
        assertThat(keptJson(uuid)).contains("\"path\":\"EventDetail/Send/Destination/User\","
                                            + "\"for_each\":{\"array\":\"recipients\"}");

        // Asked once: the whole mapping sent again with the repeat is split again, as the user chose.
        final Map<String, Object> again = world.call(tool, Map.of("mapping", mapping, "uuid", uuid, "sample",
                sample));
        assertThat(again).as(String.valueOf(again)).containsKey("saved");
        assertThat(world.asked).hasSize(1);
    }

    @Test
    void theUsersLatestWordOnTheDomainWinsOverTheAnswerKept() {
        // "Split" answered in the form, the user then said in the chat to keep the Ids whole; the agent's changes took
        // the split out, and the answer kept with the XSLT split them again on every save.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "ACME\\\\alice"}
                """;
        world.forms = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);
        final Map<String, Object> split = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "N", "sample", sample));
        final String uuid = String.valueOf(map(split.get("saved")).get("uuid"));
        assertThat(keptJson(uuid)).contains("strip_domain");

        // The changes undo the split (the Id whole, its Domain taken out): kept whole, and not split again.
        final Map<String, Object> undone = world.call(tool, Map.of("uuid", uuid, "sample", sample, "changes",
                Map.of("events", List.of(Map.of("name", "logon", "fields", List.of(
                        Map.of("path", "EventDetail/Authenticate/User/Id", "field", "user"),
                        Map.of("path", "EventDetail/Authenticate/User/Domain", "remove", true)))))));
        assertThat(undone).as(String.valueOf(undone)).containsKey("saved");
        assertThat(list(undone.get("changes_applied"))).noneMatch(line -> String.valueOf(line).contains(
                "the domain split off"));
        assertThat(keptJson(uuid)).doesNotContain("strip_domain", "User/Domain");
        assertThat(world.call(tool, Map.of("mapping", mapping, "uuid", uuid, "sample", sample)))
                .doesNotContainKey("changes_applied");
        assertThat(keptJson(uuid)).doesNotContain("strip_domain");
        assertThat(world.asked).hasSize(1);

        // domain_split as the user said it: Split again, then Keep, which takes the split out itself.
        world.call(tool, Map.of("uuid", uuid, "sample", sample, "domain_split", DomainSplits.SPLIT));
        assertThat(keptJson(uuid)).contains("strip_domain");
        final Map<String, Object> kept = world.call(tool, Map.of("uuid", uuid, "sample", sample, "domain_split",
                DomainSplits.KEEP));
        assertThat(list(kept.get("changes_applied"))).anyMatch(line -> String.valueOf(line).startsWith(
                "the users' Ids kept whole, as the user said"));
        assertThat(keptJson(uuid)).doesNotContain("strip_domain", "User/Domain");
        assertThat(world.asked).hasSize(1);
        assertThat(String.valueOf(world.call(tool, Map.of("uuid", uuid, "sample", sample, "domain_split", "maybe"))
                .get("error")))
                .contains("domain_split is 'Split' or 'Keep as is'");
    }

    private String keptJson(final String uuid) {
        return JsonUtil.writeValueAsString(KeptMapping.readMapping(world.xslt(uuid).getDescription())
                .orElseThrow().payload(), false);
    }

    @Test
    void aSystemNameOrEnvironmentLeftAsAPlaceholderIsAskedInTheEventSourceFormAndNeverSaved() {
        // The source's name would otherwise go in as the System/Name, and the user never be asked for either. Asked in
        // the draft's EventSource form, only those rows, and saved with the answers.
        world.forms = true;
        world.answers.put("Type another name", "Acme VPN");
        world.answers.put("Type another environment", "Prod");

        final Map<String, Object> result = world.call(tool, Map.of("mapping", placeholders(), "build", "acme-v1",
                "name", "S", "sample", LOGINS));

        assertThat(result).as(String.valueOf(result)).containsKey("saved");
        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("title=System/Name,", "title=Environment,")
                .doesNotContain("title=Generator", "title=Device/HostName");
        final String uuid = String.valueOf(map(result.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains("Acme VPN", "Prod").doesNotContain("TODO");
        // Kept with the build, as the draft keeps them: the next save isn't asked.
        assertThat(world.world.records().draftChoice("acme-v1", EventSourceForm.KEPT_KEY).orElseThrow())
                .asString().contains("System/Name=Acme VPN", "System/Environment=Prod");
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        assertThat(world.call(tool, Map.of("mapping", placeholders(), "uuid", uuid, "sample", LOGINS)))
                .containsKey("saved");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAnswerGivenAtTheSaveSettlesItForTheDraftToo() {
        // Loop guard (d): the draft and the save read and write the same answers, and a redraft reuses them.
        world.forms = true;
        world.answers.put("Type another name", "Acme VPN");
        world.answers.put("Type another environment", "Prod");
        assertThat(world.call(tool, Map.of("mapping", placeholders(), "build", "acme-v1", "name", "S", "sample",
                LOGINS))).containsKey("saved");
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.formsShown.clear();

        final Map<String, Object> draft = world.call(world.draftTool(), Map.of("samples", Map.of("vpn.csv", LOGINS),
                "build", "acme-v1"));

        assertThat(String.valueOf(world.formsShown)).doesNotContain("title=System/Name,",
                "title=Environment,");
        assertThat(JsonValues.maps(((Map<String, Object>) draft.get("mapping")).get("common"))).contains(
                Map.of("path", "EventSource/System/Name", "value", "Acme VPN"),
                Map.of("path", "EventSource/System/Environment", "value", "Prod"));
    }

    @Test
    void withoutFormsAPlaceholderIsRefusedNamingWhatToAskAndTheChatsAnswerSavesIt() {
        final Map<String, Object> refused = world.call(tool, Map.of("mapping", placeholders(), "build", "acme-v1",
                "name", "S", "sample", LOGINS));

        assertThat(String.valueOf(refused.get("error"))).contains("Nothing was saved", "System/Name",
                "System/Environment", EventSourceForm.CHOICES_ARG);
        assertThat(world.xslt("S")).isNull();

        // The user's answer in the chat (the save takes event_source_choices).
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", placeholders(), "build", "acme-v1",
                "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("System/Name", "Acme VPN",
                        "System/Environment", "Prod")));
        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.xslt(String.valueOf(map(saved.get("saved")).get("uuid"))).getData())
                .doesNotContain("TODO");
    }

    @Test
    void aRequiredElementNothingFillsIsAskedThoughNoPlaceholderIsWritten() {
        // Read from the schema: Generator and Device are required, whatever the draft wrote.
        world.forms = true;
        world.answers.put("Type another generator", "vpnd");
        world.answers.put("Type the value", "vpn01");
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.removeIf(entry -> String.valueOf(entry.get("path")).matches("EventSource/(Generator|Device/.*)"));
        mapping.put("common", common);
        assertThat(String.valueOf(mapping)).doesNotContain("Generator", "Device");

        final Map<String, Object> result = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1", "name",
                "S", "sample", LOGINS));

        assertThat(result).as(String.valueOf(result)).containsKey("saved");
        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("title=Generator,", "title=Device,").doesNotContain("title=System/Name");
        assertThat(world.xslt(String.valueOf(map(result.get("saved")).get("uuid"))).getData())
                .contains("vpnd", "vpn01");
    }

    @Test
    void aDeclinedFormIsRefusedPlainlyAndNotAskedAgainUntilTheUserSaysSomethingNew() {
        // Loop guard (a): the flow ends in a fixed number of calls.
        world.forms = true;
        final ChatTalk talk = new ChatTalk();
        world.chatPlace = talk;
        world.declined.add(EventSourceForms.FORM);

        final String first = String.valueOf(world.call(tool, Map.of("mapping", placeholders(), "build", "acme-v1",
                "name", "S", "sample", LOGINS)).get("error"));
        assertThat(first).contains("the user declined to give System/Name, System/Environment")
                .contains("ask them in the chat, as a reply, not with ask_user", "event_source_choices");
        assertThat(EventSourceForms.firsts(world)).hasSize(1);

        // The agent tries again: refused, the form not shown.
        talk.agentReplies();
        final String again = String.valueOf(world.call(tool, Map.of("mapping", placeholders(), "build", "acme-v1",
                "name", "S", "sample", LOGINS)).get("error"));
        assertThat(again).isEqualTo(first);
        assertThat(EventSourceForms.firsts(world)).hasSize(1);

        // The user says something new: asked again.
        talk.userAsks();
        world.declined.clear();
        world.answers.put("Type another name", "Acme VPN");
        world.answers.put("Type another environment", "Prod");
        assertThat(world.call(tool, Map.of("mapping", placeholders(), "build", "acme-v1", "name", "S", "sample",
                LOGINS))).containsKey("saved");
        assertThat(EventSourceForms.firsts(world)).hasSize(2);
    }

    @Test
    void aFormPutAsideByAChatMessageIsNotADeclineAndTheChatsAnswerSettlesIt() {
        // The user asks a question while the form waits: the form is put aside, the agent answers, then passes the
        // user's answer from the chat.
        world.forms = true;
        world.sentInstead.put(EventSourceForms.FORM, "What's a System Name?");

        final String putAside = String.valueOf(world.call(tool, Map.of("mapping", placeholders(), "build",
                "acme-v1", "name", "S", "sample", LOGINS)).get("error"));
        // Not declined: the forms left are shown on the next save.
        assertThat(putAside).contains("instead of answering", "still unanswered: System")
                .doesNotContain("declined");

        final Map<String, Object> saved = world.call(tool, Map.of("mapping", placeholders(), "build", "acme-v1",
                "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("System/Name", "Acme VPN",
                        "System/Environment", "Prod")));
        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
    }

    // The world's mapping with the draft's placeholders for the System/Name and Environment.
    private static Map<String, Object> placeholders() {
        return JsonUtil.readValue(TranslationWorld.MAPPING.replace("\"value\": \"Acme VPN\"",
                "\"value\": \"" + DraftMapping.SYSTEM_NAME_PLACEHOLDER + "\"").replace("\"value\": \"Dev\"",
                "\"value\": \"" + DraftMapping.ENVIRONMENT_PLACEHOLDER + "\""), Map.class);
    }

    @Test
    void loggingUnmappedFieldsTurnedOffInTheXsltStaysOff() {
        // The switch is in the XSLT, so it can be turned off in Stroom's editor, and a save
        // from the tools after keeps it off.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "alice"}
                """;
        final String on = "name=\"log_unmapped_fields\" as=\"xs:boolean\" select=\"true()\"";
        final String off = "name=\"log_unmapped_fields\" as=\"xs:boolean\" select=\"false()\"";
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "L", "sample", sample));
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains(on);

        world.editByHand(uuid, code -> code.replace(on, off));
        final Map<String, Object> again = world.call(tool, Map.of("mapping", mapping, "uuid", uuid,
                "sample", sample));

        assertThat(again).as(String.valueOf(again)).containsKey("saved");
        assertThat(list(again.get("changes_applied")))
                .contains("log_unmapped_fields kept false, as set in the saved XSLT");
        assertThat(world.xslt(uuid).getData()).contains(off);
        // Kept with the XSLT, so it is the mapping's from now on.
        final Map<String, Object> kept = KeptMapping.readMapping(world.xslt(uuid).getDescription())
                .orElseThrow().payload();
        assertThat(map(kept.get("mapping")).get("log_unmapped_fields")).isEqualTo(false);
    }

    @Test
    void answersGivenBeforeStillAnswerWhileTheSampleHasOtherProblems() {
        // The user was asked again about the same stand-ins on each round of fixing other problems, as the answers were
        // only looked up once the sample check passed.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "alice"}
                {"ts": "2026-09-28T10:01:00.000Z", "host": "-", "user": "bob"}
                {"ts": "2026-09-28T10:02:00.000Z", "host": "-", "user": "carol"}
                """;
        world.forms = true;
        world.answers.put("'-' in", PlaceholderChoices.KEEP);
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "R", "sample", sample));
        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.asked).hasSize(1);
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));

        // A time format no sample value fits: a problem, so not saved; the stand-in isn't asked about, nor warned of.
        final Map<String, Object> broken = JsonUtil.readValue(JsonUtil.writeValueAsString(mapping, false)
                .replace("\"field\":\"ts\"", "\"field\":\"ts\",\"time_format\":\"dd/MM/yyyy\""), Map.class);
        final Map<String, Object> failing = world.call(tool, Map.of("mapping", broken, "uuid", uuid,
                "sample", sample));

        assertThat(failing).as(String.valueOf(failing)).containsEntry("ok", false);
        assertThat(world.asked).hasSize(1);
        assertThat(list(failing.get("warnings"))).noneMatch(w -> String.valueOf(w).startsWith("sample: placeholder"));
    }

    @Test
    void standInsForNoneArePutToTheUserBeforeSaving() {
        // W3C logs' '-' for a missing address would otherwise go on into an Elasticsearch ip field.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "alice"}
                {"ts": "2026-09-28T10:01:00.000Z", "host": "ws02", "user": "-"}
                {"ts": "2026-09-28T10:02:00.000Z", "host": "ws03", "user": "-"}
                {"ts": "2026-09-28T10:03:00.000Z", "host": "ws04", "user": "N/A"}
                {"ts": "2026-09-28T10:04:00.000Z", "host": "ws05", "user": "N/A"}
                """;
        final String warned = "sample: placeholder '-' in user (2 values)";

        // Without forms the warning is the agent's.
        final Map<String, Object> unasked = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "P0", "sample", sample));
        assertThat(unasked).containsKey("saved");
        assertThat(list(unasked.get("warnings"))).anyMatch(w -> String.valueOf(w).startsWith(warned));

        world.forms = true;
        world.answers.put("'-' in", PlaceholderChoices.LEAVE_OUT);
        world.answers.put("'N/A' in", PlaceholderChoices.KEEP);
        final Map<String, Object> asked = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "P", "sample", sample));
        assertThat(world.asked).containsExactly(PlaceholderChoices.INTRO);
        assertThat(asked).as(String.valueOf(asked)).containsKey("saved");
        assertThat(list(asked.get("changes_applied")))
                .containsExactly("'-' left out where a field holds it (nil_values), as the user chose");
        assertThat(list(asked.get("warnings"))).noneMatch(w -> String.valueOf(w).startsWith("sample: placeholder"));
        final String uuid = String.valueOf(map(asked.get("saved")).get("uuid"));
        final Map<String, Object> kept = KeptMapping.readMapping(world.xslt(uuid).getDescription())
                .orElseThrow().payload();
        assertThat(map(kept.get("mapping")).get("nil_values")).isEqualTo(List.of("-"));
        assertThat(world.xslt(uuid).getData()).contains("[not(normalize-space(.) = ('-'))]");

        // Asked once: sent again, '-' is left out and 'N/A' kept, as the user chose, without asking.
        final Map<String, Object> again = world.call(tool, Map.of("mapping", mapping, "uuid", uuid, "sample",
                sample));
        assertThat(world.asked).hasSize(1);
        assertThat(list(again.get("changes_applied"))).hasSize(1);
        assertThat(list(again.get("warnings"))).noneMatch(w -> String.valueOf(w).startsWith("sample: placeholder"));
    }

    @Test
    void aStandInInTheOnlyDeviceFieldIsNotLeftOutWithoutTheSenderStandingIn() {
        // '-' in the host field, EventSource/Device's only source, was put to the user with "Leave out" recommended,
        // which would have left those events without the Device the schema requires.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "alice"}
                {"ts": "2026-09-28T10:01:00.000Z", "host": "-", "user": "bob"}
                {"ts": "2026-09-28T10:02:00.000Z", "host": "-", "user": "carol"}
                """;
        world.forms = true;
        world.answers.put("'-' in", PlaceholderChoices.DEVICE_FALLBACK);
        final Map<String, Object> saved = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "F", "sample", sample));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        // Keep first (recommended), and no plain "Leave out".
        final String form = String.valueOf(world.formsShown.getLast());
        assertThat(form).contains("description=The only source of EventSource/Device",
                        PlaceholderChoices.DEVICE_FALLBACK)
                .doesNotContain("[" + PlaceholderChoices.LEAVE_OUT + ",", PlaceholderChoices.LEAVE_OUT + "]");
        assertThat(form.indexOf(PlaceholderChoices.KEEP)).isLessThan(form.indexOf(
                PlaceholderChoices.DEVICE_FALLBACK));
        assertThat(list(saved.get("changes_applied")))
                .contains("'-' left out where a field holds it (nil_values), as the user chose")
                .anyMatch(change -> String.valueOf(change).startsWith("EventSource/Device written from the "
                                                                      + "sender's name or address"));
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        final Map<String, Object> kept = map(KeptMapping.readMapping(world.xslt(uuid).getDescription())
                .orElseThrow().payload().get("mapping"));
        assertThat(kept.get("nil_values")).isEqualTo(List.of("-"));
        assertThat(String.valueOf(kept.get("common"))).contains("meta_fallback=[RemoteHost, RemoteAddress]");
        assertThat(world.xslt(uuid).getData()).contains("stroom:meta('RemoteHost')");
    }

    @Test
    void aLaterFormTheClientCantShowNeitherFailsTheCallNorLosesAnEarlierChoice() {
        // The domain split answered, then the stand-ins' form couldn't be shown, so the call failed before saving, and
        // each call after asked about the domain again; the user could never get past it. Never a dead end: a form the
        // client can't show is left to the agent to ask in the chat, and the call goes on with the choice already made.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\","), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "ACME\\\\alice"}
                {"ts": "2026-09-28T10:01:00.000Z", "host": "-", "user": "bob"}
                {"ts": "2026-09-28T10:02:00.000Z", "host": "-", "user": "carol"}
                """;
        final Map<String, Object> arguments = Map.of("mapping", mapping, "build", "acme-v1", "name", "D",
                "sample", sample);
        world.forms = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);
        world.unshowable.add(PlaceholderChoices.INTRO);

        final Map<String, Object> saved = world.call(tool, arguments);

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved").doesNotContainKey("error");
        assertThat(world.asked).hasSize(2).last().isEqualTo(PlaceholderChoices.INTRO);
        assertThat(list(saved.get("changes_applied"))).anyMatch(change -> String.valueOf(change)
                .startsWith("the domain split off 'user', as the user chose"));
        // The stand-in left for the agent to ask about in the chat.
        assertThat(String.valueOf(saved.get("warnings"))).contains("placeholder '-' in host");
    }

    @Test
    void anIdWrittenFromTwoFieldsIsAskedAboutOnce() {
        // Authenticate/User/Id from By User in some rules and Target User in others, two forms in a row.
        final Map<String, Object> mapping = JsonUtil.readValue("""
                {"input": "json", "json_layout": "lines",
                 "common": [{"path": "EventTime/TimeCreated", "field": "ts"},
                            {"path": "EventSource/System/Name", "value": "Acme"},
                            {"path": "EventSource/System/Environment", "value": "Test"},
                            {"path": "EventSource/Generator", "value": "acme"},
                            {"path": "EventSource/Device/HostName", "field": "host"}],
                 "events": [{"name": "reset", "when": [{"field": "kind", "equals": "reset"}],
                             "fields": [{"path": "EventDetail/TypeId", "value": "Reset"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "ResetPassword"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "target"}]},
                            {"name": "logon",
                             "fields": [{"path": "EventDetail/TypeId", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                        {"path": "EventDetail/Authenticate/User/Id", "field": "user"}]}]}""",
                Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "kind": "logon", "user": "ACME\\\\alice"}
                {"ts": "2026-09-28T10:01:00.000Z", "host": "ws01", "kind": "reset", "target": "ACME\\\\bob"}
                """;
        world.forms = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);

        final Map<String, Object> split = world.call(tool, Map.of("mapping", mapping, "build", "acme-v1",
                "name", "N", "sample", sample));

        // One form for both fields, listed in the table shown first.
        assertThat(world.asked).singleElement().asString().startsWith("Split the domain off the users' Ids (e.g. ");
        assertThat(world.shownFirst).singleElement().asString()
                .contains("| target | EventDetail/Authenticate/User/Id |",
                        "| user | EventDetail/Authenticate/User/Id |");
        assertThat(split).as(String.valueOf(split)).containsKey("saved");
        assertThat(list(split.get("changes_applied"))).hasSize(2);
    }

    @Test
    void changesAreMergedOnceWhenAFormStopsTheCall() {
        // A form stops the call, which is made again with the answer; the changes merged into the mapping kept as sent
        // on the first run were merged again on the second ("changes.common removes 'EventDetail/Purpose', which the
        // mapping does not have"), and the answer was lost with the call.
        final Map<String, Object> mapping = JsonUtil.readValue(GOOD.replace("{\"input\": \"json\",",
                "{\"input\": \"json\", \"json_layout\": \"lines\",").replace(
                "{\"path\": \"EventSource/Device/HostName\", \"field\": \"host\"}",
                "{\"path\": \"EventSource/Device/HostName\", \"field\": \"host\"}, "
                + "{\"path\": \"EventSource/Client/HostName\", \"field\": \"host\"}"), Map.class);
        final String sample = """
                {"ts": "2026-09-28T10:00:00.000Z", "host": "ws01", "user": "ACME\\\\alice"}
                """;
        // Saved first, without forms: nothing asked.
        final String uuid = String.valueOf(map(world.call(tool, Map.of("mapping", mapping, "sample", sample,
                "build", "acme-v1", "name", "N")).get("saved")).get("uuid"));
        world.forms = true;
        world.waitsForUser = true;
        world.answers.put("Split the domain off", DomainSplits.SPLIT);
        final Map<String, Object> changes = Map.of("common", List.of(Map.of("path",
                "EventSource/Client/HostName", "remove", true)));

        // The first run stops at the form; the same call made again gets the answer.
        final Map<String, Object> args = Map.of("changes", changes, "sample", sample, "uuid", uuid);
        assertThatThrownBy(() -> world.call(tool, args)).isInstanceOf(AiChatRunManager.WaitingForUserException.class);
        final Map<String, Object> again = world.call(tool, args);

        assertThat(again).as(String.valueOf(again)).containsKey("saved");
        assertThat(list(again.get("changes_applied"))).anyMatch(line -> String.valueOf(line).contains(
                "EventSource/Client/HostName"));
    }

    @Test
    void aFieldAnInferredSplitterLacksIsAWarningNotARefusal() {
        // A hand-written syslog splitter names a field 'pwd'; the sample, read with the spec inferred from it, has
        // 'pid' instead, and the mapping was refused though the build's converter does write 'pwd'.
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Object> common = new ArrayList<>(list(mapping.get("common")));
        common.add(Map.of("path", "EventSource/Device/Name", "field", "hosts"));
        mapping.put("common", common);
        final String sample = "time,action,user,result,sid,host,port\n2026-09-28T10:00:00.000Z,login,alice,ok,s1,ws01,"
                              + "22\n2026-09-28T10:03:00.000Z,login,bob,fail,s2,ws03,22\n";

        final Map<String, Object> guessed = world.call(tool, Map.of("mapping", mapping, "sample", sample));
        assertThat(guessed.get("ok")).isEqualTo(true);
        assertThat((List<?>) guessed.get("warnings")).anySatisfy(w -> assertThat(String.valueOf(w))
                .contains("field 'hosts'").contains("inferred Data Splitter"));

        final Map<String, Object> given = world.call(tool, Map.of("mapping", mapping, "sample", sample,
                "splitter", Map.of("kind", "delimited", "header", true)));
        assertThat(given.get("ok")).isEqualTo(false);
        assertThat((List<?>) given.get("problems")).anySatisfy(p -> assertThat(String.valueOf(p))
                .contains("field 'hosts'"));
    }

    @Test
    void aMappingRefusedForItsShapeSaysWhatIsMissingAndShowsAWholeOne() {
        // Input left out, a rule without name, and an xpath run into its path's string
        // ('EventDetail/View/User/Id**,xpath:'), answered with "Field required" and "give exactly one of".
        final Map<String, Object> bad = Map.of("events", List.of(Map.of("name", "a"), Map.of("fields", List.of(
                Map.of("path", "EventDetail/View/User/Id**,xpath: \"User\"")))));

        final String text = String.valueOf(world.call(tool, Map.of("mapping", bad)).get("error"));

        assertThat(text).contains("input: Field required (What the XSLT reads: data_splitter")
                .contains("events[1].name: Field required (Short name for this kind of event, e.g. 'logon'.)")
                .contains("holds more than a path")
                .contains("{\"path\": \"EventDetail/View/User/Id\", \"xpath\": \"<the xpath>\"}")
                .contains(ToolJson.dumps(MappingProblems.MAPPING_EXAMPLE));
        // A value problem alone gets no example: the shape is right.
        final Map<String, Object> value = new LinkedHashMap<>(MappingProblems.MAPPING_EXAMPLE);
        value.put("common", List.of(Map.of("path", "EventSource/System/Name", "field", "a", "any_of",
                List.of("b"))));
        final String said = String.valueOf(world.call(tool, Map.of("mapping", value)).get("error"));
        assertThat(said).contains("given field and any_of").contains("any_of alone")
                .doesNotContain("A whole mapping looks like");
    }

    @Test
    void theExampleMappingGenerates() {
        assertThat(XsltGenerator.generate(TranslationMapping.parse(MappingProblems.MAPPING_EXAMPLE),
                TranslationWorld.SCHEMA, TranslationWorld.VERSION).problems()).isEmpty();
    }

    // --- What is wrong and where, before any slow work. ---

    @Test
    void textThatIsNotJsonSaysWhereAndHowBackslashesTravel() {
        final String message = String.valueOf(world.call(tool, Map.of("mapping",
                "{\"input\": \"json\", \"extract\": [{\"regex\": \"\\[\\[AppServer\"}]}")).get("error"));

        assertThat(message).contains("Invalid \\escape at character").contains("around `");
        assertThat(message.toLowerCase()).contains("only the json of your call doubles each backslash");
    }

    @Test
    void anInvalidMappingSaysWhereEachErrorIsWithTheValueGiven() {
        final Map<String, Object> bad = good();
        bad.put("rules", List.of());
        bad.put("events", List.of(Map.of("fields", List.of(Map.of("path", "EventDetail/TypeId", "value", "Logon"))),
                Map.of("name", "x", "fields", "all of them")));

        final String message = String.valueOf(world.call(tool, Map.of("mapping", bad, "stream_ids", List.of(5)))
                .get("error"));

        assertThat(message).contains("events[0].name: Field required")
                .contains("events[1].fields: Input should be a valid list (given \"all of them\")")
                .contains("keys that are not part of a mapping: ['rules']");
    }

    @Test
    void schemaProblemsComeBackBeforeTheSampleIsRead() {
        final Map<String, Object> mapping = good();
        final List<Object> common = new ArrayList<>(list(mapping.get("common")));
        common.add(Map.of("path", "EventSource/Nope", "value", "x"));
        mapping.put("common", common);

        final Map<String, Object> result = world.call(tool, Map.of("mapping", mapping, "stream_ids", List.of(5)));

        assertThat(result.get("ok")).isEqualTo(false);
        assertThat(result.get("sample_check")).isEqualTo("not run: fix the problems first");
        // Without each rule's summary, so the problems come back whole (not 20-70 KB results, read in parts).
        assertThat(result).containsKey("problems").doesNotContainKey("events");
        Mockito.verifyNoInteractions(world.sampleStreamTexts);
    }

    @Test
    void theSameSchemaProblemInManyRulesComesBackOnceNamingThem() {
        // 300 event types, one rule each, with EventSource/Device left out: every rule's "is required by the schema"
        // problem came back on its own line, 511 problems, a 48,000-character result (the client's limit is 40,000).
        // Problems are never outlined, so the same problem is said once, naming its rules, as the draft's are.
        final Map<String, Object> mapping = good();
        mapping.put("common", list(mapping.get("common")).stream()
                .filter(entry -> !"EventSource/Device/HostName".equals(map(entry).get("path")))
                .toList());
        final List<Object> events = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            final Map<String, Object> rule = new LinkedHashMap<>(map(list(mapping.get("events")).getFirst()));
            rule.put("name", "logon_" + i);
            events.add(rule);
        }
        mapping.put("events", events);

        final Map<String, Object> result = world.call(tool, Map.of("mapping", mapping, "stream_ids", List.of(5)));

        assertThat(result.get("ok")).isEqualTo(false);
        // (The rules have no conditions, which is a problem of its own, said once.)
        final List<String> device = list(result.get("problems")).stream()
                .map(String::valueOf)
                .filter(problem -> problem.contains("EventSource/Device"))
                .toList();
        assertThat(device).hasSize(1);
        assertThat(device.getFirst()).startsWith("[logon_0, logon_1, ")
                .contains("logon_299] Event/EventSource/Device is required by the schema; map it");
        assertThat(ToolJson.dumps(result).length()).isLessThan(LargeResults.WHOLE_RESULT_CHARS);
    }

    @Test
    void thePipelineIsSteppedOnlyWhenTheFieldMappingPreviewIsAskedFor() {
        jsonStream();
        final SteppedPipeline pipeline = Mockito.mock(SteppedPipeline.class);
        Mockito.when(pipeline.defaultOutputs()).thenReturn(List.of("translationFilter"));
        Mockito.when(world.stepping.load("p")).thenReturn(pipeline);
        Mockito.when(world.stepping.outputs(any(), any(), any(), anyString(), any(), anyInt()))
                .thenReturn(new PipelineStepping.Outputs(Map.of(), false));

        final Map<String, Object> result = world.call(tool, Map.of("mapping", good(), "stream_ids", List.of(5),
                "pipeline_uuid", "p"));
        assertThat(result.get("ok")).isEqualTo(true);
        assertThat(result).doesNotContainKey("field_mapping");
        assertThat((String) result.get("field_mapping_needs")).contains("write_documentation makes the section");
        Mockito.verify(world.stepping, Mockito.never()).outputs(any(), any(), any(), anyString(), any(), anyInt());

        world.call(tool, Map.of("mapping", good(), "stream_ids", List.of(5), "pipeline_uuid", "p", "field_mapping",
                true));
        // A preview: 50 records unless asked.
        Mockito.verify(world.stepping).outputs(any(), any(), any(), anyString(), any(), eq(50));
    }

    @Test
    void keysAMappingHasNoPlaceForAreReportedWhenItIsOtherwiseFine() {
        jsonStream();
        final Map<String, Object> mapping = good();
        mapping.put("extracts", List.of());

        final Map<String, Object> result = world.call(tool, Map.of("mapping", mapping, "stream_ids", List.of(5)));

        assertThat((List<?>) result.get("warnings")).anySatisfy(w -> assertThat(String.valueOf(w))
                .contains("mapping keys ignored, as a mapping has no such key: ['extracts']"));
    }

    // --- changes= on a first save, applied to the session's draft. ---

    @Test
    void aFirstSaveAppliesChangesToTheDraft() {
        // A Fortigate draft of 50 KB (60 extract entries, 10 rules with their data lists) had to be sent whole in the
        // first build_translation_xslt call; the agent couldn't write it out in one call, and stopped twice to ask.
        final Map<String, Object> draft = world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl",
                fortigate()), "source_name", "Fortigate", "build", "fg-v1"));
        assertThat((String) draft.get("hint")).contains("changes= only the rules and entries you change");

        final Map<String, Object> result = world.call(tool, Map.of("changes", Map.of("common", SYSTEM),
                "build", "fg-v1", "name", "FG-Events", "sample", fortigate(), EventSourceForm.CHOICES_ARG, CHOSEN));

        assertThat(result.get("changes_applied_to")).isEqualTo("the draft draft_translation_mapping made");
        final Map<String, Object> sent = sent("fg-v1/FG-Events");
        assertThat(systemName(sent)).isEqualTo("FortiOS");
        // The rest of the draft came with it: its key/value pairs and rules, not sent again.
        final Map<String, Object> drafted = map(draft.get("mapping"));
        assertThat((List<?>) drafted.get("pairs")).isNotEmpty();
        assertThat(drafted).doesNotContainKey("extract");
        assertThat(sent.get("pairs")).isEqualTo(drafted.get("pairs"));
        assertThat(names(sent)).isEqualTo(names(drafted));
    }

    @Test
    void whatWasSentOrSavedComesBeforeTheDraft() {
        final Map<String, Object> saved = JsonUtil.readValue("{\"common\": [{\"path\": \"EventSource/System/Name\", "
                                                             + "\"value\": \"Saved\"}], \"input\": \"json\", "
                                                             + "\"json_layout\": \"lines\", \"events\": [{\"name\": "
                                                             + "\"all\", \"fields\": [{\"path\": "
                                                             + "\"EventDetail/TypeId\", \"value\": \"x\"}]}]}",
                Map.class);
        keptXslt("fg-v1", "FG-Events", saved, "4.1.0");
        world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl", fortigate()), "build", "fg-v1"));

        // The build's XSLT of that name, saved (from another session, say): its mapping, not the draft.
        Map<String, Object> result = world.call(tool, Map.of("changes", Map.of("description", "kept"),
                "build", "fg-v1", "name", "FG-Events", "sample", fortigate(), EventSourceForm.CHOICES_ARG, CHOSEN));
        assertThat(result).doesNotContainKey("changes_applied_to");
        assertThat(systemName(sent("fg-v1/FG-Events"))).isEqualTo("Saved");
        // A new name: the draft.
        result = world.call(tool, Map.of("changes", Map.of("common", SYSTEM), "build", "fg-v1", "name",
                "FG-Events-V2", "sample", fortigate(), EventSourceForm.CHOICES_ARG, CHOSEN));
        assertThat(result).containsKey("changes_applied_to");
        assertThat(systemName(sent("fg-v1/FG-Events-V2"))).isEqualTo("FortiOS");
        // Sent since (the draft changed once): changes go to that, not the draft again.
        result = world.call(tool, Map.of("changes", Map.of("description", "again"), "build", "fg-v1", "name",
                "FG-Events-V2", "sample", fortigate(), EventSourceForm.CHOICES_ARG, CHOSEN));
        assertThat(result).doesNotContainKey("changes_applied_to");
        assertThat(systemName(sent("fg-v1/FG-Events-V2"))).isEqualTo("FortiOS");
    }

    @Test
    void aFailedBuildSaysWhatTheNextChangesStartFrom() {
        // After a failed build the agent couldn't tell which mapping changes= applied to.
        final Map<String, Object> broken = TranslationWorld.mapping();
        broken.put("common", List.of(Map.of("path", "EventSource/Nonsense", "value", "x")));

        final Map<String, Object> named = world.call(tool, Map.of("mapping", broken, "build", "acme-v1", "name", "N",
                "sample", SAMPLE, EventSourceForm.CHOICES_ARG, Map.of("System/Name", "Acme VPN",
                        "System/Environment", "Dev", "Generator", "vpnd", "Device/HostName", "field:host")));
        final Map<String, Object> unnamed = world.call(tool, Map.of("mapping", broken, "sample", SAMPLE));

        assertThat(named.get("ok")).isEqualTo(false);
        assertThat((String) named.get("next_changes_apply_to")).isEqualTo("this call's mapping (with any changes it "
                                                                          + "applied), kept for 'N' in build "
                                                                          + "acme-v1: the next changes= with the "
                                                                          + "same build and name start from it, not "
                                                                          + "from the draft or the saved XSLT.");
        assertThat((String) unnamed.get("next_changes_apply_to")).startsWith("nothing: without uuid");
        final String logins = SAMPLE.replace(",status,,,,", ",login,carol,ok,s3,");
        assertThat(world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "sample", logins)))
                .containsEntry("ok", true)
                .doesNotContainKey("next_changes_apply_to");
    }

    @Test
    void withNoDraftOrMappingTheRefusalSaysWhatToDo() {
        assertThat(world.call(tool, Map.of("changes", Map.of("common", SYSTEM), "build", "fg-v1", "name",
                "FG-Events", "sample", fortigate())).get("error")).asString()
                .contains("you have no draft for build fg-v1")
                .contains("draft_translation_mapping build=fg-v1")
                .contains("build_translation_xslt build=fg-v1 name=FG-Events changes=");
        assertThat(world.call(tool, Map.of("changes", Map.of("common", SYSTEM), "sample", fortigate()))
                .get("error")).asString()
                .contains("this session has no draft")
                .contains("draft_translation_mapping build=<build>");
    }

    @Test
    void changesWithoutBuildOrNameApplyToTheSessionsLatestDraft() {
        // Right after draft_translation_mapping build=, changes= with neither build nor name was refused, "changes
        // needs a mapping to apply to"; the draft, outlined for a client outside Stroom, can't be sent whole instead.
        world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl", fortigate()), "source_name", "Fortigate",
                "build", "fg-v1"));

        final Map<String, Object> result = world.call(tool, Map.of("changes", Map.of("common", SYSTEM),
                "sample", fortigate()));

        assertThat(result).as(String.valueOf(result)).doesNotContainKey("error");
        assertThat(result.get("changes_applied_to")).isEqualTo("the draft draft_translation_mapping made");
        if (!Boolean.TRUE.equals(result.get("ok"))) {
            assertThat((String) result.get("next_changes_apply_to")).contains("the session's draft");
        }
    }

    @Test
    void changesInANewSessionApplyToTheBuildsDraftFromAnEarlierOne() {
        // The client gave up on a call and started a new session; changes= right after the draft was refused, the draft
        // gone with the old session.
        world.world.guard().buildFolder("fg-v1");
        world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl", fortigate()), "source_name", "Fortigate",
                "build", "fg-v1"));
        world.newSession("mcp-session-2");

        final Map<String, Object> result = world.call(tool, Map.of("changes", Map.of("common", SYSTEM),
                "build", "fg-v1", "name", "FG-Events", "sample", fortigate(), EventSourceForm.CHOICES_ARG, CHOSEN));

        assertThat(result).as(String.valueOf(result)).doesNotContainKey("error");
        assertThat(result.get("changes_applied_to")).isEqualTo("the draft draft_translation_mapping made");
        assertThat((String) result.get("changes_applied_to_one"))
                .startsWith("drafted ")
                .endsWith(" in an earlier session of yours, the latest for build fg-v1");
        assertThat(systemName(sent("fg-v1/FG-Events"))).isEqualTo("FortiOS");
        // Sent in this session since: the next changes= say nothing of an earlier one.
        final Map<String, Object> next = world.call(tool, Map.of("changes", Map.of("description", "again"),
                "build", "fg-v1", "name", "FG-Events", "sample", fortigate()));
        assertThat(next).doesNotContainKey("changes_applied_to_one");
    }

    @Test
    void aCallGivingNeitherMappingNorChangesBuildsTheBuildsDraft() {
        // Right after draft_translation_mapping build=, a first save naming the build and the XSLT with no mapping
        // and no changes was refused "changes needs a mapping to apply to ... this session has no draft": the build's
        // draft wasn't looked for.
        world.world.guard().buildFolder("fg-v1");
        world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl", fortigate()), "source_name", "Fortigate",
                "build", "fg-v1", "system_name", "FortiOS", "environment", "Test"));

        final Map<String, Object> saved = world.call(tool, Map.of("build", "fg-v1", "name", "FG-Events", "sample",
                fortigate()));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(systemName(sent("fg-v1/FG-Events"))).isEqualTo("FortiOS");
    }

    @Test
    void aCallGivingNeitherMappingNorChangesWithNoDraftIsToldSoNotAboutChanges() {
        world.world.guard().buildFolder("fg-v1");

        assertThat(world.call(tool, Map.of("build", "fg-v1", "name", "FG-Events", "sample", fortigate()))
                .get("error")).asString()
                .startsWith("No mapping to build from: the call gives neither mapping nor changes")
                .contains("jq \".mapping\" it gives none", "you have no draft for build fg-v1",
                        "draft_translation_mapping build=fg-v1")
                .doesNotContain("changes needs");
    }

    @Test
    void aMappingKeptFromAnEarlierSessionDoesntOverrideANewerSaveOfTheXslt() {
        // From a review: A saves the XSLT on Monday; on Tuesday B (or a hand edit kept by rebuild_mapping) saves it
        // again; on Wednesday A's changes= applied to A's Monday mapping, kept in A's own workspace, and B's work
        // was lost.
        world.world.guard().buildFolder("fg-v1");
        world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl", fortigate()), "source_name", "Fortigate",
                "build", "fg-v1", "system_name", "FortiOS", "environment", "Test"));
        final Map<String, Object> saved = world.call(tool, Map.of("changes", Map.of("common", SYSTEM),
                "build", "fg-v1", "name", "FG-Events", "sample", fortigate()));
        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        final String uuid = String.valueOf(map(saved.get("saved")).get("uuid"));
        world.newSession("mcp-session-2");
        savedByAnother(uuid, "Bobs");

        // By uuid.
        Map<String, Object> result = world.call(tool, Map.of("changes", Map.of("description", "A's"),
                "uuid", uuid, "sample", fortigate()));
        assertThat(result).as(String.valueOf(result)).doesNotContainKey("error");
        assertThat(systemName(map(KeptMapping.readMapping(world.xslt(uuid).getDescription()).orElseThrow()
                .payload().get("mapping")))).isEqualTo("Bobs");
        assertThat((String) result.get("changes_applied_to_one")).startsWith("the mapping saved with the XSLT ");

        // By build and name.
        world.newSession("mcp-session-3");
        savedByAnother(uuid, "Carols");
        result = world.call(tool, Map.of("changes", Map.of("description", "A's again"),
                "build", "fg-v1", "name", "FG-Events", "sample", fortigate()));
        // Nor is a new XSLT of the name made beside it.
        assertThat(String.valueOf(result.get("error"))).as(String.valueOf(result)).contains("already in build");
        assertThat(systemName(map(KeptMapping.readMapping(world.xslt(uuid).getDescription()).orElseThrow()
                .payload().get("mapping")))).isEqualTo("Carols");
    }

    // The XSLT saved by someone else later, its mapping's System/Name changed.
    private void savedByAnother(final String uuid, final String systemName) {
        final XsltDoc xslt = world.xslt(uuid);
        final KeptMapping.Kept kept = KeptMapping.readMapping(xslt.getDescription()).orElseThrow();
        final Map<String, Object> payload = new LinkedHashMap<>(kept.payload());
        final Map<String, Object> mapping = new LinkedHashMap<>(map(payload.get("mapping")));
        final List<Object> common = new ArrayList<>(JsonValues.listOrEmpty(mapping.get("common")));
        common.removeIf(entry -> "EventSource/System/Name".equals(map(entry).get("path")));
        common.add(Map.of("path", "EventSource/System/Name", "value", systemName));
        mapping.put("common", common);
        payload.put("mapping", mapping);
        world.world.docs.put(uuid, xslt.copy()
                .description(KeptMapping.withMapping("Fortigate events", kept.kind(), payload))
                .updateUser("bob")
                .updateTimeMs(System.currentTimeMillis() + 60_000L)
                .build());
    }

    @Test
    void aDraftFromAnEarlierSessionIsntUsedOnceTheUserCantSeeTheBuild() {
        final String folder = world.world.guard().buildFolder("fg-v1").docRef().getUuid();
        world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl", fortigate()), "source_name", "Fortigate",
                "build", "fg-v1"));
        world.newSession("mcp-session-2");
        world.world.hidden.add(folder);

        assertThat(world.call(tool, Map.of("changes", Map.of("common", SYSTEM), "build", "fg-v1", "name",
                "FG-Events", "sample", fortigate())).get("error")).asString()
                .contains("changes needs a mapping to apply to");
    }

    @Test
    void aSessionWithNoUserWorkspaceDoesntGetAnotherSessionsDraft() {
        world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl", fortigate()), "source_name", "Fortigate",
                "build", "fg-v1"));
        world.newSession("mcp-session-2");
        world.userWorkspace = false;

        assertThat(world.call(tool, Map.of("changes", Map.of("common", SYSTEM), "build", "fg-v1", "name",
                "FG-Events", "sample", fortigate())).get("error")).asString()
                .contains("you have no draft for build fg-v1");
    }

    @Test
    void changesAfterAFailedBuildOfTheDraftApplyToThatBuildsMapping() {
        // changes= with build and name right after an ok:false build of the draft.
        world.call(world.draftTool(), Map.of("samples", Map.of("fw.jsonl", fortigate()), "source_name", "Fortigate",
                "build", "fg-v1"));
        final Map<String, Object> broken = world.call(tool, Map.of("changes", Map.of("common",
                List.of(Map.of("path", "EventSource/Nonsense", "value", "x"))), "build", "fg-v1", "name",
                "FG-Events", "sample", fortigate(), EventSourceForm.CHOICES_ARG, Map.of("System/Name", "FortiOS",
                        "System/Environment", "Test", "Generator", "FortiGate")));
        assertThat(broken.get("ok")).as(String.valueOf(broken)).isEqualTo(false);

        final Map<String, Object> fixed = world.call(tool, Map.of("changes", Map.of("common", SYSTEM),
                "build", "fg-v1", "name", "FG-Events", "sample", fortigate(), EventSourceForm.CHOICES_ARG, CHOSEN));

        assertThat(fixed).as(String.valueOf(fixed)).doesNotContainKey("error");
        assertThat(systemName(sent("fg-v1/FG-Events"))).isEqualTo("FortiOS");
    }

    // --- A fix sends only what changes. ---

    @Test
    @SuppressWarnings("unchecked")
    void aFixSendsOnlyTheEntryItChanges() {
        // Four failed builds, each resending the whole mapping at ~40 s of writing apiece. And a rule of ~140 entries
        // resent whole to change one, then edited by hand.
        final Map<String, Object> broken = TranslationWorld.mapping();
        final List<Object> events = new ArrayList<>(list(broken.get("events")));
        final Map<String, Object> logon = new LinkedHashMap<>((Map<String, Object>) events.getFirst());
        final List<Object> fields = new ArrayList<>(list(logon.get("fields")));
        fields.add(Map.of("path", "EventDetail/Nope", "value", "x"));
        logon.put("fields", fields);
        events.set(0, logon);
        broken.put("events", events);

        final Map<String, Object> failed = world.call(tool, Map.of("mapping", broken, "build", "acme-v1", "name",
                "ACME-Events"));
        assertThat(failed.get("ok")).isEqualTo(false);
        assertThat((String) failed.get("hint")).contains("changes=").contains("same build and name");

        final Map<String, Object> fixed = world.call(tool, Map.of("changes", Map.of("events", List.of(Map.of(
                        "name", "logon", "fields", List.of(Map.of("path", "EventDetail/Nope", "remove", true))))),
                "build", "acme-v1", "name", "ACME-Events", "include_xslt", false));
        assertThat(fixed.get("changes_applied")).isEqualTo(List.of("rule 'logon' entry 'EventDetail/Nope' removed"));
        assertThat(fixed.get("problems")).isEqualTo(List.of());
        assertThat(fixed.get("ok")).isEqualTo(true);
        final String uuid = String.valueOf(map(fixed.get("saved")).get("uuid"));
        assertThat(keptMapping(uuid).events().stream().map(rule -> rule.name()).toList())
                .containsExactly("logon", "other");
        // And the next fix starts from what was saved, under its uuid.
        assertThat(SentMappings.sent(world.context(), uuid)).isPresent();
    }

    @Test
    @SuppressWarnings("unchecked")
    void changesThatLeaveAMappingThatDoesntParseAreNotKeptAsTheNextBase() {
        // Changes leaving an entry with no source were refused, yet kept as the mapping later changes merged into, so
        // the next changes, written against the mapping before them, were refused too.
        final Map<String, Object> broken = TranslationWorld.mapping();
        final List<Object> events = new ArrayList<>(list(broken.get("events")));
        final Map<String, Object> logon = new LinkedHashMap<>((Map<String, Object>) events.getFirst());
        final List<Object> fields = new ArrayList<>(list(logon.get("fields")));
        fields.add(Map.of("path", "EventDetail/Nope", "value", "x"));
        logon.put("fields", fields);
        events.set(0, logon);
        broken.put("events", events);
        assertThat(world.call(tool, Map.of("mapping", broken, "build", "acme-v1", "name", "ACME-Events"))
                .get("ok")).isEqualTo(false);

        final Map<String, Object> refused = world.call(tool, Map.of("changes", Map.of("events", List.of(Map.of(
                        "name", "logon", "fields", List.of(Map.of("path", "EventDetail/Description"))))),
                "build", "acme-v1", "name", "ACME-Events"));
        assertThat(refused.get("error")).asString().contains("not a translation mapping",
                "Nothing from this call is kept");

        final Map<String, Object> fixed = world.call(tool, Map.of("changes", Map.of("events", List.of(Map.of(
                        "name", "logon", "fields", List.of(Map.of("path", "EventDetail/Nope", "remove", true))))),
                "build", "acme-v1", "name", "ACME-Events", "include_xslt", false));
        assertThat(fixed.get("problems")).isEqualTo(List.of());
        assertThat(fixed.get("ok")).isEqualTo(true);
    }

    @Test
    void changesToASavedXsltStartFromTheMappingKeptWithIt() {
        // Another node, or a new session: nothing remembered, so the mapping saved with the XSLT is changed.
        final String uuid = keptXslt("acme-v1", "ACME-Events", TranslationWorld.mapping(), null);

        final Map<String, Object> result = world.call(tool, Map.of("changes", Map.of("unmatched", "warn"),
                "uuid", uuid));

        assertThat(result.get("changes_applied")).isEqualTo(List.of("'unmatched' replaced"));
        assertThat(result).containsKey("saved");
        final TranslationMapping saved = keptMapping(uuid);
        assertThat(saved.unmatched()).isEqualTo("warn");
        assertThat(saved.events().stream().map(rule -> rule.name()).toList()).containsExactly("logon", "other");
    }

    @Test
    void aCallWithoutChangesKeepsTheChangesSentBeforeIt() {
        // Changes adding rules were refused (a field the sample lacked), then a call giving only source_types, no
        // changes, took the saved XSLT's mapping: the added rules were lost, the kinds they took counted "taken by no
        // rule", and every later save was refused.
        final String uuid = keptXslt("acme-v1", "ACME-Events", TranslationWorld.mapping(), null);
        final Map<String, Object> broken = Map.of("events", List.of(Map.of("name", "logon", "fields", List.of(
                Map.of("path", "EventDetail/Nope", "value", "x")))));
        assertThat(world.call(tool, Map.of("uuid", uuid, "changes", broken)).get("ok")).isEqualTo(false);

        final Map<String, Object> again = world.call(tool, Map.of("uuid", uuid));

        // The mapping in hand, the changes refused included: the same problem, nothing saved.
        assertThat(again.get("ok")).as("%s", again).isEqualTo(false);
        assertThat(String.valueOf(again.get("problems"))).contains("EventDetail/Nope");
        assertThat(again).doesNotContainKey("saved");
        assertThat(keptMapping(uuid).events().getFirst().fields()).noneMatch(entry -> entry.path().contains(
                "Nope"));
        // Fixed with changes= on it, then saved: what was saved is the next call's mapping.
        final Map<String, Object> fixed = world.call(tool, Map.of("uuid", uuid, "changes", Map.of("events",
                List.of(Map.of("name", "logon", "fields", List.of(Map.of("path", "EventDetail/Nope", "remove",
                        true))))), "change", "Nope removed"));
        assertThat(fixed).as("%s", fixed).containsKey("saved");
        // Once saved, the XSLT's own kept mapping is regenerated, as changed since (an earlier generator's, say).
        final Map<String, Object> since = TranslationWorld.mapping();
        since.put("unmatched", "warn");
        world.world.docs.put(uuid, world.xslt(uuid).copy().description(KeptMapping.withMapping(
                world.xslt(uuid).getDescription(), "translation", Map.of("mapping", since))).build());
        assertThat(world.call(tool, Map.of("uuid", uuid))).containsEntry("ok", true).containsKey("saved");
        assertThat(keptMapping(uuid).unmatched()).isEqualTo("warn");
    }

    @Test
    void aForkTranslationChangedByUuidInANewSessionStaysInTheFork() {
        // A change by uuid alone, in a session that remembered no schema choice, fell back to event-logging's document
        // of the version and moved the fork's translation into event-logging:3. The XML schema document kept with the
        // XSLT says which it was generated against.
        final XmlSchemaDoc fork = XmlSchemaDoc.builder().uuid("fork-1").name("Test fork")
                .systemId(FORK_SYSTEM_ID).namespaceURI(FORK_NS).schemaGroup("EVENTS")
                .data(TranslationWorld.resource("test-fork-events.xsd")).build();
        final EventSchema forkSchema = EventSchema.parse(fork.getData()).withSystemId(FORK_SYSTEM_ID);
        Mockito.when(world.heldSchemas.forks()).thenReturn(List.of(fork));
        Mockito.when(world.heldSchemas.eventSchema(fork)).thenReturn(forkSchema);
        Mockito.when(world.heldSchemas.eventSchema(TranslationWorld.VERSION, "fork-1")).thenReturn(forkSchema);
        final String uuid = keptXslt("acme-v1", "ACME-Events", TranslationWorld.mapping(), TranslationWorld.VERSION,
                "fork-1");

        final Map<String, Object> result = world.call(tool, Map.of("changes", Map.of("unmatched", "warn"),
                "uuid", uuid));

        assertThat(result).containsKey("saved");
        assertThat(world.xslt(uuid).getData()).contains("xmlns=\"" + FORK_NS + "\"")
                .contains(FORK_NS + " " + FORK_SYSTEM_ID)
                .doesNotContain("xmlns=\"event-logging:3\"");
        assertThat(KeptMapping.readMapping(world.xslt(uuid).getDescription()).orElseThrow().payload())
                .containsEntry(EventVersions.KEPT_SCHEMA_UUID, "fork-1");
    }

    @Test
    void changesNeedAMappingToChange() {
        assertThat(world.call(tool, Map.of("changes", Map.of("unmatched", "warn"), "build", "acme-v1", "name", "new"))
                .get("error")).asString().contains("there is none: you have no draft for build acme-v1",
                        "or give uuid= a saved XSLT, or the whole mapping");
        assertThat(world.call(tool, Map.of("mapping", TranslationWorld.mapping(), "changes", Map.of("unmatched",
                "warn"))).get("error")).asString().contains("not both");
        assertThat(world.call(tool, Map.of()).get("error")).asString().contains("Give mapping");
    }

    @Test
    void aSavedXsltIsRegeneratedFromItsKeptMappingWithoutSendingIt() {
        // Asked to restyle an XSLT, an agent wrote a mapping from memory (refused), then sent the 1,400-line kept
        // mapping back whole. uuid alone regenerates it, as the generator writes it now.
        final String uuid = keptXslt("acme-v1", "ACME-Events", TranslationWorld.mapping(), "3.5.2");

        final Map<String, Object> result = world.call(tool, Map.of("uuid", uuid));

        assertThat(result.get("ok")).isEqualTo(true);
        assertThat(result).containsKey("saved");
        // The version it was saved for, not the newest installed.
        Mockito.verify(world.heldSchemas, Mockito.atLeastOnce()).eventSchema("3.5.2");
        final XsltDoc xslt = world.xslt(uuid);
        assertThat(xslt.getDescription()).contains("Regenerated from its mapping");
        assertThat(keptMapping(uuid).events().stream().map(rule -> rule.name()).toList())
                .containsExactly("logon", "other");
        // The style is today's defaults: interpolated values, variables just in time.
        assertThat(xslt.getData()).contains("Value=\"{").doesNotContain("<xsl:attribute name=\"Value\"");
        // Without a uuid (or build and name) there is nothing to regenerate.
        assertThat(world.call(tool, Map.of()).get("error")).asString().contains("uuid= a saved XSLT alone");
    }

    // --- The parser setting a mapping needs, and a field inventory sent as the mapping. ---

    @Test
    void buildTranslationXsltTellsTheParserSetting() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        mapping.put("input", "json");
        mapping.put("json_layout", "lines");

        final Map<String, Object> result = world.call(tool, Map.of("mapping", mapping));

        assertThat(result.get("set_properties")).isEqualTo(List.of(Map.of("element", "jsonParser", "name",
                "addRootObject", "value", true)));
    }

    @Test
    void aFieldInventorySentAsTheMappingGetsTheDraftBack() {
        final List<Map<String, Object>> inventory = List.of(Map.of("field", "timestamp", "type", "timestamp"),
                Map.of("field", "device", "type", "string"), Map.of("field", "src_ip", "type", "ip"));

        final Map<String, Object> result = world.call(tool, Map.of("mapping", inventory, "sample", FW_JSON));

        assertThat(result.get("status")).isEqualTo("needs_mapping");
        assertThat(list(result.get("problems")).getFirst())
                .isEqualTo("mapping is a list of fields, not a translation mapping");
        assertThat(map(result.get("draft_mapping")).get("input")).isEqualTo("json");
        assertThat((String) result.get("hint")).contains("Edit draft_mapping");
        // The draft, sent back as the mapping, generates: every kind of this sample drafted with its action
        // element.
        // As it is, its system's name and environment are placeholders for the user's answer: refused for those
        // alone.
        final Map<String, Object> unnamed = world.call(tool, Map.of("mapping", result.get("draft_mapping"),
                "sample", FW_JSON));
        assertThat(list(unnamed.get("problems"))).singleElement().asString().contains("still a placeholder");
        final Map<String, Object> named = JsonUtil.readValue(JsonUtil.writeValueAsString(result.get("draft_mapping"),
                false).replace(DraftMapping.SYSTEM_NAME_PLACEHOLDER, "FortiOS")
                .replace(DraftMapping.ENVIRONMENT_PLACEHOLDER, "Test")
                .replace(DraftMapping.GENERATOR_PLACEHOLDER, "FortiGate"), Map.class);
        final Map<String, Object> again = world.call(tool, Map.of("mapping", named, "sample", FW_JSON));
        assertThat(again.get("ok")).as(String.valueOf(again.get("problems"))).isEqualTo(true);
    }

    // A mapping whose save is confirmed: logons, status lines kept as Unknown, the rest.
    // The build's source notes: the status lines confirmed by the user as logoffs.
    private void confirmedStatusAsLogoff() {
        confirmedNotes(confirmedType("Authenticate-Logoff", "status check", "A user logged off", "status", "Logoff"));
    }

    // The build's source notes holding a catalogue of the event types, confirmed with its catch-all.
    private void confirmedNotes(final Map<String, Object> type) {
        final Map<String, Object> block = new LinkedHashMap<>();
        block.put("source", "Acme");
        block.put("fields", List.of());
        block.put("event_types", List.of(type));
        block.put("catch_all", Map.of("status", "confirmed"));
        // One notes document, its catalogue replaced when confirmed again.
        if (notesUuid == null) {
            notesUuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        }
        world.world.docs.put(notesUuid, DocumentationDoc.builder().uuid(notesUuid).name("Acme - Source notes")
                .version("v0")
                .data("# Acme source notes\n\n" + SourceNotes.block(GroupCatalogues.stored(block)) + "\n")
                .build());
    }

    private static Map<String, Object> confirmedType(final String typeId,
                                                     final String title,
                                                     final String description,
                                                     final String action,
                                                     final String confirmedAction) {
        final Map<String, Object> type = new LinkedHashMap<>();
        type.put("type_id", typeId);
        type.put("title", title);
        type.put("description", description);
        type.put("event_detail", "Authenticate");
        type.put("action", confirmedAction);
        type.put("recognised_by", List.of(Map.of("when", List.of(Map.of("field", "action", "equals", action)))));
        type.put("basis", "user_confirmed");
        type.put("confidence", "high");
        type.put("status", "confirmed");
        return type;
    }

    private static Map<String, Object> keptAsUnknown() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Object> events = list(mapping.get("events"));
        mapping.put("events", List.of(events.get(0), JsonUtil.readValue("{\"name\": \"status\", \"when\": "
                                                                        + "[{\"field\": \"action\", \"equals\": "
                                                                        + "\"status\"}], \"allow_unknown\": "
                                                                        + "\"status lines carry no activity\", "
                                                                        + "\"fields\": [{\"path\": "
                                                                        + "\"EventDetail/TypeId\", \"value\": "
                                                                        + "\"status\"}, {\"path\": "
                                                                        + "\"EventDetail/Unknown/Data\", "
                                                                        + "\"data_name\": \"action\", \"field\": "
                                                                        + "\"action\"}]}", Map.class),
                events.get(1)));
        return mapping;
    }

    // A Fortigate key=value body in JSON lines.
    private static String fortigate() {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            final Map<String, Object> pairs = new LinkedHashMap<>();
            pairs.put("logid", String.format("\"%010d\"", i));
            pairs.put("type", i % 3 != 0
                    ? "\"traffic\""
                    : "\"event\"");
            pairs.put("action", "\"accept\"");
            pairs.put("srcip", "10.0.0." + (i % 250));
            pairs.put("dstip", "8.8.8.8");
            pairs.put("user", "\"u" + i + "\"");
            pairs.put("msg", "\"message " + i + "\"");
            if (i % 7 == 0) {
                pairs.remove("user");
            }
            final List<String> body = new ArrayList<>();
            pairs.forEach((key, value) -> body.add(key + "=" + value));
            final Map<String, Object> record = new LinkedHashMap<>();
            record.put("time", "2026-10-01T10:00:00.000Z");
            record.put("host", "fw1");
            record.put("body", String.join(" ", body));
            lines.add(ToolJson.dumps(record));
        }
        return String.join("\n", lines);
    }

    private void jsonStream() {
        Mockito.when(world.sampleStreamTexts.read(any())).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 5", "{\"ts\": \"2026-10-01T00:00:00.000Z\"}\n"), List.of()));
    }

    // An XSLT the tools saved in the build with its mapping kept.
    private String keptXslt(final String build,
                            final String name,
                            final Map<String, Object> mapping,
                            final String version) {
        return keptXslt(build, name, mapping, version, null);
    }

    private String keptXslt(final String build,
                            final String name,
                            final Map<String, Object> mapping,
                            final String version,
                            final String schemaUuid) {
        final DocRef ref = world.inBuild(build, XsltDoc.TYPE, name);
        final Map<String, Object> payload = new LinkedHashMap<>();
        if (version != null) {
            payload.put("schema_version", version);
        }
        if (schemaUuid != null) {
            payload.put(EventVersions.KEPT_SCHEMA_UUID, schemaUuid);
        }
        payload.put("mapping", mapping);
        world.world.docs.put(ref.getUuid(), world.xslt(ref.getUuid()).copy()
                .description(KeptMapping.withMapping("Acme events", "translation", payload)).build());
        return ref.getUuid();
    }

    private TranslationMapping keptMapping(final String uuid) {
        return TranslationMapping.parse(KeptMapping.readMapping(world.xslt(uuid).getDescription()).orElseThrow()
                .payload().get("mapping"));
    }

    private Map<String, Object> sent(final String target) {
        return SentMappings.sent(world.context(), target).orElseThrow();
    }

    private static Object systemName(final Map<String, Object> mapping) {
        return list(mapping.get("common")).stream()
                .map(TestBuildTranslationXsltTool::map)
                .filter(entry -> "EventSource/System/Name".equals(entry.get("path")))
                .map(entry -> entry.get("value"))
                .findFirst()
                .orElse(null);
    }

    private static List<Object> names(final Map<String, Object> mapping) {
        return list(mapping.get("events")).stream().map(rule -> map(rule).get("name")).toList();
    }

    private static Map<String, Object> good() {
        return JsonUtil.readValue(GOOD, Map.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(final Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(final Object value) {
        return (List<Object>) value;
    }

    // A feed translated now by FG-V1.2, whose XSLT looks up GEOIP and loads its reference data.
    private static Map<String, Object> currentTranslation() {
        final Map<String, Object> current = new LinkedHashMap<>();
        current.put("pipeline", Map.of("name", "FG-V1.2", "uuid", "v12"));
        current.put("xslt", List.of(Map.of("name", "FG-Events-V1.2", "uuid", "x12")));
        current.put("reference_data", List.of("GEO-IP via Reference Loader on translationFilter"));
        current.put("lookup_maps", List.of("GEOIP"));
        return current;
    }
}
