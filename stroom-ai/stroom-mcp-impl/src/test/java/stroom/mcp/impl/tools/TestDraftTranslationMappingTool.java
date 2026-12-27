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
import stroom.ai.impl.tools.ModelSideCalls;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.documents.KeptMapping;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.draft.RuleFill;
import stroom.ai.impl.tools.draft.SavedNotInRedraft;
import stroom.ai.impl.tools.generation.MappingChanges;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.ai.impl.tools.processing.AcceptedErrors;
import stroom.ai.impl.tools.sample.SourceTypeRows;
import stroom.ai.impl.tools.sample.SourceTypeScope;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.ai.impl.tools.sample.ToolJson;
import stroom.docref.DocRef;
import stroom.documentation.shared.DocumentationDoc;
import stroom.pipeline.shared.XsltDoc;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/// draft_translation_mapping, the tool (the draft itself is [stroom.ai.impl.tools.draft.DraftMapping]'s, tested with
/// it).
class TestDraftTranslationMappingTool {

    private static final String CSV = "time,user,action\n2026-10-01T10:00:00Z,alice,login\n"
                                       + "2026-10-01T10:05:00Z,bob,logout\n";
    // A firewall's sample.
    private static final String FIREWALL = """
            timestamp,device,event_type,severity,src_ip,src_port,dst_ip,dst_port,protocol,action,rule_id,bytes_sent,\
            bytes_received,username,message
            2026-10-01T09:00:12+10:00,FW1,TRAFFIC,INFO,192.0.2.10,54321,198.51.100.20,443,TCP,ALLOW,1001,1520,8450,,ok
            2026-10-01T09:01:05+10:00,FW1,TRAFFIC,WARNING,203.0.113.45,49822,192.0.2.25,22,TCP,DENY,2003,0,0,,blocked
            2026-10-01T09:10:00+10:00,FW1,ADMIN,INFO,192.0.2.5,50000,192.0.2.1,443,HTTPS,LOGIN_SUCCESS,0,0,0,admin,in
            2026-10-01T09:20:00+10:00,FW1,SYSTEM,WARNING,,,,,N/A,HIGH_CPU,0,0,0,,CPU over 85 percent
            """;

    // Records whose message is text of key=value pairs.
    private static final String KEY_VALUES = """
            {"time": "2026-10-01T10:00:00Z", "msg": "user=alice action=login src=192.0.2.10"}
            {"time": "2026-10-01T10:05:00Z", "msg": "user=bob action=logout src=192.0.2.11"}
            {"time": "2026-10-01T10:06:00Z", "msg": "user=carol action=login src=192.0.2.12"}
            """;

    // The start of the question on values longer than the JSON parser keeps.
    private static final String LONG_VALUES_QUESTION = "Some values are longer than Stroom's JSON parser keeps";

    // Audit records (synthetic) whose `event` object wraps each workload's own fields.
    private static final String WRAPPED_AUDIT = """
            {"CreationTime":"2026-12-07T01:00:00Z","Id":"a1","Operation":"MailItemsAccessed","Workload":"Exchange",\
            "UserId":"ann@example.com","event":{"MailboxOwnerUPN":"ann@example.com","LogonType":"0",\
            "Item":{"Attachments":"report.pdf","Subject":"Hello"},"ClientInfoString":"Client=OWA"}}
            {"CreationTime":"2026-12-07T01:05:00Z","Id":"a2","Operation":"FileAccessed","Workload":"SharePoint",\
            "UserId":"bob@example.com","event":{"SiteUrl":"https://example.com/sites/a","SourceFileName":"a.docx",\
            "ItemType":"File","ListId":"l1"}}
            {"CreationTime":"2026-12-07T01:06:00Z","Id":"a3","Operation":"MailItemsAccessed","Workload":"Exchange",\
            "UserId":"cat@example.com","event":{"MailboxOwnerUPN":"cat@example.com","LogonType":"1",\
            "Item":{"Attachments":"","Subject":"Re"},"ClientInfoString":"Client=REST"}}
            """;

    // Audit records whose 'event' wraps 'properties', which holds most of its fields: a chain of two.
    private static final String CHAINED_AUDIT = """
            {"Time":"2026-12-07T01:00:00Z","Op":"Read","event":{"Workload":"Exchange","Site":"A",\
            "properties":{"ApplicationId":"app1","User":{"Id":"u1"},"Client":"OWA","Result":"Ok","Agent":"x"}}}
            {"Time":"2026-12-07T01:00:01Z","Op":"Write","event":{"Workload":"SharePoint","Site":"B",\
            "properties":{"ApplicationId":"app2","User":{"Id":"u2"},"Client":"Web","Result":"Ok","Agent":"y"}}}
            """;
    // The wrapper form's message's start, and the table shown before it.
    private static final String WRAPPER_MESSAGE = "The field 'event' contains";
    // A group's System/Name option naming each source type, and the form asking each one's name.
    private static final String EACH_SOURCE_TYPE = "A name for each source type";
    private static final String NAMES_EACH_FORM = "EventSource System/Name for each source type";
    private static final String WRAPPER_TABLE = """
            Data element names for the fields inside 'event':

            If 'event' only wraps the source's own fields, its fields' Data elements are named without 'event'. \
            These names also become the index's field names, so they are hard to change once the feed is promoted.

            | Field | Name without 'event' | Follows original |
            |---|---|---|
            | event.Item.Attachments | ItemAttachments | eventItemAttachments |
            | event.MailboxOwnerUPN | MailboxOwnerUPN | eventMailboxOwnerUPN |""";

    private final TranslationWorld world = new TranslationWorld();
    private final DraftTranslationMappingTool tool = world.draftTool();

    @Test
    void testFirstSentenceKeepsAProblemWhoseRuleListIsLong() {
        // Otherwise eight rules' names fill the cut, and the problem itself is lost.
        final String problem = "[view_mail_items_accessed, send_message, create_inbox_rule, move_to_deleted_items, "
                               + "send_teams_message, update_team_member_added, view_meeting_participant_detail, "
                               + "uncatalogued] Event/EventSource/Device is required by the schema; map it. "
                               + "A second sentence.";

        final String shown = DraftTranslationMappingTool.firstSentence(problem);

        assertThat(shown).isEqualTo("[view_mail_items_accessed, send_message, create_inbox_rule and 5 more] "
                                    + "Event/EventSource/Device is required by the schema; map it.");
    }

    @Test
    void testFirstSentenceKeepsAShortRuleListWhole() {
        assertThat(DraftTranslationMappingTool.firstSentence("[a, b, c, d] X is required. More."))
                .isEqualTo("[a, b, c, d] X is required.");
        assertThat(DraftTranslationMappingTool.firstSentence("[a] X is required"))
                .isEqualTo("[a] X is required");
        assertThat(DraftTranslationMappingTool.firstSentence("No rule list here. More."))
                .isEqualTo("No rule list here.");
    }

    @Test
    void testFirstSentenceNeverCutsTheProblemsOwnText() {
        final String body = "Event/EventDetail/Thing is required by the schema " + "and more words ".repeat(30);

        assertThat(DraftTranslationMappingTool.firstSentence("[a, b] " + body)).isEqualTo("[a, b] " + body);
    }

    @Test
    void theDataPlacementNoteHoldsKeepingAsDataAsGoodAsPlacing() {
        // The agent accounts for each Data field, placed or kept with why, neither better.
        assertThat(DraftTranslationMappingTool.DATA_PLACEMENT_NOTE)
                .contains("the element that means it", "keep it as Data, saying why", "either is an answer")
                .doesNotContain("only for those", "a home");
    }

    @Test
    void toolsReadTheSampleFromItsStreamsInsteadOfItsText() {
        // The text goes through the model once, to upload_sample; the tools after it take stream_ids.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7)));

        assertThat(((Map<?, ?>) draft.get("mapping")).get("input")).isEqualTo("data_splitter");
        Mockito.verify(world.sampleStreamTexts).read(List.of(7L));
    }

    @Test
    void theDraftSaysEachRulesFillOfItsPositionalColumns() {
        // Otherwise, for a positional feed, the draft gives no per-rule fill or example values, so a rule's empty
        // columns are found only after processing.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", "2026-10-01T10:00:00Z|alice|login|T1\n2026-10-01T10:05:00Z|bob|logout|\n"
                                   + "2026-10-01T10:06:00Z|carol|login|\n"), List.of()));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7)));

        final List<String> fill = JsonValues.strings(draft.get(RuleFill.KEY));
        assertThat(fill).isNotEmpty();
        assertThat(String.join("\n", fill)).contains("<- col2 ", "e.g. 'alice'").containsPattern(
                "<- col4 1/\\d e\\.g\\. 'T1'");
    }

    @Test
    void theNoHostAskIsTheEventSourceValuesDeviceRow() {
        // A host put in Device/Name: no note of its own, the Device row of the EventSource values (here, without forms,
        // the note saying what to ask).
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7)));

        final List<String> notes = JsonValues.strings(draft.get("notes"));
        assertThat(notes).noneSatisfy(note -> assertThat(note).startsWith(DraftMapping.NO_HOST_NOTE));
        assertThat(notes).filteredOn(note -> note.startsWith("EventSource values for the user to settle"))
                .singleElement().asString()
                .contains("Device: nothing in the records or headers", "its host's name goes to "
                                                                                + "Device/HostName",
                        "stroom:meta('RemoteAddress'), the sender's address, only as a last resort",
                        EventSourceForm.CHOICES_ARG);
    }

    @Test
    void aDraftCallsTheTemplateOfAnImportStandingInstructionsRequire() {
        // Not only the calls sibling pipelines make are drafted, or a required import's template goes uncalled until
        // the save warns of it.
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));
        final DocRef device = world.inBuild("shared", XsltDoc.TYPE, "Event-Source-Meta");
        world.world.docs.put(device.getUuid(), world.xslt(device.getUuid()).copy().data(
                "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" xmlns=\"event-logging:3\" "
                + "version=\"3.0\"><xsl:template name=\"event-source-meta\"><Device><Name>x</Name></Device>"
                + "</xsl:template></xsl:stylesheet>").build());
        Mockito.when(world.docFinder.findByName(Mockito.eq(XsltDoc.TYPE),
                Mockito.eq("Event-Source-Meta"), Mockito.anyBoolean())).thenReturn(List.of(device));
        Mockito.when(world.agentInstructions.importsRequired(Mockito.any(), Mockito.anyString(), Mockito.any(),
                Mockito.any())).thenAnswer(inv -> "translation".equals(inv.getArgument(1))
                ? List.of(new RequiredImport("Event-Source-Meta", "System"))
                : List.of());

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7)));

        assertThat(JsonValues.maps(((Map<?, ?>) draft.get("mapping")).get("shared"))).containsExactly(Map.of(
                "href", "Event-Source-Meta", "template", "event-source-meta", "at", "EventSource/Device"));
        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note).startsWith(
                "EventSource/Device: the AGENTS doc in System requires 'Event-Source-Meta', whose template "
                + "event-source-meta writes it, so this mapping calls it too (shared)"));
    }

    @Test
    void aBuildStartedFromACopyOfAnExistingPipelineIsNeverDraftedAnew() {
        // Otherwise, drafted after the copy was read back, its mapping is replaced and the records it didn't cover
        // written as Unknown events.
        world.world.records().rememberStartFrom("vpn", Map.of("choice", ExistingTranslations.EXISTING, "pipeline",
                Map.of("name", "VPN-Events", "uuid", "p")));

        final Map<String, Object> refused = world.call(tool, Map.of("build", "vpn", "stream_ids", List.of(7)));

        assertThat(String.valueOf(refused.get("error"))).contains("starts from 'VPN-Events'", "rebuild_mapping",
                "build_translation_xslt", "Nothing drafted");
        Mockito.verifyNoInteractions(world.sampleStreamTexts);
    }

    @Test
    void aBuildWhoseCopysXsltCouldntBeReadBackIsDraftedAnew() {
        // rebuild_mapping refusing lifts the gate, the translation drafted anew.
        world.world.records().rememberStartFrom("vpn", Map.of("choice", ExistingTranslations.EXISTING, "pipeline",
                Map.of("name", "VPN-Events", "uuid", "p")));
        world.world.records().rememberReadBackFailed("vpn", Map.of("xslt", Map.of("uuid", "x", "name",
                "VPN-V1.1-Events"), "why", "nothing in it reads as a mapping"));
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));

        final Map<String, Object> draft = world.call(tool, Map.of("build", "vpn", "stream_ids", List.of(7)));

        assertThat(draft).containsKey("mapping").doesNotContainKey("error");
        // With long values: drafted as before, the choice recorded with the draft.
        longValues(21L, 25_000);
        final Map<String, Object> withLongValues = world.call(tool, Map.of("build", "vpn", "stream_ids", List.of(21),
                "long_values", "cut"));
        assertThat(withLongValues).containsKey("mapping").doesNotContainKey("error").doesNotContainKey("drafted");
        assertThat(world.world.records().longValues("vpn")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "cut"));
        // Described in place, it is still never drafted: the failed read-back is a copy's alone.
        world.world.records().rememberStartFrom("vpn", Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline",
                Map.of("name", "VPN-Events", "uuid", "p")));
        assertThat(String.valueOf(world.call(tool, Map.of("build", "vpn", "stream_ids", List.of(7))).get("error")))
                .contains("describes 'VPN-Events' in place");
    }

    @Test
    void aBuildDescribingAPipelineInPlaceIsNeverDrafted() {
        world.world.records().rememberStartFrom("vpn", Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline",
                Map.of("name", "VPN-Events", "uuid", "p")));

        final Map<String, Object> refused = world.call(tool, Map.of("build", "vpn", "stream_ids", List.of(7)));

        assertThat(String.valueOf(refused.get("error"))).contains("describes 'VPN-Events' in place",
                "catalogue_event_types build=vpn", "Nothing drafted");
    }

    @Test
    void aBuildDescribingInPlaceAnXsltThatCouldntBeReadBackIsStillNeverDraftedAndSaysWhy() {
        world.world.records().rememberStartFrom("vpn", Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline",
                Map.of("name", "VPN-Events", "uuid", "p"), InPlaceInduction.IN_PLACE, Map.of(
                        InPlaceInduction.MAPPING_NOT_READ, "nothing in it reads as a mapping")));

        final Map<String, Object> refused = world.call(tool, Map.of("build", "vpn", "stream_ids", List.of(7)));

        assertThat(String.valueOf(refused.get("error"))).contains("describes 'VPN-Events' in place",
                "couldn't be read back into a mapping (nothing in it reads as a mapping)", "a new version",
                "catalogue_event_types build=vpn", "Nothing drafted").doesNotContain("its mapping is read from");
    }

    @Test
    void aBuildStartedFromACopyRecordsTheLongValuesChoiceWithoutDrafting() {
        // Otherwise stepping's review of the JSON parser's cut says to record the user's choice with
        // draft_translation_mapping long_values=, which refuses every call for a build started from a copy, so no step
        // can be clean.
        world.world.records().rememberStartFrom("vpn", Map.of("choice", ExistingTranslations.EXISTING, "pipeline",
                Map.of("name", "VPN-Events", "uuid", "p")));
        longValues(21L, 25_000);

        final Map<String, Object> recorded = world.call(tool, Map.of("build", "vpn", "long_values", "cut",
                "stream_ids", List.of(21), "source_name", "Azure", "system_name", "Azure AD", "environment", "Prod",
                "user_changed", false));

        assertThat(recorded).as("%s", recorded).doesNotContainKey("error").doesNotContainKey("mapping")
                .containsEntry("not_used", List.of("source_name", "system_name", "environment"));
        assertThat(String.valueOf(recorded.get("drafted"))).contains("Nothing", "starts from 'VPN-Events'",
                "source_name, system_name, environment were not used", "step_sample", "benign");
        assertThat(recorded.get("long_values")).asString().contains("choice=cut");
        assertThat(world.world.records().longValues("vpn")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "cut").containsEntry("longest", 25_000)
                .containsEntry("fields", List.of("body")).containsEntry("how", "given"));
        // Stepping's triage then takes the parser's Warning as the user accepted it, for the build's pipelines.
        assertThat(LongValues.accepted(world.world.records(), "vpn")).hasValueSatisfying(entry -> {
            assertThat(AcceptedErrors.match(List.of(entry), "jsonParser",
                    "String value truncated to length 10000, original length: 31234")).isNotNull();
            assertThat(entry.reason()).contains("the user chose to cut", "long_values=cut");
        });

        // The choice alone, with no sample: recorded the same, nothing read.
        world.world.records().rememberStartFrom("vpn-2", Map.of("choice", ExistingTranslations.EXISTING,
                "pipeline", Map.of("name", "VPN-Events", "uuid", "p")));
        Mockito.clearInvocations(world.sampleStreamTexts);
        final Map<String, Object> alone = world.call(tool, Map.of("build", "vpn-2", "long_values", "cut"));
        assertThat(alone).as("%s", alone).doesNotContainKey("error").doesNotContainKey("not_used");
        assertThat(world.world.records().longValues("vpn-2")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "cut"));
        Mockito.verifyNoInteractions(world.sampleStreamTexts);
    }

    @Test
    void aBuildDescribingAPipelineInPlaceRecordsTheLongValuesChoiceWithoutDrafting() {
        world.world.records().rememberStartFrom("vpn", Map.of("choice", InPlaceInduction.IN_PLACE, "pipeline",
                Map.of("name", "VPN-Events", "uuid", "p")));
        longValues(21L, 25_000);

        // Kept whole: the sample measured, so the parser's limit is recorded past its longest value.
        final Map<String, Object> whole = world.call(tool, Map.of("build", "vpn", "long_values", "whole",
                "stream_ids", List.of(21)));

        assertThat(whole).as("%s", whole).doesNotContainKey("error").doesNotContainKey("mapping");
        assertThat(String.valueOf(whole.get("drafted"))).contains("describes 'VPN-Events' in place",
                "update_pipeline");
        assertThat(world.world.records().longValues("vpn")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "whole").containsEntry("limit", 50_000).containsEntry("longest", 25_000));
        assertThat(LongValues.cutLength(world.world.records(), "vpn")).isEqualTo(50_000);
        assertThat(LongValues.accepted(world.world.records(), "vpn")).isEmpty();

        // Another choice than the user's is still refused, unless they changed their mind.
        assertThat(world.call(tool, Map.of("build", "vpn", "long_values", "cut")))
                .extractingByKey("error").asString().contains("user_changed");
    }

    @Test
    void longValuesKeptWholeWithNoSampleToMeasureSayHowToSetTheLimit() {
        world.world.records().rememberStartFrom("vpn", Map.of("choice", ExistingTranslations.EXISTING, "pipeline",
                Map.of("name", "VPN-Events", "uuid", "p")));

        final Map<String, Object> whole = world.call(tool, Map.of("build", "vpn", "long_values", "whole"));

        assertThat(whole).as("%s", whole).doesNotContainKey("error");
        assertThat(JsonValues.strings(whole.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains("No value longer than the JSON parser keeps was measured", "stream_ids"));
        assertThat(world.world.records().longValues("vpn")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "whole").doesNotContainKey("limit"));
    }

    @Test
    void aBuildWhoseUserChoseToDraftIsDrafted() {
        // The third start choice: a new translation drafted from the sample, as for a new source.
        world.world.records().rememberStartFrom("vpn", Map.of("choice", ExistingTranslations.DRAFT));
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CSV), List.of()));

        final Map<String, Object> draft = world.call(tool, Map.of("build", "vpn", "stream_ids", List.of(7)));

        assertThat(draft).containsKey("mapping").doesNotContainKey("error");
        // The plan's next step, as every write tool's result has it (otherwise a chat stops after the draft's long
        // values form, with no cue to build the XSLT).
        assertThat(draft).containsKey("next").containsEntry("done", false);
    }

    // The one-line shapes stream text reaches the draft in: each holds literal \n escapes of its own, which a model's
    // text taken as escaped twice would have turned into line breaks.

    @Test
    void aStreamsCompactJsonArrayPartHoldingEscapedNewlinesIsDraftedAsItIs() {
        final Map<String, Object> draft = draftOfStream("[{\"action\":\"login\",\"msg\":\"a\\nb\\nc\"},"
                                                        + "{\"action\":\"logout\",\"msg\":\"x\\ty\\nz\"}]", null);

        assertThat(draft).as("%s", draft).containsEntry("format", "json array").containsEntry("records", 2)
                .containsEntry("kinds", List.of("login", "logout"));
    }

    @Test
    void aStreamsOneLineJsonRecordHoldingAnEscapedStackTraceIsDraftedAsItIs() {
        final Map<String, Object> draft = draftOfStream("{\"action\":\"login\",\"event\":\"{\\\"stack\\\":"
                                                        + "\\\"app.a\\\\n\\\\tat b\\\\n\\\\tat c\\\"}\"}", null);

        assertThat(draft).as("%s", draft).containsEntry("format", "json lines").containsEntry("records", 1)
                .containsEntry("kinds", List.of("login"));
    }

    @Test
    void aStreamsOneLineKeyValuePartHoldingAWindowsPathIsOneRecord() {
        final Map<String, Object> draft = draftOfStream("action=login path=C:\\new\\temp\\notes user=bob", null);

        assertThat(draft).as("%s", draft).containsEntry("format", "key=value").containsEntry("records", 1)
                .containsEntry("kinds", List.of("login"));
    }

    @Test
    void aStreamsOneLineCsvPartHoldingAWindowsPathIsOneRecord() {
        final Map<String, Object> draft = draftOfStream("2026-10-01T10:00:00Z,alice,login,C:\\new\\temp\\notes",
                Map.of("kind", "delimited", "delimiter", ",", "header", List.of("time", "user", "action",
                        "path")));

        assertThat(draft).as("%s", draft).containsEntry("records", 1).containsEntry("kinds", List.of("login"));
    }

    @Test
    void aStreamsOneLineXmlPartHoldingAWindowsPathIsOneRecord() {
        final Map<String, Object> draft = draftOfStream("<Events><Event><action>login</action><path>C:\\new\\temp"
                                                        + "\\notes</path></Event></Events>", null);

        assertThat(draft).as("%s", draft).containsEntry("format", "xml").containsEntry("records", 1)
                .containsEntry("kinds", List.of("login"));
    }

    // The draft of stream 7 holding one part of the text given, read with the splitter given (or none).
    private Map<String, Object> draftOfStream(final String text, final Map<String, Object> splitter) {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", text), List.of()));
        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("stream_ids", List.of(7));
        if (splitter != null) {
            arguments.put("splitter", splitter);
        }
        return world.call(tool, arguments);
    }

    // Whether an object only wraps the source's own fields is the user's to say, in the draft's form: a table of its
    // keys named both ways is shown in the chat first, the draft stopping there, and the next call asks the form. The
    // answer is kept with the build, so a redraft doesn't ask again, not even one with user_changed.
    @Test
    void theTableIsShownFirstThenTheFormAsksAndTheBuildKeepsTheAnswer() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", WRAPPED_AUDIT), List.of()));
        world.world.folder("System/" + BuildWorld.WORKSPACE + "/audit");
        world.forms = true;
        world.answers.put(WRAPPER_MESSAGE, WrapperChoice.yes("event"));

        final Map<String, Object> shown = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit"));

        assertThat(shown).containsEntry("status", "needs_showing").doesNotContainKey("mapping");
        assertThat(String.valueOf(shown.get("table"))).isEqualTo(WRAPPER_TABLE);
        assertThat(String.valueOf(shown.get("hint")))
                .startsWith("Show the table to the user in your reply, as it is, whole")
                .contains("call draft_translation_mapping again with the same arguments: a short form asks the user "
                          + "whether 'event' only wraps the source's own fields. The draft stops here");
        assertThat(world.asked).noneMatch(question -> question.startsWith(WRAPPER_MESSAGE));

        final Map<String, Object> marked = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit"));

        assertThat(marked).doesNotContainKey("error").doesNotContainEntry("status", "needs_showing");
        assertThat(world.asked).filteredOn(question -> question.startsWith(WRAPPER_MESSAGE)).singleElement()
                .isEqualTo("The field 'event' contains 9 of the records' 14 fields. The names each answer gives are "
                           + "shown above.");
        // The answer's heading is a short prompt, not the message cut off.
        final Map<?, ?> choice = wrapperChoice();
        assertThat(choice.get("title")).isEqualTo("Does the field 'event' only wrap the source's own fields?");
        assertThat(String.valueOf(choice.get("title"))).doesNotEndWith("…");
        assertThat(JsonValues.strings(choice.get("enum"))).containsExactly("Yes, name them without 'event'",
                "No, keep 'event' in their names");
        assertThat(JsonValues.strings(((Map<?, ?>) marked.get("mapping")).get("wrapper_fields")))
                .containsExactly("event");
        assertThat(String.valueOf(marked.get("mapping"))).contains("data_name=ItemAttachments")
                .doesNotContain("eventItemAttachments");

        world.asked.clear();

        world.labelled.clear();

        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit"));
        assertThat(again).doesNotContainEntry("status", "needs_showing");
        assertThat(world.asked).noneMatch(question -> question.startsWith(WRAPPER_MESSAGE));
        assertThat(String.valueOf(again.get("mapping"))).contains("wrapper_fields=[event]",
                "data_name=ItemAttachments");

        // A redraft with user_changed for the System Name must not ask the wrapper form again. The answer stands:
        // user_changed is for system_name, environment and long_values.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> renamed = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit",
                "system_name", "Acme", "user_changed", true));
        assertThat(renamed).doesNotContainEntry("status", "needs_showing");
        assertThat(world.asked).noneMatch(question -> question.startsWith(WRAPPER_MESSAGE));
        assertThat(String.valueOf(renamed.get("mapping"))).contains("wrapper_fields=[event]",
                "data_name=ItemAttachments");
    }

    // A call starting more than 90 s after the table was shown shows it again, saying why, before the form; no fallback
    // (as catalogue_event_types' sets are).
    @Test
    void aLateCallShowsTheTableAgainSayingWhy() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", WRAPPED_AUDIT), List.of()));
        world.world.folder("System/" + BuildWorld.WORKSPACE + "/audit");
        world.forms = true;
        world.answers.put(WRAPPER_MESSAGE, WrapperChoice.yes("event"));
        assertThat(world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit")))
                .containsEntry("status", "needs_showing");
        final Map<String, Object> mark = new LinkedHashMap<>(JsonValues.mapOrEmpty(
                world.world.records().draftChoice("audit", WrapperChoice.SHOWN).orElseThrow()));
        mark.put("at", System.currentTimeMillis() - 250_000);
        world.world.records().rememberDraftChoice("audit", WrapperChoice.SHOWN, mark);

        final Map<String, Object> late = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit"));

        assertThat(late).containsEntry("status", "needs_showing").containsEntry("table", WRAPPER_TABLE);
        assertThat(String.valueOf(late.get("hint"))).startsWith("Shown again: 4 min 10 s passed since it was shown, "
                                                                 + "more than 90 s; show it and call "
                                                                 + "draft_translation_mapping again with the same "
                                                                 + "arguments straight after, in the same turn. ");
        assertThat(world.asked).noneMatch(question -> question.startsWith(WRAPPER_MESSAGE));

        // Shown again just now: the form follows.
        final Map<String, Object> marked = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit"));
        assertThat(world.asked).filteredOn(question -> question.startsWith(WRAPPER_MESSAGE)).hasSize(1);
        assertThat(String.valueOf(marked.get("mapping"))).contains("wrapper_fields=[event]");
    }

    // In Stroom AI's chat the table is shown in the chat right above the form, in the same call (otherwise an agent
    // given a table to show ends its turn before its form), and not shown again when the chat makes the call again with
    // the answer.
    @Test
    void inStroomsChatTheTableIsShownAboveItsFormInTheSameCall() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", WRAPPED_AUDIT), List.of()));
        world.world.folder("System/" + BuildWorld.WORKSPACE + "/audit");
        world.forms = true;
        world.sessionKind = ToolSession.Kind.CHAT;
        world.sessionId = "42";
        world.showsTables = true;
        world.waitsForUser = true;
        world.answers.put(WRAPPER_MESSAGE, WrapperChoice.no("event"));

        Map<String, Object> kept = null;
        for (int call = 0; call < 10 && kept == null; call++) {
            try {
                kept = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit"));
            } catch (final AiChatRunManager.WaitingForUserException e) {
                // The chat makes the call again once the user has answered.
            }
        }

        assertThat(kept).isNotNull().doesNotContainEntry("status", "needs_showing");
        final int table = world.chat.indexOf("table: ### Wrapper field");
        assertThat(table).as("the table in %s", world.chat).isNotNegative();
        assertThat(world.chat.get(table + 1)).startsWith("form: " + WRAPPER_MESSAGE);
        assertThat(world.chat).filteredOn(said -> said.startsWith("table: ")).hasSize(1);
        assertThat(world.asked).filteredOn(question -> question.startsWith(WRAPPER_MESSAGE)).hasSize(2);
        assertThat(String.valueOf(kept.get("mapping"))).doesNotContain("wrapper_fields")
                .contains("eventItemAttachments");
    }

    // A chain of wrappers is one proposal, one table (a column per choice) and one form, its choices from the whole
    // chain down to neither; the answer is kept with the build.
    @Test
    void aChainOfWrappersIsOneTableAndOneForm() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CHAINED_AUDIT), List.of()));
        world.world.folder("System/" + BuildWorld.WORKSPACE + "/audit");
        world.forms = true;
        world.answers.put(WRAPPER_MESSAGE, "'event' only");

        final Map<String, Object> shown = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit"));

        assertThat(shown).containsEntry("status", "needs_showing").containsEntry("table", """
                Data element names for the fields inside 'event':

                'properties' inside 'event' contains 5. Fields inside a wrapper you choose are named without it. \
                These names also become the index's field names, so they are hard to change once the feed is \
                promoted.

                | Field | Name without 'event' and 'properties' | Name without 'event' | Follows original |
                |---|---|---|---|
                | event.properties.User.Id | UserId | propertiesUserId | eventPropertiesUserId |
                | event.properties.ApplicationId | ApplicationId | propertiesApplicationId | \
                eventPropertiesApplicationId |
                | event.Workload | Workload | Workload | eventWorkload |""");
        assertThat(String.valueOf(shown.get("hint"))).contains("a short form asks the user which of 'event', "
                                                               + "'properties' only wrap the source's own fields");

        final Map<String, Object> drafted = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit"));

        assertThat(world.asked).filteredOn(question -> question.startsWith(WRAPPER_MESSAGE)).singleElement()
                .isEqualTo("The field 'event' contains 7 of the records' 9 fields, some inside 'properties'. The "
                           + "names each answer gives are shown above.");
        final Map<?, ?> choice = wrapperChoice();
        assertThat(choice.get("title")).isEqualTo("Which of these only wrap the source's own fields?");
        assertThat(JsonValues.strings(choice.get("enum"))).containsExactly("'event' and 'properties'",
                "'event' only", "Neither");
        assertThat(JsonValues.strings(((Map<?, ?>) drafted.get("mapping")).get("wrapper_fields")))
                .containsExactly("event");
        assertThat(String.valueOf(drafted.get("mapping"))).contains("data_name=propertiesAgent",
                "data_name=propertiesApplicationId");
        assertThat(WrapperChoice.kept(world.world.records(), "audit"))
                .containsExactly(Map.entry("event", true), Map.entry("event.properties", false));

        // Asked once per build: a redraft keeps the answer.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(7), "build", "audit",
                "user_changed", true, "system_name", "Acme"));
        assertThat(again).doesNotContainEntry("status", "needs_showing");
        assertThat(world.asked).noneMatch(question -> question.startsWith(WRAPPER_MESSAGE));
        assertThat(String.valueOf(again.get("mapping"))).contains("data_name=propertiesAgent");
    }

    // With no form to ask in, the note names the whole chain, the choices, and how to send the chosen ones.
    @Test
    void withNoFormsTheNoteNamesTheWholeChain() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", CHAINED_AUDIT), List.of()));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7)));

        assertThat(JsonValues.strings(draft.get("notes"))).contains("A chain of objects, each inside the one before, "
                + "holds most of the records' 9 fields: 'event' 7, 'event.properties' 5. Ask the user which of them "
                + "only wrap the source's own fields: 'event' and 'properties', 'event' only, Neither (one inside "
                + "wraps only inside those around it). Send the ones they choose, outermost first, as wrapper_fields "
                + "in changes= (all: ['event', 'event.properties']; none: send nothing), and their keys' Data are "
                + "named from below the innermost chosen: event.properties.User.Id as UserId ('event' and "
                + "'properties') or propertiesUserId ('event' only) rather than eventPropertiesUserId; "
                + "event.properties.ApplicationId as ApplicationId ('event' and 'properties') or "
                + "propertiesApplicationId ('event' only) rather than eventPropertiesApplicationId; event.Workload "
                + "as Workload ('event' and 'properties') or Workload ('event' only) rather than eventWorkload.");
    }

    // The wrapper form's choice field, as the user was shown it.
    private Map<?, ?> wrapperChoice() {
        final int wrapperForm = world.asked.stream().map(question -> question.startsWith(WRAPPER_MESSAGE))
                .toList().indexOf(true);
        return (Map<?, ?>) ((Map<?, ?>) world.formsShown.get(wrapperForm).get("properties")).get("choice");
    }

    // With no form to ask in, the draft's note tells the agent to ask, and to send wrapper_fields with changes=.
    @Test
    void withNoFormsTheDraftsNoteSaysToAskTheUser() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", WRAPPED_AUDIT), List.of()));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7)));

        assertThat(String.valueOf(draft.get("mapping"))).doesNotContain("wrapper_fields");
        assertThat(JsonValues.strings(draft.get("notes"))).anyMatch(note -> note.startsWith("'event' holds ")
                && note.contains("Ask the user if it only wraps the source's own fields; if so, send "
                                 + "wrapper_fields: ['event'] in changes="));
        assertThat(tool.definition().toString()).doesNotContain("wrapper_fields");
    }

    @Test
    void neitherSamplesNorStreamsIsRefused() {
        assertThat(world.call(tool, Map.of("source_name", "Acme")))
                .containsEntry("error", "Give the samples' text, or stream_ids of the uploaded sample streams");
    }

    @Test
    void theUserChoosesHowMuchOfEachStackTraceIsKept() {
        // Asked, the whole trace by default.
        final String traced = "2026-10-11 22:14:01.000 INFO [w1] Request 1 served\n"
                              + "user=bob action=logout session=s1\n"
                              + "2026-10-11 22:14:03.123 ERROR [w3] Request 3 failed\n"
                              + "java.lang.IllegalStateException: request 3 rejected\n"
                              + "\tat com.example.Service.handle(Service.java:10)\n"
                              + "\tat com.example.Main.main(Main.java:3)\n"
                              + "user=carol action=logout session=s2\n"
                              + "2026-10-11 22:14:04.456 INFO [w4] Request 4 served\n";

        // No forms: kept whole, the agent told to ask.
        final Map<String, Object> whole = world.call(tool, Map.of("samples", Map.of("app.log", traced)));
        assertThat(String.valueOf(whole.get("notes"))).contains("kept whole as Data 'continuation'",
                "continuation_lines=");
        assertThat(String.valueOf(whole.get("mapping"))).doesNotContain("position() le");

        // In a form: the user's choice.
        world.forms = true;
        world.answers.put(DraftTranslationMappingTool.TRACE_QUESTION, "Its first 20 lines");
        // Its key=value lines have no time: left for the agent to map here.
        world.answers.put(TimeSources.TIME_QUESTION, "Leave it: I'll say which field");
        world.answers.put(TimeSources.ZONE_QUESTION, "UTC");
        final Map<String, Object> cut = world.call(tool, Map.of("samples", Map.of("app.log", traced)));
        assertThat(world.asked).contains(DraftTranslationMappingTool.TRACE_QUESTION);
        assertThat(String.valueOf(cut.get("mapping"))).contains("[position() le 20]");
        assertThat(String.valueOf(cut.get("notes"))).contains("cut to its first 20 line(s)");

        // Given, nothing is asked.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> given = world.call(tool, Map.of("samples", Map.of("app.log", traced),
                DraftTranslationMappingTool.CONTINUATION_LINES_ARG, 1));
        assertThat(world.asked).doesNotContain(DraftTranslationMappingTool.TRACE_QUESTION);
        assertThat(String.valueOf(given.get("mapping"))).contains("[position() le 1]");

        // No stack traces, no question.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.call(tool, Map.of("samples", Map.of("acme.csv", CSV)));
        assertThat(world.asked).doesNotContain(DraftTranslationMappingTool.TRACE_QUESTION);
    }

    @Test
    void theUserSaysWhereATimeComesFromWhenRecordsHaveNone() {
        // key=value lines with no time: the stream's received or created time is offered, never assumed.
        final String timeless = "user=bob action=logout session=s1\nuser=carol action=login session=s2\n"
                                + "user=dave action=logout session=s3\n";

        final Map<String, Object> asked = world.call(tool, Map.of("samples", Map.of("app.log", timeless)));
        assertThat(String.valueOf(asked.get("notes"))).contains("write no EventTime/TimeCreated", "time_source=");
        assertThat(String.valueOf(asked.get("mapping"))).doesNotContain("ReceivedTime");

        world.forms = true;
        world.answers.put(TimeSources.TIME_QUESTION, "When Stroom received the stream (an approximation)");
        final Map<String, Object> chosen = world.call(tool, Map.of("samples", Map.of("app.log", timeless)));
        // Every rule's, so once, in common.
        assertThat(String.valueOf(((Map<?, ?>) chosen.get("mapping")).get("common")))
                .contains("{path=EventTime/TimeCreated, meta=ReceivedTime}");
        assertThat(String.valueOf(chosen.get("notes"))).contains("an approximation");

        world.asked.clear();

        world.labelled.clear();

        world.askedFor.clear();
        final Map<String, Object> given = world.call(tool, Map.of("samples", Map.of("app.log", timeless),
                TimeSources.TIME_SOURCE_ARG, "created"));
        assertThat(world.asked).doesNotContain(TimeSources.TIME_QUESTION);
        assertThat(String.valueOf(given.get("mapping"))).contains("meta=CreatedTime");
        assertThat(world.call(tool, Map.of("samples", Map.of("app.log", timeless), TimeSources.TIME_SOURCE_ARG,
                "now"))).containsEntry("error", "time_source is one of received, created, none");
    }

    @Test
    void theUserSaysWhereADateComesFromWhenTimesHaveNoneAndNoHeaderGivesIt() {
        // Lines holding a time of day only; the stream's file name holds the date.
        final String dateless = "23:59:30.000 INFO [w1] request 1 done\n00:00:10.000 WARN [w2] request 2 slow\n"
                                + "00:01:00.000 INFO [w1] request 3 done\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(9L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", dateless), List.of()));
        Mockito.when(world.sampleStreamTexts.receiptHeaders(9L)).thenReturn(Map.of("RemoteFile",
                "app-2026-10-11.log"));

        final Map<String, Object> asked = world.call(tool, Map.of("stream_ids", List.of(9)));
        assertThat(String.valueOf(asked.get("notes"))).contains("have no date and no header gives it",
                "date_source=received|created|file_name");

        world.forms = true;
        world.answers.put(TimeSources.DATE_QUESTION, "The date in the file's name (e.g. app-2026-10-11.log)");
        world.answers.put(TimeSources.ZONE_QUESTION, "UTC");
        final Map<String, Object> chosen = world.call(tool, Map.of("stream_ids", List.of(9)));
        assertThat(String.valueOf(chosen.get("mapping")))
                .contains("replace(stroom:meta('RemoteFile'), '^.*?(\\d{4}-\\d{2}-\\d{2}).*$', '$1')")
                .contains("time_format=yyyy-MM-dd HH:mm:ss.SSS", "rollover=true");
        assertThat(world.asked).contains(TimeSources.DATE_QUESTION).doesNotContain(TimeSources.TIME_QUESTION);

        // No file name holding a date: not offered.
        Mockito.when(world.sampleStreamTexts.receiptHeaders(9L)).thenReturn(Map.of());
        assertThat(world.call(tool, Map.of("stream_ids", List.of(9), TimeSources.DATE_SOURCE_ARG, "file_name")))
                .containsEntry("error", "date_source is one of received, created, none");
        assertThat(String.valueOf(world.call(tool, Map.of("stream_ids", List.of(9), TimeSources.DATE_SOURCE_ARG,
                "received")).get("mapping"))).contains("substring(stroom:meta('ReceivedTime'), 1, 10)");
    }

    @Test
    void theUserSaysWhichZoneTimesWithNoneAreIn() {
        // A time with no zone or offset is never assumed to be UTC.
        final String local = "time,user,action\n2026-10-01 10:00:00,bob,login\n2026-10-01 10:04:00,carol,logout\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(11L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 11", local), List.of()));
        // Received five minutes after its last event, in UTC: the source writes +10:00.
        Mockito.when(world.sampleStreamTexts.receiptHeaders(11L)).thenReturn(Map.of("ReceivedTime",
                "2026-10-01T00:09:00.000Z"));

        final Map<String, Object> asked = world.call(tool, Map.of("stream_ids", List.of(11)));
        assertThat(String.valueOf(asked.get("notes"))).contains("have no time zone or offset", "never assume UTC",
                "time_zone=");
        assertThat(String.valueOf(asked.get("mapping"))).doesNotContain("timezone");

        world.forms = true;
        world.answers.put(TimeSources.ZONE_QUESTION, "+10:00 (a guess: the sample's latest time is about 10 hours "
                                                     + "ahead of when Stroom received it)");
        final Map<String, Object> chosen = world.call(tool, Map.of("stream_ids", List.of(11)));
        assertThat(String.valueOf(chosen.get("mapping"))).contains("timezone=+10:00");
        assertThat(String.valueOf(lastFormBeforeEventSource())).contains("UTC", "+10:00 (a guess",
                TimeSources.OTHER_ZONE);
        // Answered in the form: nothing says the zone is still the user's to say (otherwise the agent asks the user
        // again in the chat).
        assertThat(String.valueOf(chosen.get("notes"))).contains("as the user chose")
                .doesNotContain("the user's to say", "has no time zone or offset.");
        assertThat(String.valueOf(chosen.get("hint"))).doesNotContain("the time zone");

        world.asked.clear();

        world.labelled.clear();

        world.askedFor.clear();
        assertThat(String.valueOf(world.call(tool, Map.of("stream_ids", List.of(11), TimeSources.TIME_ZONE_ARG,
                "Australia/Sydney")).get("mapping"))).contains("timezone=Australia/Sydney");
        assertThat(world.asked).doesNotContain(TimeSources.ZONE_QUESTION);
        assertThat(world.call(tool, Map.of("stream_ids", List.of(11), TimeSources.TIME_ZONE_ARG, "Sydney")))
                .extractingByKey("error").asString().contains("is not a time zone");
    }

    @Test
    void aZoneTypedInTheFormIsUsedAndKeptForTheBuild() {
        // "Another zone" shows a box, and the zone typed there is the build's, rather than choosing nothing and leaving
        // the agent to ask the user again in a form of its own.
        localTimes(15L);
        world.forms = true;
        world.answers.put(TimeSources.ZONE_QUESTION, TimeSources.OTHER_ZONE);
        world.answers.put(TimeSources.TYPED_ZONE, "Europe/Paris");

        final Map<String, Object> typed = world.call(tool, Map.of("stream_ids", List.of(15), "build", "acme-v1"));

        assertThat(typed).doesNotContainKey("error");
        assertThat(String.valueOf(typed.get("mapping"))).contains("timezone=Europe/Paris");
        assertThat(String.valueOf(typed.get("notes"))).contains("read in Europe/Paris, as the user chose")
                .doesNotContain("ask the user which zone");
        assertThat(String.valueOf(lastFormBeforeEventSource())).contains(TimeSources.OTHER_ZONE,
                TimeSources.TYPED_ZONE);
        // Kept as the form's answer: a redraft of the build isn't asked again.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(15), "build", "acme-v1"));
        assertThat(world.asked).doesNotContain(TimeSources.ZONE_QUESTION);
        assertThat(String.valueOf(again.get("mapping"))).contains("timezone=Europe/Paris");
        assertThat(world.world.records().timeZone("acme-v1")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("zone", "Europe/Paris").containsEntry("how", "form"));
    }

    @Test
    void aZoneTypedInTheFormThatStroomDoesNotReadIsAskedAgainAndNeverUsed() {
        localTimes(15L);
        world.forms = true;
        world.answers.put(TimeSources.ZONE_QUESTION, TimeSources.OTHER_ZONE);
        world.answers.put(TimeSources.TYPED_ZONE, "Sydney");

        final Map<String, Object> refused = world.call(tool, Map.of("stream_ids", List.of(15), "build", "acme-v1"));

        assertThat(refused).extractingByKey("error").asString().contains("'Sydney' is not a time zone Stroom reads",
                "time_zone=");
        // Asked again, saying why, each round a form of its own; then refused.
        assertThat(world.asked).filteredOn(asked -> asked.contains(TimeSources.ZONE_QUESTION)).hasSize(3);
        assertThat(world.asked).anySatisfy(asked -> assertThat(asked).startsWith("'Sydney' is not a time zone")
                .contains("Asked again: 2 of 3"));
        assertThat(world.world.records().timeZone("acme-v1")).isEmpty();
    }

    @Test
    void aDeclinedZoneFormLeavesTheZoneForTheAgentToAsk() {
        localTimes(15L);
        world.forms = true;
        world.declined.add(TimeSources.ZONE_QUESTION);

        final Map<String, Object> declined = world.call(tool, Map.of("stream_ids", List.of(15), "build", "acme-v1"));

        assertThat(declined).doesNotContainKey("error");
        assertThat(String.valueOf(declined.get("notes"))).contains("ask the user which zone", "time_zone=");
        assertThat(String.valueOf(declined.get("mapping"))).doesNotContain("timezone");
        assertThat(world.world.records().timeZone("acme-v1")).isEmpty();
    }

    @Test
    void aBuildOfFeedsInDifferentZonesReadsEachFeedsTimesInItsOwnZone() {
        // Per-feed zones allowed, kept in the build (compare_feeds), and the translation's time handling honours them:
        // each record's zone from its stream's Feed meta.
        final String local = "time,user,action\n2026-10-01 10:00:00,bob,login\n2026-10-01 10:04:00,carol,logout\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(14L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 14", local), List.of()));
        world.forms = true;
        world.world.folder("System/" + BuildWorld.WORKSPACE + "/acme-many");
        world.world.records().rememberFeedComparison("acme-many", Map.of("time_zones", Map.of("ACME-A", "UTC",
                "ACME-B", "Australia/Sydney", "ACME-C", "UTC")));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(14), "build", "acme-many"));

        assertThat(world.asked).doesNotContain(TimeSources.ZONE_QUESTION);
        assertThat(String.valueOf(draft.get("mapping"))).contains("Feed", "Australia/Sydney");
        assertThat(String.valueOf(draft.get("notes"))).contains("read in each feed's own zone",
                "ACME-B: Australia/Sydney", "UTC for a feed not listed");
        // Given as the argument, one zone still wins.
        assertThat(String.valueOf(world.call(tool, Map.of("stream_ids", List.of(14), "build", "acme-many",
                TimeSources.TIME_ZONE_ARG, "UTC")).get("mapping"))).doesNotContain("Australia/Sydney");
        // Every feed in one zone, as the user said for each: that zone, asked no more.
        world.world.records().rememberFeedComparison("acme-many", Map.of("time_zones", Map.of("ACME-A",
                "Europe/London", "ACME-B", "Europe/London")));
        final Map<String, Object> one = world.call(tool, Map.of("stream_ids", List.of(14), "build", "acme-many"));
        assertThat(String.valueOf(one.get("mapping"))).contains("timezone=Europe/London");
        assertThat(String.valueOf(one.get("notes"))).contains("the zone the user gave each of this build's feeds");
        assertThat(world.asked).doesNotContain(TimeSources.ZONE_QUESTION);
    }

    @Test
    void aRedraftInTheSameBuildUsesTheZoneTheUserChoseAndAnotherBuildAsksAgain() {
        // Drafted, then drafted again in the same build (with the System/Name the user gave): the user must not be
        // asked the zone again.
        final String local = "time,user,action\n2026-10-01 10:00:00,bob,login\n2026-10-01 10:04:00,carol,logout\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(13L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 13", local), List.of()));
        world.forms = true;
        world.answers.put(TimeSources.ZONE_QUESTION, "UTC");

        final Map<String, Object> first = world.call(tool, Map.of("stream_ids", List.of(13), "build", "acme-v1"));
        assertThat(world.asked).filteredOn(TimeSources.ZONE_QUESTION::equals).hasSize(1);
        assertThat(String.valueOf(first.get("mapping"))).contains("timezone=UTC");

        world.asked.clear();

        world.labelled.clear();

        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(13), "build", "acme-v1",
                "system_name", "Acme"));
        assertThat(world.asked).doesNotContain(TimeSources.ZONE_QUESTION);
        assertThat(String.valueOf(again.get("mapping"))).contains("timezone=UTC");
        assertThat(String.valueOf(again.get("notes"))).contains("the zone the user chose earlier for this build",
                "time_zone=");

        // Given as the argument, the zone given wins, and is the build's from then on.
        final Map<String, Object> given = world.call(tool, Map.of("stream_ids", List.of(13), "build", "acme-v1",
                TimeSources.TIME_ZONE_ARG, "Australia/Sydney"));
        assertThat(String.valueOf(given.get("mapping"))).contains("timezone=Australia/Sydney");
        assertThat(String.valueOf(world.call(tool, Map.of("stream_ids", List.of(13), "build", "acme-v1"))
                .get("mapping"))).contains("timezone=Australia/Sydney");
        assertThat(world.asked).doesNotContain(TimeSources.ZONE_QUESTION);

        // Another build is asked its own.
        world.call(tool, Map.of("stream_ids", List.of(13), "build", "other-v1"));
        assertThat(world.asked).contains(TimeSources.ZONE_QUESTION);
    }

    @Test
    void aRedraftInTheSameBuildUsesTheTimeSourceAndTraceLinesTheUserChose() {
        // As the zone: the other answers a draft asks are the build's too, so a redraft doesn't ask them again.
        final String traced = "2026-10-11 22:14:01.000 INFO [w1] Request 1 served\n"
                              + "user=bob action=logout session=s1\n"
                              + "2026-10-11 22:14:03.123 ERROR [w3] Request 3 failed\n"
                              + "java.lang.IllegalStateException: request 3 rejected\n"
                              + "\tat com.example.Service.handle(Service.java:10)\n"
                              + "\tat com.example.Main.main(Main.java:3)\n"
                              + "user=carol action=logout session=s2\n"
                              + "2026-10-11 22:14:04.456 INFO [w4] Request 4 served\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(14L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 14", traced), List.of()));
        world.forms = true;
        world.answers.put(DraftTranslationMappingTool.TRACE_QUESTION, "Its first 20 lines");
        world.answers.put(TimeSources.TIME_QUESTION, "When Stroom received the stream (an approximation)");
        world.answers.put(TimeSources.ZONE_QUESTION, "UTC");

        world.call(tool, Map.of("stream_ids", List.of(14), "build", "acme-v1"));
        assertThat(world.asked).contains(DraftTranslationMappingTool.TRACE_QUESTION, TimeSources.TIME_QUESTION);

        world.asked.clear();

        world.labelled.clear();

        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(14), "build", "acme-v1",
                "system_name", "Acme"));
        assertThat(world.asked).doesNotContain(DraftTranslationMappingTool.TRACE_QUESTION, TimeSources.TIME_QUESTION);
        assertThat(String.valueOf(again.get("mapping"))).contains("[position() le 20]", "meta=ReceivedTime");
        assertThat(String.valueOf(again.get("notes"))).contains("earlier for this build (continuation_lines= changes "
                                                                + "it)", "earlier for this build (time_source= "
                                                                         + "changes it)");

        // Another build is asked its own.
        world.call(tool, Map.of("stream_ids", List.of(14), "build", "other-v1"));
        assertThat(world.asked).contains(DraftTranslationMappingTool.TRACE_QUESTION, TimeSources.TIME_QUESTION);
    }

    @Test
    void eachRecordsZoneMayBeReadFromAField() {
        // A field naming each record's zone, read record by record rather than one zone.
        final String zoned = "time,tz,user,action\n2026-10-01 10:00:00,Australia/Sydney,bob,login\n"
                             + "2026-10-01 10:04:00,Europe/London,carol,logout\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(12L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 12", zoned), List.of()));
        world.forms = true;
        world.answers.put(TimeSources.ZONE_QUESTION, "Each record's own zone, from 'tz' (UTC where a record gives "
                                                     + "none)");

        final Map<String, Object> chosen = world.call(tool, Map.of("stream_ids", List.of(12)));
        assertThat(String.valueOf(chosen.get("mapping"))).contains("timezone={field=tz, default=UTC}");
        assertThat(String.valueOf(chosen.get("notes"))).contains("each record's own zone", "never guess");

        // Given as the argument, with a default other than UTC.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        assertThat(String.valueOf(world.call(tool, Map.of("stream_ids", List.of(12), TimeSources.TIME_ZONE_ARG,
                "field:tz|Australia/Sydney")).get("mapping"))).contains("timezone={field=tz, "
                                                                         + "default=Australia/Sydney}");
        assertThat(world.asked).doesNotContain(TimeSources.ZONE_QUESTION);
        assertThat(world.call(tool, Map.of("stream_ids", List.of(12), TimeSources.TIME_ZONE_ARG, "field:tz|AEST")))
                .extractingByKey("error").asString().contains("a default Stroom reads");
    }

    @Test
    void aRedraftListsThePairsKeyTheSavedMappingHasThatItLacks() {
        // A key added to the saved mapping's pairs entry by changes= isn't in the records drafted again: the redraft
        // lists it with the change that puts it back, rather than leaving it out unsaid (saving the redraft whole
        // replaces the saved mapping).
        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("kv.log", KEY_VALUES),
                "build", "acme-v1"));
        assertThat(draft).as("%s", draft).doesNotContainKey(SavedNotInRedraft.KEY);
        final Map<String, Object> drafted = JsonValues.map(draft.get("mapping"));
        final Map<String, Object> entry = JsonValues.maps(drafted.get("pairs")).getFirst();
        final List<String> keys = new ArrayList<>(JsonValues.strings(entry.get("keys")));
        keys.add("reason");
        final Map<String, Object> added = new LinkedHashMap<>(entry);
        added.put("keys", keys);
        final Map<String, Object> saved = MappingChanges.applyChanges(drafted, Map.of("pairs", List.of(added)))
                .merged();
        final DocRef xslt = world.inBuild("acme-v1", XsltDoc.TYPE, "ACME-Events");
        world.world.docs.put(xslt.getUuid(), world.xslt(xslt.getUuid()).copy()
                .description(KeptMapping.withMapping("Acme events", "translation", Map.of("mapping", saved)))
                .build());

        final Map<String, Object> redraft = world.call(tool, Map.of("samples", Map.of("kv.log", KEY_VALUES),
                "build", "acme-v1"));

        final Map<String, Object> section = JsonValues.map(redraft.get(SavedNotInRedraft.KEY));
        assertThat(section).as("%s", redraft).isNotNull();
        assertThat(JsonValues.strings(section.get("missing"))).singleElement().asString()
                .startsWith("pairs key ['reason'] over ");
        assertThat(JsonValues.map(section.get("changes"))).isEqualTo(Map.of("pairs", List.of(added)));
        assertThat((String) section.get("how")).contains("build_translation_xslt changes=");
    }

    @Test
    void theDraftIsCheckedAgainstTheSchemaAndKeptForTheSession() {
        // Kept for this session, so the first save sends only what changes (a 50 KB draft, written out whole in one
        // call, may never reach the server).
        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat(draft).containsEntry("schema_version", TranslationWorld.VERSION).containsKey("schema_check");
        assertThat(((Map<?, ?>) draft.get("schema_check")).containsKey("problems")).isTrue();
        assertThat(world.files()).containsKeys("/outputs/mappings/draft-acme-v1.json",
                "/outputs/mappings/draft.json");
        assertThat(ToolJson.loads(world.files().get("/outputs/mappings/draft-acme-v1.json")))
                .isEqualTo(ToolJson.loads(ToolJson.dumps(draft.get("mapping"))));
        // The one version this Stroom holds was settled without the agent: the hint says so first.
        assertThat((String) draft.get("hint")).startsWith(TranslationWorld.VERSION + " is the only event-logging "
                                                          + "version this Stroom holds")
                .contains("The server keeps the draft with the build, for your later sessions too");
        // A change sent for the build and an XSLT name not saved yet starts from it.
        final TranslationBuilds.Base base = world.builds.mappingToChange(world.context(), "acme-v1/ACME-Events",
                null, "acme-v1", "ACME-Events");
        assertThat(base.basedOn()).isEqualTo(TranslationBuilds.ON_THE_DRAFT);
    }

    @Test
    void aNextVersionsDraftNamesWhatTheCurrentTranslationLooksUp() {
        // Otherwise V1.3 drafted for a feed V1.2 translates loses its IP lookups, though the user means to keep them.
        Mockito.when(world.currentTranslations.current("acme-v1")).thenReturn(Optional.of(currentTranslation()));

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat(draft).containsEntry("current_translation", currentTranslation());
        assertThat(((List<?>) draft.get("notes")).getLast()).asString()
                .startsWith("The feed is translated now by 'FG-V1.2' (v12), whose XSLT looks up reference map(s) "
                            + "['GEOIP'] with stroom:lookup(); loads reference data ['GEO-IP via Reference Loader "
                            + "on translationFilter']. Ask the user whether the new version keeps these lookups.")
                .contains("create_pipeline version_of='v12' keep_references=true");
        // A feed translated by a pipeline that looks nothing up, or no build: nothing to say.
        Mockito.when(world.currentTranslations.current("acme-v1")).thenReturn(Optional.of(Map.of("pipeline",
                Map.of("name", "FG-V1.2", "uuid", "v12"))));
        assertThat(world.call(tool, Map.of("samples", Map.of("acme.csv", CSV), "build", "acme-v1")))
                .doesNotContainKey("current_translation");
        assertThat(world.call(tool, Map.of("samples", Map.of("acme.csv", CSV))))
                .doesNotContainKey("current_translation");
    }

    @Test
    void theSessionsDraftFitsTheClientInline() {
        // Copilot saved a 10.6 KB draft to a file; the agent read 100 of its 502 lines and wrote its own mapping.
        final Map<String, Object> draft = world.call(tool, Map.of("samples", List.of(FIREWALL),
                "source_name", "Firewall Logs"));

        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("mapping", draft.get("mapping"));
        reply.put("schema_check", draft.get("schema_check"));
        assertThat(ToolJson.dumpsCompact(reply).length()).isLessThan(8000);
    }

    @Test
    void anEventTypeNoSampledRecordHasReadsTheFieldsOfTheKeptDocumentsExampleEvent() {
        // Purge, kept from the vendor's documentation, not seen yet: its actor named as the documentation's example
        // event has it, a field no sampled record holds.
        final String logons = """
                {"CreationTime": "2026-11-01T10:00:00Z", "Host": "mx1", "Operation": "UserLoggedIn", "UserId": "jo"}
                {"CreationTime": "2026-11-01T10:01:00Z", "Host": "mx1", "Operation": "UserLoggedIn", "UserId": "al"}
                """;
        final String types = "{\"type_id\": \"Authenticate-Logon\", \"title\": \"Logon\", \"event_detail\": "
                             + "\"Authenticate\", \"action\": \"Logon\", \"actor\": \"UserId\", \"recognised_by\": "
                             + "[{\"when\": [{\"field\": \"Operation\", \"equals\": \"UserLoggedIn\"}]}], \"status\": "
                             + "\"confirmed\"}, {\"type_id\": \"Delete-Mailbox\", \"title\": \"Mailbox purged\", "
                             + "\"event_detail\": \"Delete\", \"actor\": \"Actor.Name\", \"placements\": [{\"path\": "
                             + "\"Object/Type\", \"value\": \"Mailbox\"}], \"recognised_by\": [{\"when\": [{\"field\": "
                             + "\"Operation\", \"equals\": \"Purge\"}]}], \"basis\": \"documentation\", \"status\": "
                             + "\"confirmed\"}";
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", "
                      + "\"fields\": [], \"catalogues\": [{\"event_types\": [" + types + "], \"catch_all\": "
                      + "{\"status\": \"confirmed\"}, \"confirming\": {\"reading\": {\"input\": \"json\", "
                      + "\"json_layout\": \"lines\"}}}]}\n-->\n")
                .build());
        final String reference = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Reference - Purge")
                .getUuid();
        world.world.docs.put(reference, DocumentationDoc.builder().uuid(reference).name("Acme - Reference - Purge")
                .version("v0").data("# Purge\n\nA mailbox purged, for example:\n\n{\"Operation\": \"Purge\", "
                                    + "\"Actor\": {\"Name\": \"admin\"}}\n")
                .build());

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("logons.json", logons),
                "build", "acme-v1"));

        assertThat(ToolJson.dumps(draft.get("mapping"))).contains("{\"path\": \"EventSource/User/Id\", \"field\": "
                                                                  + "\"Actor.Name\"}");
        assertThat(ToolJson.dumps(draft)).contains("unchecked by the sample", "Delete-Mailbox: actor 'Actor.Name'");
    }

    @Test
    void aCodeTheCatalogueRecognisesRecordsByThatNoEventHoldsIsToFixBeforeTheBuild() {
        // A vendor header left in the text whose pairs are read, every way testing it: no event says the code.
        final StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            lines.append("{\"time\": \"2026-10-01T10:00:0").append(i).append("Z\", \"msg\": \"default SSLVPN ")
                    .append(i % 2 == 0
                            ? "LOGIN"
                            : "LOGOUT").append(" 5873").append(i).append(" 0 : Context u").append(i)
                    .append("@corp - SessionId: ").append(i).append(" - User u").append(i)
                    .append(" - Client_ip 10.0.0.").append(i).append("\"}\n");
        }
        final String types = "{\"type_id\": \"Logon-VPN\", \"title\": \"Logon\", \"event_detail\": "
                             + "\"Authenticate\", \"action\": \"Logon\", \"recognised_by\": [{\"when\": [{\"field\": "
                             + "\"msg\", \"contains\": \"SSLVPN LOGIN\"}]}], \"status\": \"confirmed\"}, "
                             + "{\"type_id\": \"Logoff-VPN\", \"title\": \"Logoff\", \"event_detail\": "
                             + "\"Authenticate\", \"action\": \"Logoff\", \"recognised_by\": [{\"when\": [{\"field\": "
                             + "\"msg\", \"contains\": \"SSLVPN LOGOUT\"}]}], \"status\": \"confirmed\"}";
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", "
                      + "\"fields\": [], \"catalogues\": [{\"event_types\": [" + types + "], \"catch_all\": "
                      + "{\"status\": \"confirmed\"}, \"confirming\": {\"reading\": {\"input\": \"json\", "
                      + "\"json_layout\": \"lines\"}}}]}\n-->\n")
                .build());

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("vpn.json", lines.toString()),
                "build", "acme-v1"));

        assertThat(JsonValues.strings(draft.get(MatchTextHeld.KEY))).anySatisfy(problem -> assertThat(problem)
                .contains("'SSLVPN', 'LOGIN' in 'msg'", "build_translation_xslt refuses the mapping until then"));
    }

    @Test
    void theDraftFollowsTheBuildsSourceNotes() {
        // The user's documentation, kept in the build by record_source_notes: the draft follows its catalogue.
        final String notes = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(notes, DocumentationDoc.builder().uuid(notes).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", \"fields\": [], "
                      + "\"events\": [{\"event\": \"login\", \"description\": \"A user logged in\", "
                      + "\"event_detail\": \"Authenticate\", \"type_id\": \"Logon\", \"field\": \"action\", "
                      + "\"value\": \"login\", \"action\": \"Logon\"}]}\n-->\n")
                .build());

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat(ToolJson.dumps(draft.get("mapping"))).contains("EventDetail/Authenticate");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aBuildWithAScopeDraftsTheScopesRulesAlone() {
        // An aggregated feed's build covering one source type: the other's records are left out as they are read.
        final StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            lines.append("{\"source\": \"db\", \"time\": \"2026-10-01T10:00:0").append(i)
                    .append("Z\", \"action\": \"").append(i % 2 == 0
                            ? "select"
                            : "update").append("\", \"user\": \"u").append(i).append("\"}\n");
            lines.append("{\"source\": \"web\", \"time\": \"2026-10-01T10:00:0").append(i)
                    .append("Z\", \"action\": \"").append(i % 2 == 0
                            ? "get"
                            : "post").append("\", \"path\": \"/p").append(i).append("\"}\n");
        }
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", lines.toString()), List.of()));
        final Map<String, Object> state = SurveyDoc.merge(null, Map.of("feed", "ACME", "format", "json lines",
                "streams_read", List.of(7L)), Map.of(), 2, "now");
        state.put("source_types", Map.of("field", "source", "scope", Map.of("build", "acme-v1", "source_types",
                List.of("db"), "rows", SourceTypeScope.kept(List.of(
                        new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                        new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web"))))));
        final String survey = world.inBuild("acme-v1", DocumentationDoc.TYPE, SurveyDoc.docName("ACME")).getUuid();
        world.world.docs.put(survey, DocumentationDoc.builder().uuid(survey).name(SurveyDoc.docName("ACME"))
                .version("v0").data(SurveyDoc.render(state)).build());

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));

        assertThat((Map<String, Object>) draft.get("scope")).containsEntry("records_read_in_scope", 8)
                .containsEntry("records_left_out", Map.of("web", 8));
        assertThat(ToolJson.dumps(draft.get("mapping"))).contains("select", "update").doesNotContain("\"get\"",
                "\"post\"", "\"field\": \"path\"");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aGroupOfSourceTypesIsNamedPerSourceTypeFromTheSourceTypeField() {
        // The user may answer "as per source type", which only one name could be given for.
        scopedOverDbAndWeb(List.of(
                new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "www")));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", Map.of("db", "Acme DB", "web", "Acme Web"), "environment", "Test"));

        assertThat(draft).doesNotContainKey("error");
        final Map<String, Object> mapping = (Map<String, Object>) draft.get("mapping");
        final Map<String, Object> name = systemNameEntry(mapping);
        final Map<String, Object> values = new LinkedHashMap<>();
        values.put("db", "Acme DB");
        values.put("web", "Acme Web");
        values.put("www", "Acme Web");
        assertThat(name).containsEntry("field", "source").containsEntry("map", values).doesNotContainKey("value");
        assertThat(ToolJson.dumps(mapping)).doesNotContain("TODO system name");
        assertThat(ToolJson.dumps(draft.get("notes"))).doesNotContain("Ask the user for EventSource/System/Name");
        // The draft only reads: the names go on the registry's rows when the group is saved (build_translation_xslt).
        Mockito.verify(world.registries, Mockito.never()).writeRegistry(Mockito.any(), Mockito.any(),
                Mockito.any(), Mockito.any(), Mockito.any());

        // Given again in another order: the same names, not another the user gave; left out, kept.
        final Map<String, Object> reordered = new LinkedHashMap<>();
        reordered.put("web", "Acme Web");
        reordered.put("db", "Acme DB");
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", reordered));
        assertThat(again).doesNotContainKey("error");
        final Map<String, Object> leftOut = world.call(tool, Map.of("stream_ids", List.of(7), "build",
                "acme-v1"));
        assertThat(systemNameEntry((Map<String, Object>) leftOut.get("mapping"))).containsEntry("map", values);
        // Another the user changed to: refused unless they did.
        assertThat((String) world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", "Acme")).get("error")).contains("user_changed");
        final Map<String, Object> changed = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", "Acme", "user_changed", true));
        assertThat(systemNameEntry((Map<String, Object>) changed.get("mapping"))).containsEntry("value", "Acme");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aGroupsSystemFormOffersANameForEachSourceTypeAndNoTabOfEach() {
        // The System form asks System/Name alone, offering a name for each source type (not the default, the agent
        // suggesting none); no tab per source type beside it.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.answers.put("Type the group's name", "Acme");

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of()));

        final String system = formShown("EventSource System: ");
        assertThat(system).contains("title=System/Name", EACH_SOURCE_TYPE)
                .doesNotContain("title=db,", "title=web,", "Same as System/Name", "default=" + EACH_SOURCE_TYPE);
        // No name suggested: the option's note says which source types the next form names.
        assertThat(system).contains("title=" + EACH_SOURCE_TYPE + ", description=Name each of db and web in the next "
                                    + "form");
        // Not chosen: no form of each source type's name, the one name written for all.
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith(NAMES_EACH_FORM));
        assertThat(systemNameEntry((Map<String, Object>) draft.get("mapping"))).containsEntry("value", "Acme");
        assertThat(world.world.records().system("acme-v1").orElseThrow()).containsEntry("system_name", "Acme");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aNameForEachSourceTypeChosenAsksEachInAFormOfItsOwnRightAfterTheSystemForm() {
        // A tab each source type, in the group's order, its suggestion (none here), its value as the records write it
        // (the default with none suggested), then another value; no 'Same as System/Name'.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.answers.put("System/Name", EACH_SOURCE_TYPE);
        world.answers.put("Type another name for db", "Acme DB");
        world.answers.put("Type another name for web", "Acme Web");

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of()));

        final List<String> intros = EventSourceForms.intros(world);
        final int system = indexOf(intros, "EventSource System: ");
        assertThat(system).isNotNegative();
        assertThat(intros.get(system + 1)).startsWith(NAMES_EACH_FORM);
        final String names = formShown(NAMES_EACH_FORM);
        assertThat(names).contains("title=db,", "title=web,", "default='db' (as the records write it)")
                .doesNotContain("Same as System/Name", "title=System/Name,");
        assertThat(names.indexOf("title=db,")).isLessThan(names.indexOf("title=web,"));
        assertThat(systemNameEntry((Map<String, Object>) draft.get("mapping"))).containsEntry("field", "source")
                .containsEntry("map", Map.of("db", "Acme DB", "web", "Acme Web"));
        // Kept as the build's System/Name per source type, as system_name keeps it: a redraft writes it so, unasked.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.formsShown.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));
        assertThat(systemNameEntry((Map<String, Object>) again.get("mapping")))
                .containsEntry("map", Map.of("db", "Acme DB", "web", "Acme Web"));
        assertThat(String.valueOf(world.formsShown)).doesNotContain("title=System/Name,", "title=db,");
    }

    @Test
    @SuppressWarnings("unchecked")
    void inStroomsChatTheNamesGivenForEachSourceTypeAreNotFollowedBySystemNameAskedAgain() {
        // Each form stops the call, the chat making it again with the answer; after the form of each source type's
        // name, the System form must not ask System/Name again, nor each form's "n of m" change from one call to the
        // next.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.sessionKind = ToolSession.Kind.CHAT;
        world.sessionId = "42";
        world.waitsForUser = true;
        world.answers.put("System/Name", EACH_SOURCE_TYPE);
        world.answers.put("Type another name for db", "Acme DB");
        world.answers.put("Type another name for web", "Acme Web");
        final Map<String, Object> args = Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of());

        Map<String, Object> draft = null;
        for (int call = 0; call < 10 && draft == null; call++) {
            try {
                draft = world.call(tool, args);
            } catch (final AiChatRunManager.WaitingForUserException e) {
                // The chat makes the call again once the user has answered.
            }
        }

        assertThat(draft).isNotNull();
        final List<String> forms = world.waitedForLabelled.stream()
                .filter(EventSourceForms.ANY)
                .map(label -> label.substring(0, label.indexOf(": ")))
                .toList();
        // Each form shown once, titled with no "n of m".
        assertThat(forms).as("the forms in %s", forms).filteredOn("EventSource System"::equals).hasSize(1);
        assertThat(forms).doesNotHaveDuplicates().noneMatch(form -> form.contains(" of "));
        assertThat(indexOf(forms, NAMES_EACH_FORM)).isPositive();
        assertThat(systemNameEntry((Map<String, Object>) draft.get("mapping"))).containsEntry("field", "source")
                .containsEntry("map", Map.of("db", "Acme DB", "web", "Acme Web"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aNameForEachSourceTypeIsTheDefaultWhereTheAgentSuggestedEachOnesName() {
        // Pre-selected only where the agent suggested a name for each source type.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of("System/Name", List.of(Map.of("source",
                        "db=Acme DB, web=Acme Web", "why", "the products' names")))));

        assertThat(formShown("EventSource System: ")).contains("default=" + EACH_SOURCE_TYPE)
                .doesNotContain("title=db,");
        // The option's note lists the names suggested, in the group's order.
        assertThat(formShown("EventSource System: ")).contains("title=" + EACH_SOURCE_TYPE + ", description=db "
                                                                   + "→ 'Acme DB', web → 'Acme Web'");
        assertThat(formShown(NAMES_EACH_FORM)).contains("default='Acme DB' (suggested)",
                "default='Acme Web' (suggested)").doesNotContain("Same as System/Name");
        assertThat(systemNameEntry((Map<String, Object>) draft.get("mapping")))
                .containsEntry("map", Map.of("db", "Acme DB", "web", "Acme Web"));
    }

    @Test
    void eachSourceTypesProductNameIsSuggestedByASideCallWhereTheAgentGaveNone() {
        // Where the agent names no product (neither ExchangeOnline nor MicrosoftTeams), a side call suggests each
        // source type's, rather than leaving the user to type "Exchange Online" and "Microsoft Teams".
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.sideCalls = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "product-names";
            }

            @Override
            public Answer ask(final Question question) {
                return new Answer(question.system().equals(SourceTypeProductNames.SYSTEM)
                        ? "{\"names\": [{\"source_type\": \"db\", \"name\": \"Acme DB\"}, "
                          + "{\"source_type\": \"web\", \"name\": \"Acme Web\"}]}"
                        : "{}", 0, 0);
            }
        };

        world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1", EventSourceForm.PROPOSALS_ARG,
                Map.of()));

        assertThat(formShown(NAMES_EACH_FORM)).contains("default='Acme DB' (suggested)",
                "default='Acme Web' (suggested)");
    }

    @Test
    void productNamesThatCouldntBeHadAreSaidInTheDraftsNotes() {
        // Otherwise the form simply offers no names, and neither the agent nor the user knows why.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.sideCalls = new ModelSideCalls() {
            @Override
            public boolean available() {
                return true;
            }

            @Override
            public String via() {
                return "product-names-down";
            }

            @Override
            public Answer ask(final Question question) {
                if (question.system().equals(SourceTypeProductNames.SYSTEM)) {
                    throw new SideCallException("the model is down");
                }
                return new Answer("{}", 0, 0);
            }
        };

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of()));

        assertThat(JsonValues.strings(draft.get("notes"))).contains("The product names of db, web couldn't be had "
                                                                    + "(the model is down): none is suggested in the "
                                                                    + "System/Name form; the next draft asks again.");
    }

    @Test
    void aNameForEachSourceTypeIsTheDefaultWhereTheAgentsChoicePreselectedNamesEach() {
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;

        world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1", EventSourceForm.PROPOSALS_ARG, Map.of(),
                EventSourceForm.CHOICES_ARG, Map.of("System/Name", "db=Acme DB, web=Acme Web")));

        assertThat(formShown("EventSource System: ")).contains("default=" + EACH_SOURCE_TYPE);
        assertThat(formShown(NAMES_EACH_FORM)).contains("default='Acme DB' (suggested)");
    }

    @Test
    void theAgentsOwnSystemNameForEachSourceTypeIsPreselectedInTheFormsNotSettledUnasked() {
        // system_name given per source type unasked: the System/Name form is still shown, the value pre-selected.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;

        world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1", EventSourceForm.PROPOSALS_ARG, Map.of(),
                "system_name", Map.of("db", "Acme DB", "web", "Acme Web")));

        assertThat(formShown("EventSource System: ")).contains("title=System/Name", "default=" + EACH_SOURCE_TYPE);
        assertThat(formShown(NAMES_EACH_FORM)).contains("default='Acme DB' (suggested)",
                "default='Acme Web' (suggested)");
        // Kept as the build's once the user answered (the defaults taken).
        assertThat(world.world.records().system("acme-v1")).hasValueSatisfying(system -> assertThat(system)
                .containsEntry("system_name", ToolJson.dumpsSortedKeys(Map.of("db", "Acme DB", "web", "Acme Web"))));
    }

    @Test
    void theAgentsOwnEnvironmentIsPreselectedInTheFormNotSettledUnasked() {
        // An environment given with the call, as system_name is, is shown in the form with the value pre-selected,
        // never settled unasked where forms can be shown.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;

        world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1", EventSourceForm.PROPOSALS_ARG, Map.of(),
                "environment", "Test"));

        assertThat(formShown("EventSource System: ")).contains("title=Environment", "default='Test' (suggested)");
        assertThat(world.world.records().system("acme-v1")).hasValueSatisfying(system -> assertThat(system)
                .containsEntry("environment", "Test"));
    }

    @Test
    void theAgentsOwnEnvironmentFromADraftThatStoppedForSuggestionsIsPreselectedWhenItsFormsAreShown() {
        // The first draft stops to ask the agent's suggestions before any form; the agent drafts again with them
        // alone, not giving its environment again. The environment it gave is still the agent's word, pre-selected
        // in the form, not asked as though none were given.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;

        final Map<String, Object> first = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "environment", "Test"));
        final String shownFirst = EventSourceForms.shown(world);
        world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1", EventSourceForm.PROPOSALS_ARG,
                Map.of()));

        assertThat(first).as(String.valueOf(first)).containsKey("event_source_proposals_wanted");
        assertThat(shownFirst).doesNotContain("title=Environment");
        assertThat(formShown("EventSource System: ")).contains("title=Environment", "default='Test' (suggested)");
        assertThat(world.world.records().system("acme-v1")).hasValueSatisfying(system -> assertThat(system)
                .containsEntry("environment", "Test"));
    }

    @Test
    void theAgentsOwnEnvironmentIsNotKeptForTheBuildUntilTheUserAnswers() {
        // The form put aside: the agent's value, never the user's, is not kept as the build's, so a later draft
        // asks it again rather than taking it.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.declined.add("EventSource System");

        world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1", EventSourceForm.PROPOSALS_ARG, Map.of(),
                "environment", "Test"));

        assertThat(world.world.records().system("acme-v1").map(system -> system.get("environment"))).isEmpty();
    }

    @Test
    void theAgentsOwnSystemNamesAfterTheFormWasDeclinedAreShownInItOnceMoreNotSettled() {
        // The user declines the System form, then names each source type's system in the chat. The agent's names,
        // pre-selected rather than settled, need a form to be shown in: shown once more with the names pre-selected;
        // declined again, not shown again for the same names.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.declined.add("EventSource System");
        final Map<String, Object> named = Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of(), "system_name", Map.of("db", "Acme DB", "web", "Acme Web"));

        world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1", EventSourceForm.PROPOSALS_ARG,
                Map.of()));
        final long declinedFirst = systemFormsShown();
        world.call(tool, named);
        final long shownAgain = systemFormsShown();
        world.call(tool, named);

        assertThat(declinedFirst).isEqualTo(1);
        assertThat(shownAgain).isEqualTo(2);
        assertThat(EventSourceForms.shown(world).lines().filter(line -> line.startsWith("EventSource System: "))
                .reduce((first, last) -> last)).hasValueSatisfying(form -> assertThat(form)
                .contains("default=" + EACH_SOURCE_TYPE));
        assertThat(systemFormsShown()).isEqualTo(shownAgain);
        assertThat(world.world.records().system("acme-v1").map(system -> system.get("system_name"))).isEmpty();
    }

    @Test
    void aGroupsSystemNameSuggestedAsJsonIsRefusedWithTheTypeNameFormAndNothingKept() {
        // Each source type's name suggested as a string holding JSON is refused with a hint: offered as one System/Name
        // and chosen, the JSON text would be every event's System/Name and the form of each source type's name never
        // reached.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        final String hint = "System/Name for each source type is one source \"db=<name>, web=<name>\", not JSON";

        for (final Object source : List.of("{\"db\": \"Acme DB\", \"web\": \"Acme Web\"}",
                Map.of("db", "Acme DB", "web", "Acme Web"))) {
            final Map<String, Object> refused = world.call(tool, Map.of("stream_ids", List.of(7), "build",
                    "acme-v1", EventSourceForm.PROPOSALS_ARG, Map.of("System/Name", List.of(Map.of("source",
                            source, "why", "the products' names")))));

            assertThat(String.valueOf(refused.get("error"))).as("%s", source).contains(
                    EventSourceForm.PROPOSALS_ARG + " for System/Name", hint);
        }
        // Given as the user's choice in the chat, the same.
        final Map<String, Object> chosen = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of(), EventSourceForm.CHOICES_ARG, Map.of("System/Name",
                        "{\"db\": \"Acme DB\", \"web\": \"Acme Web\"}")));
        assertThat(String.valueOf(chosen.get("error"))).contains(EventSourceForm.CHOICES_ARG + " for System/Name",
                hint);
        assertThat(world.formsShown).isEmpty();

        // Nothing kept: the suggestions are still wanted.
        final Map<String, Object> wanting = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));
        assertThat(JsonValues.strings(wanting.get(EventSourceStep.WANTED_KEY))).contains("System/Name");
    }

    @Test
    @SuppressWarnings("unchecked")
    void eachSourceTypesTabOffersItsValueAsTheRecordsWriteItAndChosenItIsWritten() {
        // With nothing suggested, each tab offers the source type's value as the records write it, before another
        // value, not only another value.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.answers.put("System/Name", EACH_SOURCE_TYPE);
        world.answers.put("db", "'db' (as the records write it)");
        world.answers.put("web", EventSourceForm.OTHER);
        world.answers.put("Type another name for web", "Acme Web");

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of()));

        assertThat(formShown("EventSource System: ")).contains("title=" + EACH_SOURCE_TYPE + ", description=Name "
                                                                   + "each of db and web in the next form, the "
                                                                   + "records' own names offered.");
        final String names = formShown(NAMES_EACH_FORM);
        assertThat(names).contains("default='db' (as the records write it)", "default='web' (as the records write "
                                                                             + "it)");
        final String web = names.substring(names.indexOf("title=web,"));
        assertThat(web.indexOf("'web' (as the records write it)")).isNotNegative()
                .isLessThan(web.indexOf("const=" + EventSourceForm.OTHER));
        assertThat(systemNameEntry((Map<String, Object>) draft.get("mapping"))).containsEntry("field", "source")
                .containsEntry("map", Map.of("db", "db", "web", "Acme Web"));
    }

    @Test
    void whileAGroupsSuggestionsAreWantedNextAsksEachSourceTypesNameByItsName() {
        // The draft's result may be stubbed as too large; next, which survives a stub, asks for each source type's
        // System/Name, or the agent suggests none.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;

        final Map<String, Object> wanting = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));

        assertThat(JsonValues.strings(wanting.get(EventSourceStep.WANTED_KEY))).contains("System/Name");
        final Map<String, Object> next = JsonValues.mapOrEmpty(wanting.get("next"));
        final String each = "for System/Name also each source type's name as one source: db=<name>, web=<name>";
        assertThat(String.valueOf(next.get("do"))).contains(each);
        assertThat(String.valueOf(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(next.get("call")).get("arguments"))
                .get(EventSourceForm.PROPOSALS_ARG))).contains("db=<name>, web=<name>");
        // Within what a stub repeats of next (ToolOutputs.MAX_NEXT_CHARS, 1,500 characters).
        assertThat(ToolJson.dumps(next).indexOf(each)).isNotNegative().isLessThan(1_500);
        assertThat(JsonValues.strings(wanting.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains("For System/Name, also each source type's name as one source: \"db=<name>, "
                          + "web=<name>\", not JSON."));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aGroupsSystemNameTheAgentPassesIsSuggestedANameForEachSourceTypeAfterIt() {
        // The agent's system_name settles nothing unasked; the group's row proposes it, a name for each source type
        // offered after it.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", "Acme", EventSourceForm.PROPOSALS_ARG, Map.of()));

        final String system = formShown("EventSource System: ");
        assertThat(system).contains("title=System/Name", "default='Acme' (suggested)", EACH_SOURCE_TYPE)
                .doesNotContain("title=db,", "title=web,");
        assertThat(system.indexOf("const='Acme' (suggested)")).isLessThan(system.indexOf(EACH_SOURCE_TYPE));
        assertThat(system.indexOf(EACH_SOURCE_TYPE)).isLessThan(system.indexOf("const=" + EventSourceForm.OTHER));
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith(NAMES_EACH_FORM));
        assertThat(systemNameEntry((Map<String, Object>) draft.get("mapping"))).containsEntry("value", "Acme");
    }

    @Test
    void aSourceTypesNameWithAnotherValueChosenAndNoneTypedIsAskedAgainAtOnceThenSystemNameDeclined() {
        // Refused with the reason in the same call, not dropped unsaid.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.chatPlace = new ChatTalk();
        world.answers.put("System/Name", EACH_SOURCE_TYPE);
        world.answers.put("Type another name for db", "Acme DB");
        world.answers.put("web", EventSourceForm.OTHER);

        final Map<String, Object> refused = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of()));

        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith(NAMES_EACH_FORM))
                .hasSize(2)
                .last()
                .asString()
                .contains("Asked again:", "web: '" + EventSourceForm.OTHER + "' was chosen, but nothing was typed.");
        assertThat(String.valueOf(refused.get("error"))).contains("refused again");
        // System/Name kept as declined: not asked again until the user says something new.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.formsShown.clear();
        final Map<String, Object> next = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));
        assertThat(String.valueOf(world.formsShown)).doesNotContain("title=System/Name,", "title=web,");
        assertThat(ToolJson.dumps(next.get("notes"))).contains("The user declined to give System/Name");
    }

    @Test
    void theFormOfEachSourceTypesNameDeclinedDeclinesSystemNameTheNextFormsStillShown() {
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.answers.put("System/Name", EACH_SOURCE_TYPE);
        world.declined.add(NAMES_EACH_FORM);

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of()));

        final List<String> intros = EventSourceForms.intros(world);
        assertThat(intros.get(indexOf(intros, NAMES_EACH_FORM) + 1)).startsWith("EventSource Device");
        assertThat(ToolJson.dumps(draft.get("notes"))).contains("The user declined to give System/Name");
        assertThat(world.world.records().system("acme-v1").map(system -> system.get("system_name")).orElse(null))
                .isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void theFormOfEachSourceTypesNamePutAsideIsTheOnlyOneShownAgainWithTheFormsAfterIt() {
        // The forms left include each source type's name where a name for each was chosen and the names weren't given.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.answers.put("System/Name", EACH_SOURCE_TYPE);
        world.sentInstead.put(NAMES_EACH_FORM, "Which names do the products use?");
        final Map<String, Object> args = Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of());

        final Map<String, Object> aside = world.call(tool, args);

        assertThat(ToolJson.dumps(aside.get("notes"))).contains("still unanswered: System/Name for each source type");
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith("EventSource Device"));

        // Called again with the same arguments: the System form isn't, its System/Name chosen; each name is asked.
        world.sentInstead.clear();
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.formsShown.clear();
        world.answers.put("Type another name for db", "Acme DB");
        world.answers.put("Type another name for web", "Acme Web");
        final Map<String, Object> again = world.call(tool, args);
        final List<String> intros = EventSourceForms.intros(world);
        assertThat(intros).noneMatch(intro -> intro.startsWith("EventSource System: "));
        assertThat(intros.getFirst()).startsWith(NAMES_EACH_FORM + ": ");
        assertThat(systemNameEntry((Map<String, Object>) again.get("mapping")))
                .containsEntry("map", Map.of("db", "Acme DB", "web", "Acme Web"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aGroupsOneNameTypedInTheRowIsTheGroupsName() {
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        world.answers.put("Type the group's name", "Acme");

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.PROPOSALS_ARG, Map.of()));

        assertThat(systemNameEntry((Map<String, Object>) draft.get("mapping"))).containsEntry("value", "Acme");
        assertThat(world.world.records().system("acme-v1").orElseThrow()).containsEntry("system_name", "Acme");
    }

    @Test
    void namesEachThatDontFitTheGroupAreAskedAgainOnceWithTheReasonThenRefused() {
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        world.forms = true;
        // A typed name for each that leaves one out (the chat syntax, type=name, still read in the typed box).
        world.answers.put("Type the group's name", "db=Acme DB");

        final String refused = String.valueOf(world.call(tool, Map.of("stream_ids", List.of(7), "build",
                "acme-v1", EventSourceForm.PROPOSALS_ARG, Map.of())).get("error"));

        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource System"))
                .hasSize(2);
        assertThat(world.asked).anySatisfy(intro -> assertThat(intro).contains("Asked again:", "no name for ['web']"));
        assertThat(refused).contains("refused again", "no name for ['web']", EventSourceForm.CHOICES_ARG);
        // Not asked again until the user says something new: the next draft leaves it as drafted.
        world.formsShown.clear();
        final Map<String, Object> next = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));
        assertThat(String.valueOf(world.formsShown)).doesNotContain("title=System/Name,");
        assertThat(ToolJson.dumps(next.get("notes"))).contains("The user declined to give System/Name");
        // Their answer in the chat settles it.
        final Map<String, Object> answered = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                EventSourceForm.CHOICES_ARG, Map.of("System/Name", "db=Acme DB, web=Acme Web")));
        assertThat(ToolJson.dumps(answered.get("mapping"))).contains("Acme Web");
    }

    @Test
    void withoutFormsAGroupsSystemNameRowSaysEachSourceTypesOwnCanBeGiven() {
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));

        assertThat(ToolJson.dumps(draft.get("notes"))).contains("System/Name may be each source type's own",
                "db=<name>, web=<name>", EventSourceForm.CHOICES_ARG);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aGroupsSystemNameArgumentGivenAsJsonTextIsRefusedWithTheTypeNameFormAndAnObjectIsNot() {
        // As with an EventSource suggestion or choice given as JSON, the draft's own system_name given as JSON text is
        // refused with the same hint; an object still names each source type.
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));
        final String hint = "System/Name for each source type is one source \"db=<name>, web=<name>\", not JSON; one "
                            + "name for them all is a plain value.";

        for (final String json : List.of("{\"db\": \"Acme DB\", \"web\": \"Acme Web\"}",
                " [\"Acme DB\", \"Acme Web\"] ")) {
            final Map<String, Object> refused = world.call(tool, Map.of("stream_ids", List.of(7), "build",
                    "acme-v1", "system_name", json, "environment", "Test"));

            assertThat(String.valueOf(refused.get("error"))).as("%s", json).contains("system_name: " + hint);
        }
        // Nothing kept of a refused call.
        assertThat(world.world.records().system("acme-v1")).isEmpty();

        // An object: each source type's name, as before.
        final Map<String, Object> named = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", Map.of("db", "Acme DB", "web", "Acme Web"), "environment", "Test"));
        assertThat(named).doesNotContainKey("error");
        assertThat(systemNameEntry((Map<String, Object>) named.get("mapping"))).containsEntry("field", "source")
                .containsEntry("map", Map.of("db", "Acme DB", "web", "Acme Web"));
    }

    @Test
    void aSystemNameArgumentGivenAsJsonTextIsRefusedAsOnePlainValueWhereThereIsNoGroup() {
        world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes");

        final Map<String, Object> refused = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1", "system_name", "[\"Acme Gateway\"]", "environment", "Test"));

        assertThat(String.valueOf(refused.get("error")))
                .contains("system_name: System/Name is one plain value, not JSON.");
        assertThat(world.world.records().system("acme-v1")).isEmpty();

        // A plain value starting with a bracket that isn't JSON: taken as it is.
        final Map<String, Object> plain = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1", "system_name", "[Acme] Gateway", "environment", "Test"));
        assertThat(plain).doesNotContainKey("error");
        assertThat(ToolJson.dumps(plain.get("mapping"))).contains("[Acme] Gateway");
        assertThat(world.world.records().system("acme-v1")).hasValueSatisfying(system -> assertThat(system)
                .containsEntry("system_name", "[Acme] Gateway"));
    }

    @Test
    void namesPerSourceTypeThatLeaveOneOutOrNameAnotherAreRefused() {
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));

        final String missing = (String) world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", Map.of("db", "Acme DB"))).get("error");
        assertThat(missing).contains("web").contains("each of");
        final String unknown = (String) world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", Map.of("db", "Acme DB", "web", "Acme Web", "mail", "Acme Mail"))).get("error");
        assertThat(unknown).contains("mail").contains("db, web");
        // Nothing kept of a refused call: the right names are taken next.
        assertThat(world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1", "system_name",
                Map.of("db", "Acme DB", "web", "Acme Web")))).doesNotContainKey("error");
    }

    @Test
    void namesPerSourceTypeAreRefusedWhereASourceTypeIsntToldByExactValues() {
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.PATTERN, "^we")));

        final String refused = (String) world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", Map.of("db", "Acme DB", "web", "Acme Web"))).get("error");

        assertThat(refused).contains("web", "one name");
        // Nor offered.
        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1"));
        assertThat(ToolJson.dumps(draft.get("notes"))).doesNotContain("each source type's own")
                .doesNotContain("System/Name may be each source type's own");
    }

    @Test
    @SuppressWarnings("unchecked")
    void oneNameForAGroupOfSourceTypesIsWrittenAsBefore() {
        scopedOverDbAndWeb(List.of(new SourceTypeRows.Row("db", SourceTypeRows.VALUE, "db"),
                new SourceTypeRows.Row("web", SourceTypeRows.VALUE, "web")));

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", "acme-v1",
                "system_name", "Acme"));

        assertThat(systemNameEntry((Map<String, Object>) draft.get("mapping"))).containsEntry("value", "Acme");
    }

    // A build of an aggregated feed (records of db and web, told by 'source') whose scope is both source types,
    // told by these rows.
    private void scopedOverDbAndWeb(final List<SourceTypeRows.Row> rows) {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", dbAndWebLines()), List.of()));
        final Map<String, Object> state = SurveyDoc.merge(null, Map.of("feed", "ACME", "format", "json lines",
                "streams_read", List.of(7L)), Map.of(), 2, "now");
        state.put("source_types", Map.of("field", "source", "scope", Map.of("build", "acme-v1", "source_types",
                List.of("db", "web"), "rows", SourceTypeScope.kept(rows))));
        final String survey = world.inBuild("acme-v1", DocumentationDoc.TYPE, SurveyDoc.docName("ACME")).getUuid();
        world.world.docs.put(survey, DocumentationDoc.builder().uuid(survey).name(SurveyDoc.docName("ACME"))
                .version("v0").data(SurveyDoc.render(state)).build());
    }

    // The first EventSource form shown whose message starts so: its message and fields.
    // How many System forms were shown so far.
    private long systemFormsShown() {
        return EventSourceForms.intros(world).stream()
                .filter(label -> label.startsWith("EventSource System: "))
                .count();
    }

    private String formShown(final String intro) {
        return EventSourceForms.shown(world).lines()
                .filter(line -> line.startsWith(intro))
                .findFirst()
                .orElse("");
    }

    // The index of the first message starting so, or -1.
    private static int indexOf(final List<String> intros, final String start) {
        for (int i = 0; i < intros.size(); i++) {
            if (intros.get(i).startsWith(start)) {
                return i;
            }
        }
        return -1;
    }

    // The mapping's common EventSource/System/Name entry.
    private static Map<String, Object> systemNameEntry(final Map<String, Object> mapping) {
        return JsonValues.maps(mapping.get("common")).stream()
                .filter(entry -> "EventSource/System/Name".equals(entry.get("path")))
                .findFirst()
                .orElseThrow();
    }

    // JSON lines of two source types, told by 'source'.
    private static String dbAndWebLines() {
        final StringBuilder lines = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            lines.append("{\"source\": \"db\", \"time\": \"2026-10-01T10:00:0").append(i)
                    .append("Z\", \"action\": \"select\", \"user\": \"u").append(i).append("\"}\n");
            lines.append("{\"source\": \"").append(i % 2 == 0
                            ? "web"
                            : "www").append("\", \"time\": \"2026-10-01T10:00:0").append(i)
                    .append("Z\", \"action\": \"get\", \"path\": \"/p").append(i).append("\"}\n");
        }
        return lines.toString();
    }

    @Test
    void theSystemTheUserGaveIsKeptForTheBuildAndAnotherIsRefused() {
        // The user answered Test: a later draft must not be given Prod.
        world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes");
        final Map<String, Object> first = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1", "system_name", "Acme Gateway", "environment", "Test"));
        assertThat(ToolJson.dumps(first.get("mapping"))).contains("Acme Gateway").contains("Test");
        assertThat(world.world.records().system("acme-v1")).hasValueSatisfying(system -> assertThat(system)
                .containsEntry("system_name", "Acme Gateway")
                .containsEntry("environment", "Test"));

        final Map<String, Object> other = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1", "environment", "Prod"));
        assertThat((String) other.get("error")).contains("environment Test (not Prod)").contains("user_changed");

        final Map<String, Object> leftOut = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));
        assertThat(ToolJson.dumps(leftOut.get("mapping"))).contains("Acme Gateway").contains("Test")
                .doesNotContain("Prod");
    }

    @Test
    void aSystemTheUserChangedReplacesTheOneKept() {
        world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes");
        world.call(tool, Map.of("samples", Map.of("acme.csv", CSV), "build", "acme-v1",
                "system_name", "Acme Gateway", "environment", "Test"));

        final Map<String, Object> changed = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1", "environment", "Prod", "user_changed", true));

        assertThat(ToolJson.dumps(changed.get("mapping"))).contains("Acme Gateway").contains("Prod");
        assertThat(world.world.records().system("acme-v1")).hasValueSatisfying(system -> assertThat(system)
                .containsEntry("environment", "Prod"));
    }

    @Test
    void aCatalogueStillToConfirmIsConfirmedBeforeTheDraft() {
        // Otherwise the agent drafts with eight kinds still to confirm, then searches its own history.
        notes("proposed", "proposed");

        final Map<String, Object> refused = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat((String) refused.get("error")).startsWith("The catalogue's 1 event type(s) and the catch-all "
                                                             + "for uncatalogued records are still to confirm")
                .contains("catalogue_event_types build=... confirm=true");
    }

    @Test
    void aCatchAllAloneStillToConfirmIsSaidAsOne() {
        // Not the garbled "The catalogue's the catch-all for uncatalogued records are still to confirm".
        notes("confirmed", "proposed");

        final Map<String, Object> refused = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat((String) refused.get("error")).startsWith("The catalogue's catch-all for uncatalogued records is "
                                                             + "still to confirm: call catalogue_event_types");
    }

    @Test
    void aCatalogueWithNoEventTypesYetDoesntHoldTheDraft() {
        // The proposals refused for the JSON cut say to draft with long_values=whole; the draft must not then be
        // refused for the empty catalogue's catch-all, nor the user asked to keep every record as Unknown before any
        // event type is catalogued.
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", \"fields\": [], "
                      + "\"catalogues\": [{\"event_types\": [], \"catch_all\": {\"status\": \"proposed\"}}]}\n-->\n")
                .build());

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat(draft).doesNotContainKey("error").containsKey("mapping");
    }

    @Test
    void aConfirmedCatalogueIsTheDraftsRules() {
        notes("confirmed", "confirmed");

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat(draft).doesNotContainKey("error");
        final List<?> rules = (List<?>) ((Map<?, ?>) draft.get("mapping")).get("events");
        assertThat(ToolJson.dumps(rules)).contains("Authenticate-Logon").contains("\"catch_all\": true");
    }

    @Test
    void aBuildWithNoCatalogueYetIsDraftedFromTheDraftsOwnRules() {
        world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes");

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat(draft).doesNotContainKey("error");
        assertThat(ToolJson.dumps(draft.get("notes"))).contains("No catalogue of event types yet");
    }

    @Test
    void aCatalogueReadingTheItemsInsideRecordsIsDraftedPerItem() {
        // The catalogue reads each alert of a batch as its record (reading for_each, given to catalogue_event_types and
        // kept in the notes); the draft must too, or its rules match nothing.
        final String batches = """
                [{"gateway": "gw1", "alerts": [{"time": "2026-11-19T09:00:00Z", "kind": "malware", "to": "alice"}, \
                {"time": "2026-11-19T09:00:05Z", "kind": "phishing", "to": "bob"}]},
                 {"gateway": "gw2", "alerts": [{"time": "2026-11-19T09:01:00Z", "kind": "malware", "to": "carol"}]}]
                """;
        final String types = "{\"type_id\": \"Alert-Malware\", \"title\": \"Malware\", \"event_detail\": "
                             + "\"Alert\", \"recognised_by\": [{\"when\": [{\"field\": \"kind\", "
                             + "\"equals\": \"malware\"}]}], \"status\": \"confirmed\"}";
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", "
                      + "\"fields\": [], \"catalogues\": [{\"event_types\": [" + types + "], \"catch_all\": "
                      + "{\"status\": \"confirmed\"}, \"confirming\": {\"reading\": {\"input\": \"json\", "
                      + "\"json_layout\": \"array\", \"for_each\": \"alerts\"}}}]}\n-->\n")
                .build());

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("alerts.json", batches),
                "build", "acme-v1"));

        assertThat(draft).doesNotContainKey("error").containsEntry("records", 3);
        final Map<?, ?> mapping = (Map<?, ?>) draft.get("mapping");
        assertThat(mapping.get("for_each")).isEqualTo("alerts");
        assertThat(ToolJson.dumps(draft.get("notes"))).doesNotContain("not in the sample");
        assertThat(ToolJson.dumps(mapping.get("events"))).contains("\"field\": \"kind\", \"equals\": "
                                                                   + "\"malware\"")
                .contains("\"field\": \"gateway\", \"scope\": \"record\"");
    }

    @Test
    void anOldNewListsOldKeyIsAskedOnceForTheBuildAndTheDraftFollowsTheAnswer() {
        // Not by key order alone (Microsoft 365 writes NewValue before OldValue). In a build with forms, asked with the
        // proposal first (the keys' names, else their order); kept for the build, so a redraft isn't asked again.
        final String users = """
                {"CreationTime": "2026-11-01T10:00:00Z", "Operation": "Update user.", "UserId": "jo", \
                "ClientIP": "10.0.0.1", "Workload": "Directory", "event": {"Target": "sam", "ResultStatus": \
                "Success", "ModifiedProperties": [{"Name": "DisplayName", "NewValue": "Sam Taylor", "OldValue": \
                "Sam T"}, {"Name": "JobTitle", "NewValue": "Analyst", "OldValue": ""}]}}
                {"CreationTime": "2026-11-01T10:01:00Z", "Operation": "Update user.", "UserId": "al", \
                "ClientIP": "10.0.0.2", "Workload": "Directory", "event": {"Target": "kate", "ResultStatus": \
                "Success", "ModifiedProperties": [{"Name": "JobTitle", "NewValue": "Lead", "OldValue": "Analyst"}, \
                {"Name": "DisplayName", "NewValue": "Kate Jones", "OldValue": "Kate"}]}}
                {"CreationTime": "2026-11-01T10:02:00Z", "Operation": "Update user.", "UserId": "bo", \
                "ClientIP": "10.0.0.3", "Workload": "Directory", "event": {"Target": "al", "ResultStatus": \
                "Success", "ModifiedProperties": [{"Name": "Department", "NewValue": "Ops", "OldValue": ""}, \
                {"Name": "DisplayName", "NewValue": "Al Smith", "OldValue": "Al"}]}}
                """;
        final String types = "{\"type_id\": \"Update-User\", \"title\": \"Update user\", \"event_detail\": "
                             + "\"Update\", \"recognised_by\": [{\"when\": [{\"field\": \"Operation\", "
                             + "\"equals\": \"Update user.\"}]}], \"status\": \"confirmed\"}";
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", "
                      + "\"fields\": [], \"catalogues\": [{\"event_types\": [" + types + "], \"catch_all\": "
                      + "{\"status\": \"confirmed\"}, \"confirming\": {\"reading\": {\"input\": \"json\", "
                      + "\"json_layout\": \"lines\"}}}]}\n-->\n")
                .build());
        world.forms = true;
        world.answers.put(ChangeSides.QUESTION, "OldValue holds the value before, NewValue the value after");
        world.answers.put(TimeSources.TIME_QUESTION, "When Stroom received the stream (an approximation)");
        world.answers.put(TimeSources.ZONE_QUESTION, "UTC");
        final Map<String, Object> samples = Map.of("users.json", users);

        final Map<String, Object> first = world.call(tool, Map.of("samples", samples, "build", "acme-v1"));

        assertThat(world.asked).anySatisfy(question -> assertThat(question).startsWith(ChangeSides.QUESTION)
                .contains("event.ModifiedProperties", "OldValue or NewValue"));
        // Its item shown first, over /mcp too.
        assertThat(world.shownFirst).anySatisfy(table -> assertThat(table).contains("\"OldValue\": \"Sam T\""));
        // The keys' names propose OldValue, though NewValue comes first in the items: listed first.
        final int asked = world.asked.indexOf(world.asked.stream()
                .filter(question -> question.startsWith(ChangeSides.QUESTION)).findFirst().orElseThrow());
        assertThat(ToolJson.dumps(world.formsShown.get(asked))).contains("[\"OldValue holds the value before, "
                                                                        + "NewValue the value after\", \"NewValue "
                                                                        + "holds the value before, OldValue the "
                                                                        + "value after\"]");
        assertThat(ToolJson.dumps(first.get("change_lists"))).contains("\"old_key\": \"OldValue\", \"new_key\": "
                                                                      + "\"NewValue\", \"by\": \"user\"");
        // The snapshots follow the answer: Before reads OldValue, After NewValue.
        assertThat(ToolJson.dumps(first.get("mapping")))
                .contains("\"path\": \"EventDetail/Update/Before/Object/Data\", \"change\": {\"list\": "
                          + "\"event.ModifiedProperties\", \"name_key\": \"Name\", \"old_key\": \"OldValue\", "
                          + "\"new_key\": \"NewValue\"}");
        assertThat(ToolJson.dumps(first.get("notes"))).contains("takes its old values from OldValue and its new from "
                                                               + "NewValue, as the user said");

        // A redraft in the same build isn't asked.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("samples", samples, "build", "acme-v1"));
        assertThat(world.asked).noneSatisfy(question -> assertThat(question).startsWith(ChangeSides.QUESTION));
        assertThat(ToolJson.dumps(again.get("change_lists"))).contains("\"old_key\": \"OldValue\"");
        assertThat(ToolJson.dumps(again.get("notes"))).contains("as the user said earlier for this build");

        // Another build is asked its own.
        world.call(tool, Map.of("samples", samples, "build", "other-v1"));
        assertThat(world.asked).anySatisfy(question -> assertThat(question).startsWith(ChangeSides.QUESTION));

        // Without forms the same proposal stands (the keys' names), with the note to check it.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.forms = false;
        final Map<String, Object> unasked = world.call(tool, Map.of("samples", samples, "build", "third-v1"));
        assertThat(world.asked).isEmpty();
        assertThat(ToolJson.dumps(unasked.get("change_lists"))).contains("\"old_key\": \"OldValue\", "
                                                                        + "\"new_key\": \"NewValue\", \"by\": "
                                                                        + "\"order\"");
        assertThat(ToolJson.dumps(unasked.get("notes"))).contains("swap old_key and new_key");
    }

    @Test
    void aPlacedGroupsOtherItemKeysAreDataInsideEachItemsElement() {
        // An item's keys no rule reads are Data inside its own element where the schema lets it hold Data. The schema's
        // check is made for a catalogue's notes too, or they are never put inside (a group of the targets' keys at the
        // action element instead).
        final String folders = """
                {"time": "2026-11-01T10:00:00Z", "op": "MailItemsAccessed", "usr": "jo", "event": {"Folders": \
                [{"Id": "AAMk1", "Owner": "jo"}, {"Id": "AAMk2", "Owner": "al"}]}}
                {"time": "2026-11-01T10:01:00Z", "op": "MailItemsAccessed", "usr": "al", "event": {"Folders": \
                [{"Id": "AAMk3", "Owner": "al"}]}}
                """;
        final String types = "{\"type_id\": \"View-MailItems\", \"title\": \"View mail\", \"event_detail\": "
                             + "\"View\", \"recognised_by\": [{\"when\": [{\"field\": \"op\", \"equals\": "
                             + "\"MailItemsAccessed\"}]}], \"placements\": [{\"path\": \"Folder\", \"for_each\": "
                             + "{\"array\": \"event.Folders\"}, \"fields\": [{\"path\": \"Id\", \"field\": \"Id\", "
                             + "\"item\": true}]}], \"status\": \"confirmed\"}";
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", "
                      + "\"fields\": [], \"catalogues\": [{\"event_types\": [" + types + "], \"catch_all\": "
                      + "{\"status\": \"confirmed\"}, \"confirming\": {\"reading\": {\"input\": \"json\", "
                      + "\"json_layout\": \"lines\"}}}]}\n-->\n")
                .build());

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("mail.json", folders),
                "build", "acme-v1"));

        final String mapping = ToolJson.dumps(draft.get("mapping"));
        assertThat(mapping).contains("\"path\": \"Data\", \"data_name\": \"Owner\", \"field\": \"Owner\"")
                .doesNotContain("\"path\": \"EventDetail/View/Data\", \"data_name\": \"event.Folders\"");
    }

    @Test
    void aCatalogueReadingWholeRecordsDraftsWholeRecords() {
        notes("confirmed", "confirmed");

        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));

        assertThat(((Map<?, ?>) draft.get("mapping")).get("for_each")).isNull();
    }

    // The build's source notes: a catalogue of a logon (confirmed) and a logoff (of the status given), told by
    // action, and its catch-all (of the status given).
    private void notes(final String logoff, final String catchAll) {
        final String types = type("Authenticate-Logon", "Logon", "login", "confirmed") + ", "
                             + type("Authenticate-Logoff", "Logoff", "logout", logoff);
        final String uuid = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(uuid, DocumentationDoc.builder().uuid(uuid).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", \"fields\": [], "
                      + "\"catalogues\": [{\"event_types\": [" + types + "], \"catch_all\": {\"status\": \""
                      + catchAll + "\"}}]}\n-->\n")
                .build());
    }

    private static String type(final String typeId, final String action, final String value, final String status) {
        return "{\"type_id\": \"" + typeId + "\", \"title\": \"" + action + "\", \"event_detail\": "
               + "\"Authenticate\", \"action\": \"" + action + "\", \"recognised_by\": [{\"when\": "
               + "[{\"field\": \"action\", \"equals\": \"" + value + "\"}]}], \"status\": \"" + status + "\"}";
    }

    @Test
    void xmlFragmentsAreDraftedInTheNamespaceOfTheirWrapper() {
        // Read in the namespace of the wrapper the environment uses, which need not be records:2: with no wrapper
        // of the environment's own, the standard records:2 one.
        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("events.xml",
                TestSampleProfiling.FRAGMENTS)));

        final Map<?, ?> mapping = (Map<?, ?>) draft.get("mapping");
        assertThat(mapping.get("input")).isEqualTo("xml_fragments");
        assertThat(mapping.get("xml_namespace")).isEqualTo("records:2");
    }

    @Test
    void aSampleThatIsAFilePathIsRefusedWithWhatToSend() {
        final Map<String, Object> refused = world.call(tool, Map.of("samples", List.of("C:\\logs\\acme.csv")));

        assertThat((String) refused.get("error")).contains("path");
    }

    @Test
    void theUserIsAskedOnceWhetherToKeepLongValuesWholeOrCutThemAndTheChoiceIsRecorded() {
        // The user may say "Cut them" in the chat; otherwise nothing keeps it, and every clean step is refused for the
        // JSON parser's Warning, so the build cannot be processed.
        longValues(21L, 25_000);
        world.forms = true;
        world.showsTables = true;
        world.answers.put(LONG_VALUES_QUESTION, "Cut them at 10,000 characters (recommended)");

        final Map<String, Object> cut = world.call(tool, Map.of("stream_ids", List.of(21), "build", "acme-v1"));

        assertThat(cut).doesNotContainKey("error");
        // The form short, the long fields shown in the chat right above it.
        assertThat(world.asked).filteredOn(asked -> asked.startsWith(LONG_VALUES_QUESTION)).singleElement()
                .isEqualTo("Some values are longer than Stroom's JSON parser keeps (10,000 characters; the longest "
                           + "25,000). Keep them whole or cut them? The fields are listed above.");
        assertThat(world.chat).containsSubsequence(
                "table: ### Values longer than Stroom's JSON parser keeps (10,000 characters)",
                "form: Some values are longer than Stroom's JSON parser keeps (10,000 characters; the longest "
                + "25,000). Keep them whole or cut them? The fields are listed above.");
        assertThat(String.valueOf(lastFormBeforeEventSource())).contains(
                "Keep them whole (raise the JSON parser's limit to 50,000 characters)",
                "Cut them at 10,000 characters (recommended)");
        assertThat(world.world.records().longValues("acme-v1")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "cut").containsEntry("longest", 25_000)
                .containsEntry("fields", List.of("body")).containsEntry("how", "form"));
        // Answered: the notes say the choice, not that it is still the user's to make.
        assertThat(String.valueOf(cut.get("notes"))).contains("The user chose to cut them")
                .doesNotContain("is the user's to say", "Ask the user whether");
        assertThat(cut.get("long_values")).asString().contains("choice=cut");

        // Recorded: not asked again.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(21), "build", "acme-v1"));
        assertThat(world.asked).noneMatch(asked -> asked.startsWith(LONG_VALUES_QUESTION));
        assertThat(String.valueOf(again.get("notes"))).contains("The user chose to cut them");

        // Another choice than the user's is refused, unless the user changed their mind.
        assertThat(world.call(tool, Map.of("stream_ids", List.of(21), "build", "acme-v1", "long_values", "whole")))
                .extractingByKey("error").asString().contains("The user chose to cut long values", "user_changed");
        final Map<String, Object> whole = world.call(tool, Map.of("stream_ids", List.of(21), "build", "acme-v1",
                "long_values", "whole", "user_changed", true));
        assertThat(String.valueOf(whole.get("notes"))).contains("The user chose to keep them whole",
                "jsonParser.stringTruncateLength to 50000");
        assertThat(world.world.records().longValues("acme-v1")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "whole").containsEntry("limit", 50_000).containsEntry("how", "given"));
        assertThat(world.asked).noneMatch(asked -> asked.startsWith(LONG_VALUES_QUESTION));
    }

    @Test
    void theLongValuesFormSaysWhatCuttingAHeldFieldLosesAndRecommendsKeepingItWhole() {
        // 'event' holding JSON, cut on some records: the fields read inside it can't be read there, which the form
        // must say.
        final String lines = heldEvent("alice", "login", "ok") + "\n" + heldEvent("bob", "logout", "ok") + "\n"
                             + heldEvent("carol", "login", "p".repeat(12_000)) + "\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(24L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 24", lines), List.of()));
        world.forms = true;
        world.answers.put(LONG_VALUES_QUESTION, "Cut them at 10,000 characters");
        final Map<String, Object> args = Map.of("stream_ids", List.of(24), "build", "acme-v1");

        // A client over /mcp: what cutting loses and the recommendation shown first, the form on the next call.
        final Map<String, Object> shown = world.call(tool, args);
        assertThat(shown).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(shown.get("table"))).contains("| event | 1 | JSON read field by field: cut, it "
                                                                + "can't be read at all on those records, so these "
                                                                + "fail there: the mapped field event.",
                "Recommended: keep them whole");
        assertThat(world.asked).noneMatch(asked -> asked.startsWith(LONG_VALUES_QUESTION));
        world.callId = "2";
        final Map<String, Object> draft = world.call(tool, args);

        assertThat(draft).as("draft: %s", draft).doesNotContainKey("error");
        assertThat(world.asked).filteredOn(asked -> asked.startsWith(LONG_VALUES_QUESTION)).singleElement()
                .asString().endsWith("The fields are listed above.").doesNotContain("Recommended", "'event' (");
        final String form = String.valueOf(lastFormBeforeEventSource());
        assertThat(form.indexOf("Keep them whole")).isLessThan(form.indexOf("Cut them at"));
        // Cut, as the user chose: what fails is kept for the documentation.
        assertThat(world.world.records().longValues("acme-v1")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "cut")
                .extractingByKey("cut_loses").asString().contains("inside 'event' (1 sample record)"));
    }

    @Test
    void binaryDataIsRecommendedLeftOutAndLeftOutItsEntriesWritingItsMediaTypeAndLength() {
        // A long value of binary data (an image's data URI) may be left out, each written as its media type and length;
        // recommended where a long field's values are binary.
        final byte[] bytes = new byte[30_000];
        new Random(1203).nextBytes(bytes);
        final String image = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes);
        final String lines = "{\"time\": \"2026-10-01T10:00:00.000Z\", \"user\": \"bob\", \"url\": \"https://x/a\"}\n"
                             + "{\"time\": \"2026-10-01T10:01:00.000Z\", \"user\": \"carol\", \"url\": \""
                             + image + "\"}\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(25L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 25", lines), List.of()));
        world.forms = true;
        world.showsTables = true;
        world.answers.put(LONG_VALUES_QUESTION, "Leave the binary data out (write each value's media type and length) "
                                                + "(recommended)");

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(25), "build", "acme-v1"));

        assertThat(draft).as("draft: %s", draft).doesNotContainKey("error");
        assertThat(world.asked).filteredOn(asked -> asked.startsWith(LONG_VALUES_QUESTION)).singleElement()
                .asString().contains("or leave the binary data out? The fields are listed above.");
        final String form = String.valueOf(lastFormBeforeEventSource());
        assertThat(form.indexOf("Leave the binary data out")).isLessThan(form.indexOf("Keep them whole"));
        assertThat(world.world.records().longValues("acme-v1")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "leave_out").containsEntry("limit", 90_000)
                .containsEntry("left_out", List.of("url")));
        // The entry reading it writes its media type and length.
        assertThat(String.valueOf(draft.get("mapping"))).contains("field=url, transform=leave_out");
        assertThat(String.valueOf(draft.get("notes"))).contains("The user chose to leave the binary data out",
                "jsonParser.stringTruncateLength to 90000");
        assertThat(LongValues.cutLength(world.world.records(), "acme-v1")).isEqualTo(90_000);
        assertThat(LongValues.accepted(world.world.records(), "acme-v1")).isEmpty();
        assertThat(LongValues.documented(world.world.records(), "acme-v1")).hasValueSatisfying(said ->
                assertThat(said).contains("Binary data longer than the JSON parser's default limit (url) is left out",
                        "[left out: image/png, 6370070 characters]", "Open items"));
    }

    // A JSON line whose event field holds JSON text, as a logger writes it.
    private static String heldEvent(final String user, final String action, final String detail) {
        return JsonUtil.writeValueAsString(Map.of("time", "2026-10-01T10:00:00.000Z", "event",
                JsonUtil.writeValueAsString(Map.of("user", user, "action", action, "detail", detail), false)), false);
    }

    @Test
    void withNoFormTheAgentIsToldToAskAndRecordLongValuesWithTheArgument() {
        longValues(22L, 12_000);

        final Map<String, Object> asked = world.call(tool, Map.of("stream_ids", List.of(22), "build", "acme-v1"));

        assertThat(String.valueOf(asked.get("notes"))).contains("Ask the user whether to keep them whole or cut "
                                                                + "them", "long_values=whole or long_values=cut");
        assertThat(world.world.records().longValues("acme-v1")).isEmpty();

        // The user's answer, passed by the agent.
        final Map<String, Object> cut = world.call(tool, Map.of("stream_ids", List.of(22), "build", "acme-v1",
                "long_values", "cut"));
        assertThat(String.valueOf(cut.get("notes"))).contains("The user chose to cut them");
        assertThat(world.world.records().longValues("acme-v1")).hasValueSatisfying(kept -> assertThat(kept)
                .containsEntry("choice", "cut").containsEntry("how", "given"));

        // Kept with a build, and one of the two choices.
        assertThat(world.call(tool, Map.of("stream_ids", List.of(22), "long_values", "cut")))
                .extractingByKey("error").asString().contains("give build=");
        assertThat(world.call(tool, Map.of("stream_ids", List.of(22), "build", "acme-v1", "long_values", "trim")))
                .extractingByKey("error").asString().contains("long_values is whole", "or leave_out");
    }

    @Test
    void withoutABuildLongValuesAreOnlyNoted() {
        longValues(23L, 12_000);
        world.forms = true;

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(23)));

        assertThat(draft).doesNotContainKey("error");
        assertThat(world.asked).noneMatch(asked -> asked.startsWith(LONG_VALUES_QUESTION));
        assertThat(String.valueOf(draft.get("notes"))).contains("asked in draft_translation_mapping's own form "
                                                                + "(with build=)", "don't ask the user yourself");
    }

    @Test
    void eventTypesGivesOnlyThoseEventTypesRulesFromTheDraftHeldWithoutDraftingAgain() {
        // A draft of 4,845,008 characters, saved and outlined, would otherwise have most of the agent's helper calls
        // spent digging single event types' rules out of the saved file.
        twoEventTypesNoted();
        final Map<String, Object> draft = world.call(tool, Map.of("samples", Map.of("acme.csv", CSV),
                "build", "acme-v1"));
        assertThat(draft).doesNotContainKey("error");
        final Map<String, String> sessionFiles = new LinkedHashMap<>(world.files());
        final Map<String, String> userFiles = new LinkedHashMap<>(world.userFiles());

        // Their TypeId read from a field, each event type is named by its rule's name.
        assertThat(DraftPages.listing(JsonValues.map(draft.get("mapping")))).containsKeys("login", "logout");

        final Map<String, Object> page = world.call(tool, Map.of("build", "acme-v1", "event_types",
                List.of("login"), "stream_ids", List.of(7)));

        assertThat(page).doesNotContainKey("error").doesNotContainKey("mapping");
        final List<Map<String, Object>> rules = JsonValues.maps(page.get("rules"));
        assertThat(rules).isNotEmpty().allSatisfy(rule -> assertThat(DraftPages.typeName(rule)).isEqualTo("login"));
        final int all = JsonValues.maps(((Map<?, ?>) draft.get("mapping")).get("events")).size();
        assertThat(rules.size()).isLessThan(all);
        assertThat(page).containsEntry("event_types", List.of("login"))
                .containsEntry("rules_given", rules.size() + " of the draft's " + all + " rules")
                .containsEntry("common", ((Map<?, ?>) draft.get("mapping")).get("common"))
                .containsEntry("not_used", List.of("stream_ids"));
        assertThat((String) page.get("hint")).contains("nothing drafted or saved again", "changes=");
        // EventSource's elements are the same for every event type, and listed in the draft's own.
        assertThat(JsonValues.mapOrEmpty(page.get("data_placement"))).doesNotContainKey("event_source");
        // Nothing drafted or saved again: no sample read, no file written.
        Mockito.verifyNoInteractions(world.sampleStreamTexts);
        assertThat(world.files()).isEqualTo(sessionFiles);
        assertThat(world.userFiles()).isEqualTo(userFiles);
    }

    @Test
    void eventTypesRefusesANameNoEventTypeHasNamingTheClosest() {
        twoEventTypesNoted();
        world.call(tool, Map.of("samples", Map.of("acme.csv", CSV), "build", "acme-v1"));

        final Map<String, Object> refused = world.call(tool, Map.of("build", "acme-v1", "event_types",
                List.of("logn")));

        assertThat(String.valueOf(refused.get("error"))).contains("No event type 'logn' in the draft of build "
                                                                  + "'acme-v1'; closest: login");
    }

    @Test
    void eventTypesRefusesWhereNoDraftIsHeld() {
        final Map<String, Object> refused = world.call(tool, Map.of("build", "acme-v2", "event_types",
                List.of("Logon")));

        assertThat(String.valueOf(refused.get("error"))).contains("No draft is held for build 'acme-v2': draft "
                                                                  + "first (draft_translation_mapping without "
                                                                  + "event_types).");
    }

    // Source notes of build acme-v1 cataloguing CSV's two actions, each its own event type.
    private void twoEventTypesNoted() {
        final String notes = world.inBuild("acme-v1", DocumentationDoc.TYPE, "Acme - Source notes").getUuid();
        world.world.docs.put(notes, DocumentationDoc.builder().uuid(notes).name("Acme - Source notes").version("v0")
                .data("# Acme source notes\n\n<!-- stroom-mcp source notes\n{\"source\": \"Acme\", \"fields\": [], "
                      + "\"events\": [{\"event\": \"login\", \"description\": \"A user logged in\", "
                      + "\"event_detail\": \"Authenticate\", \"type_id\": \"Logon\", \"field\": \"action\", "
                      + "\"value\": \"login\", \"action\": \"Logon\"}, {\"event\": \"logout\", "
                      + "\"description\": \"A user logged out\", \"event_detail\": \"Authenticate\", "
                      + "\"type_id\": \"Logoff\", \"field\": \"action\", \"value\": \"logout\", "
                      + "\"action\": \"Logoff\"}]}\n-->\n")
                .build());
    }

    // JSON lines in the stream, the second record's body that long.
    private void longValues(final long streamId, final int length) {
        final String lines = "{\"time\": \"2026-10-01T10:00:00.000Z\", \"user\": \"bob\", \"body\": \"short\"}\n"
                             + "{\"time\": \"2026-10-01T10:01:00.000Z\", \"user\": \"carol\", \"body\": \""
                             + "x".repeat(length) + "\"}\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(streamId))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream " + streamId, lines), List.of()));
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

    // A sample stream of times with no zone or offset.
    private void localTimes(final long streamId) {
        final String local = "time,user,action\n2026-10-01 10:00:00,bob,login\n2026-10-01 10:04:00,carol,logout\n";
        Mockito.when(world.sampleStreamTexts.read(List.of(streamId))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream " + streamId, local), List.of()));
    }

    // The last form shown but the EventSource form, which the draft asks after its other forms.
    private Map<String, Object> lastFormBeforeEventSource() {
        for (int i = world.formsShown.size() - 1; i >= 0; i--) {
            if (!world.labelled.get(i).startsWith(EventSourceForms.FORM)) {
                return world.formsShown.get(i);
            }
        }
        throw new AssertionError("no form but the EventSource form was shown");
    }
}
