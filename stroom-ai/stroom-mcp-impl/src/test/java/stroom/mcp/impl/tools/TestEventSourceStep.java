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
import stroom.ai.impl.tools.ToolCall;
import stroom.ai.impl.tools.ToolSession;
import stroom.ai.impl.tools.UserQuestions;
import stroom.ai.impl.tools.draft.DraftMapping;
import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.generation.XsltGenerator;
import stroom.ai.impl.tools.sample.SurveyDoc;
import stroom.documentation.shared.DocumentationDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// draft_translation_mapping's EventSource values: the sample parts' headers, the agent's matching, one form, and
/// the answers kept with the build (decided by the user 2026-12-11).
class TestEventSourceStep {

    private static final String BUILD = "web-v1";
    // The start of the Device row's typed box's title where it asks a fallback.
    private static final String DEVICE_FALLBACK = "Type the host name for where the chosen source is empty";
    private static final String RECORDS = """
            {"time": "2026-10-01T10:00:00Z", "host": "web01", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "host": "web02", "user": "bob", "action": "logout"}
            """;

    // Records one of which leaves its host empty.
    private static final String GAPS = """
            {"time": "2026-10-01T10:00:00Z", "host": "web01", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "host": "web02", "user": "bob", "action": "logout"}
            {"time": "2026-10-01T10:02:00Z", "host": "", "user": "carol", "action": "login"}
            """;
    // Records one of which leaves its host empty, the others holding the same one.
    private static final String SAME_HOST = """
            {"time": "2026-10-01T10:00:00Z", "host": "gw01", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "host": "gw01", "user": "bob", "action": "logout"}
            {"time": "2026-10-01T10:02:00Z", "host": "", "user": "carol", "action": "login"}
            """;
    // Records naming their environment in a field the draft doesn't map (seen in Haiku eval 154).
    private static final String ENV_FIELD = """
            {"time": "2026-10-01T10:00:00Z", "host": "web01", "env": "Staging", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "host": "web02", "env": "Staging", "user": "bob", "action": "logout"}
            """;
    // Records naming no host.
    private static final String NO_HOST = """
            {"time": "2026-10-01T10:00:00Z", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "user": "bob", "action": "logout"}
            """;

    private final TranslationWorld world = new TranslationWorld();
    private final DraftTranslationMappingTool tool = world.draftTool();

    @BeforeEach
    void sample() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", RECORDS), List.of()));
        final Map<String, String> first = new LinkedHashMap<>();
        first.put("Feed", "WEB");
        first.put("Environment", "Production");
        first.put("Generator", "logstash");
        first.put("Hostname", "web01");
        first.put("MySecurityClassification", "OFFICIAL");
        final Map<String, String> second = new LinkedHashMap<>();
        second.put("Environment", "Test");
        second.put("Generator", "logstash");
        second.put("MySecurityClassification", "OFFICIAL");
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(first, second));
        Mockito.when(world.sampleStreamTexts.read(List.of(9L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 9", ENV_FIELD), List.of()));
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(9L))).thenReturn(List.of(first, second));
    }

    @Test
    void theHeadersAreGivenForTheAgentToMatchBeforeAnyForm() {
        world.forms = true;

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD));

        assertThat(JsonValues.maps(draft.get("meta_headers"))).extracting(header -> header.get("name"))
                .containsExactly("Environment", "Generator", "Hostname", "MySecurityClassification");
        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains(EventSourceForm.HEADERS_ARG, EventSourceForm.MATCHING_HINT));
        // No form until the agent has matched them; nor the draft's own asks for System/Name and a Device.
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        assertThat(JsonValues.strings(draft.get("notes"))).noneSatisfy(note -> assertThat(note)
                .startsWith("Ask the user for EventSource/System/Name"));
    }

    @Test
    void inStroomsChatTheOptionalValuesTableIsShownRightAboveTheirFormInTheSameCall() {
        // Decided by the user 2026-12-16 (seen in chats 220 and 223: the agent given a table to show ended its turn
        // before calling again for its form): no needs_showing in the chat, the table right above the last form,
        // shown once though the chat makes the call again with each form's answer.
        world.forms = true;
        world.sessionKind = ToolSession.Kind.CHAT;
        world.sessionId = "42";
        world.showsTables = true;
        world.waitsForUser = true;
        world.answers.put("Type another name", "Web shop");
        listHeaders();
        final Map<String, Object> args = Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of());

        Map<String, Object> draft = null;
        for (int call = 0; call < 10 && draft == null; call++) {
            try {
                draft = world.call(tool, args);
            } catch (final AiChatRunManager.WaitingForUserException e) {
                // The chat makes the call again once the user has answered.
            }
        }

        assertThat(draft).isNotNull().doesNotContainEntry("status", "needs_showing");
        assertThat(world.chat).filteredOn(said -> said.startsWith("table: ")).containsExactly(
                "table: What the sample shows of the required EventSource values:",
                "table: Optional EventSource values found (the schema doesn't require them):");
        // The required values' sources right above their first form (decided by the user 2026-12-17).
        assertThat(world.chat.get(world.chat.indexOf("table: What the sample shows of the required EventSource "
                                                     + "values:") + 1)).startsWith("form: Choose where each required");
        final int table = world.chat.indexOf("table: Optional EventSource values found (the schema doesn't require "
                                             + "them):");
        assertThat(world.chat.get(table + 1)).startsWith("form: " + EventSourceForm.OPTIONAL_INTRO);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.OPTIONAL_DECIDED).orElseThrow())
                .isEqualTo(Map.of("System/Classification/Text", EventSourceAnswers.ACCEPTED));
    }

    @Test
    void oneFormAsksEachRequiredElementOnceTheOptionalOnesInATableAndARedraftReusesTheAnswers() {
        world.forms = true;
        world.answers.put("Type another name", "Web shop");
        listHeaders();
        // No suggestions of the agent's ({}): the user types System/Name.
        final Map<String, Object> args = Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of());

        // The optional values found (the classification header) are shown in the chat first, the draft stopping
        // there (decided by the user 2026-12-14).
        final Map<String, Object> showing = world.callOnce(tool, args);
        assertThat(showing).containsEntry("status", "needs_showing");
        assertThat(String.valueOf(showing.get("table"))).contains("| EventSource element | From | Sample values | "
                                                                  + "Filled in |",
                "| System/Classification/Text | header 'MySecurityClassification' | OFFICIAL | 2 of 2 parts |");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);

        // The same call again: the form, the required elements its rows, the optional ones one question.
        final Map<String, Object> draft = world.call(tool, args);
        // One form a group, one after another in the call, then the optional values' (decided by the user
        // 2026-12-14).
        assertThat(EventSourceForms.intros(world)).extracting(intro -> intro.substring(0, intro.indexOf(':')))
                .containsExactly("EventSource System", "EventSource Generator",
                        "EventSource Device", "EventSource optional values");
        // Each form titled for its card in the chat (decided by the user 2026-12-17, from chat 232).
        assertThat(world.formsShown).extracting(form -> String.valueOf(form.get(UserQuestions.FORM_TITLE)))
                .filteredOn(title -> title.startsWith(EventSourceForms.FORM))
                .containsExactly("EventSource System", "EventSource Generator",
                        "EventSource Device", "EventSource optional values");
        final String shown = EventSourceForms.shown(world);
        // The host field fills every record: Device/HostName's own question in the Device set.
        assertThat(shown).contains("title=Environment", "Header 'Environment' (2 values, e.g. "
                                                         + "Production)", "title=Device/HostName,",
                "Record field 'host', else header 'Hostname'",
                "Header 'Hostname': web01, in 1 of 2 parts", "title=Generator",
                "title=Optional values", "Accept all 1", EventSourceForm.LEAVE_ALL, EventSourceForm.CHANGE_SOME)
                // Not a row of its own, and no Markdown in forms.
                .doesNotContain("Header 'MySecurityClassification'", "**", "|---")
                // Carried by every part: no fallback asked for it (decided by the user 2026-12-17).
                .doesNotContain("No value where it is missing");
        final Map<String, Object> mapping = JsonValues.mapOrEmpty(draft.get("mapping"));
        assertThat(JsonValues.maps(mapping.get("common"))).contains(
                Map.of("path", "EventSource/System/Name", "value", "Web shop"),
                Map.of("path", "EventSource/System/Environment", "meta", "Environment"),
                // The same value in every part, proposed as the fallback and taken.
                Map.of("path", "EventSource/Generator", "meta", "Generator", "default", "logstash"),
                Map.of("path", "EventSource/Device/HostName", "field", "host", "meta_fallback", List.of("Hostname")),
                // Accepted with the rest.
                Map.of("path", "EventSource/System/Classification/Text", "meta", "MySecurityClassification"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow())
                .asString().contains("System/Environment=meta:Environment", "System/Name=Web shop");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.OPTIONAL_DECIDED).orElseThrow())
                .isEqualTo(Map.of("System/Classification/Text", EventSourceAnswers.ACCEPTED));
        assertThat(world.world.records().system(BUILD).orElseThrow()).containsEntry("system_name", "Web shop");
        assertThat(JsonValues.strings(draft.get("notes")))
                .noneSatisfy(note -> assertThat(note).startsWith("EventSource values for the user to settle"))
                .noneSatisfy(note -> assertThat(note).startsWith(DraftMapping.NO_HOST_NOTE));

        // Asked once: a redraft takes the answers and the matching kept with the build.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD));
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        assertThat(again).doesNotContainKey("meta_headers").doesNotContainKey("status");
        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(again.get("mapping")).get("common")))
                .contains(Map.of("path", "EventSource/System/Environment", "meta", "Environment"),
                        Map.of("path", "EventSource/System/Classification/Text", "meta",
                                "MySecurityClassification"));
    }

    @Test
    void anOptionalValuesHeaderSomePartsLackAsksAFallbackWrittenWhereItIsMissingAndNotMapped() {
        // Seen in chat 238: System/Classification/Text from a header missing from 1 of 15 parts, and 151 of one
        // stream's 515 events had no classification. Decided by the user 2026-12-17: the optional values' form asks
        // a fallback for a source some parts or records lack, typed or none (the element left out there, as before).
        classifiedSample(16L);
        world.forms = true;
        world.answers.put("Type another name", "Web shop");
        world.answers.put("System/Classification/Text", "Type a value for where it is missing");
        world.answers.put("Value where it is missing", "UNCLASSIFIED");
        listHeaders(16L);
        final Map<String, Object> args = new LinkedHashMap<>();
        args.put("stream_ids", List.of(16));
        args.put("build", BUILD);
        args.put(EventSourceForm.HEADERS_ARG, matching());
        args.put(EventSourceForm.PROPOSALS_ARG, Map.of());
        args.put(EventSourceStandard.ARG, Map.of("System/Classification/Text", Map.of("OFFICIAL",
                List.of("Official"))));

        assertThat(world.callOnce(tool, args)).containsEntry("status", "needs_showing");
        final Map<String, Object> draft = world.call(tool, args);

        // One question more in the optional values' form, short, its gap said in the table shown first.
        assertThat(EventSourceForms.shown(world)).contains("title=System/Classification/Text",
                "No value where it is missing", "Type a value for where it is missing");
        // Written where the header is missing, after the standardised map, which doesn't take it.
        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(draft.get("mapping")).get("common"))).contains(Map.of(
                "path", "EventSource/System/Classification/Text", "meta", "MySecurityClassification",
                "map", Map.of("Official", "OFFICIAL"), "keep_unmapped", true, "default", "UNCLASSIFIED"));
    }

    @Test
    void anOptionalValuesFallbackLeftAsNoneLeavesTheElementOutWhereItIsMissing() {
        classifiedSample(17L);
        world.forms = true;
        world.answers.put("Type another name", "Web shop");
        listHeaders(17L);
        final Map<String, Object> args = Map.of("stream_ids", List.of(17), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of());

        world.callOnce(tool, args);
        final Map<String, Object> draft = world.call(tool, args);

        assertThat(EventSourceForms.shown(world)).contains("No value where it is missing");
        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(draft.get("mapping")).get("common"))).contains(Map.of(
                "path", "EventSource/System/Classification/Text", "meta", "MySecurityClassification"));
    }

    // A stream of three parts, the classification header written two ways and missing from the last.
    private void classifiedSample(final long stream) {
        Mockito.when(world.sampleStreamTexts.read(List.of(stream))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream " + stream, RECORDS), List.of()));
        final List<Map<String, String>> parts = new ArrayList<>();
        for (final String classification : Arrays.asList("OFFICIAL", "Official", null)) {
            final Map<String, String> part = new LinkedHashMap<>();
            part.put("Environment", "Production");
            part.put("Generator", "logstash");
            part.put("Hostname", "web01");
            if (classification != null) {
                part.put("MySecurityClassification", classification);
            }
            parts.add(part);
        }
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(stream))).thenReturn(parts);
    }

    @Test
    void withoutFormsTheNotesSayWhatToAskAndTheChoicesArgumentAnswersThem() {
        listHeaders();
        final Map<String, Object> asked = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching()));

        assertThat(JsonValues.strings(asked.get("notes"))).anySatisfy(note -> assertThat(note)
                .startsWith("EventSource values for the user to settle")
                .contains("System/Environment: Header 'Environment'", EventSourceForm.CHOICES_ARG));

        final Map<String, Object> choices = new LinkedHashMap<>();
        choices.put("System/Name", "Web shop");
        choices.put("System/Environment", "meta:Environment|Production");
        choices.put("Generator", "meta:Generator");
        choices.put("Device/HostName", "field:host|meta:Hostname");
        choices.put("System/Classification/Text", "meta:MySecurityClassification");
        final Map<String, Object> answered = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.CHOICES_ARG, choices));

        assertThat(JsonValues.strings(answered.get("notes")))
                .noneSatisfy(note -> assertThat(note).startsWith("EventSource values for the user to settle"));
        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(answered.get("mapping")).get("common"))).contains(
                Map.of("path", "EventSource/System/Environment", "meta", "Environment", "default", "Production"));
        // The fallback is the build's Environment, as the save's guard and the feed's registry read it.
        assertThat(world.world.records().system(BUILD).orElseThrow()).containsEntry("environment", "Production");
        assertThat(JsonValues.maps(answered.get(EventSourceForm.KEPT_KEY))).contains(Map.of("element",
                "System/Environment", "from", "header 'Environment', else 'Production'"));
    }

    @Test
    void choicesGivenBeforeTheHeadersAreMatchedAreKept() {
        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.CHOICES_ARG, Map.of("System/Name", "Web shop")));

        assertThat(draft).containsKey("meta_headers");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow())
                .isEqualTo(Map.of("System/Name", "Web shop"));
    }

    @Test
    void theBuildsSourceTypeFieldIsNeverAHeaderToMatch() {
        // Decided by the user 2026-12-15: the header naming the source types is no EventSource value; named in any
        // case.
        world.sourceTypeField(BUILD, "WEB", "meta:mysecurityclassification");

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD));

        assertThat(JsonValues.maps(draft.get("meta_headers"))).extracting(header -> header.get("name"))
                .containsExactly("Environment", "Generator", "Hostname");
    }

    @Test
    void theHeadersAreListedFromEveryStreamTheBuildsSurveyReadNotOnlyThoseDrafted() {
        // Seen in chat 229, decided by the user 2026-12-16: the draft was given the fewest surveyed streams covering
        // every kind (one of five), so meta_headers missed the other streams' header values.
        final String survey = world.inBuild(BUILD, DocumentationDoc.TYPE, SurveyDoc.docName("WEB")).getUuid();
        final Map<String, Object> state = Map.of("feed", "WEB", "format", "json lines", "streams_read", List.of(7, 8),
                "surveys", List.of(), "shapes", Map.of());
        world.world.docs.put(survey, ((DocumentationDoc) world.world.docs.get(survey)).copy()
                .data(SurveyDoc.render(state)).build());
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(8L))).thenReturn(List.of(Map.of("Feed", "WEB",
                "Environment", "Staging", "Generator", "logstash")));
        world.forms = true;

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD));

        final Map<String, Object> environment = JsonValues.maps(draft.get("meta_headers")).stream()
                .filter(header -> "Environment".equals(header.get("name")))
                .findFirst()
                .orElseThrow();
        assertThat(JsonValues.maps(environment.get("values"))).extracting(value -> value.get("value"))
                .containsExactly("Production", "Test", "Staging");
        assertThat(environment).containsEntry("parts", 3).containsEntry("of", 3);
        // The records are still read from the streams drafted only.
        Mockito.verify(world.sampleStreamTexts, Mockito.never()).read(List.of(8L));

        // The Environment row's header option counts the other stream's part too.
        world.answers.put("Environment", "Header 'Environment'");
        shownThenCalled(Map.of("stream_ids", List.of(7), "build", BUILD, EventSourceForm.HEADERS_ARG, matching(),
                EventSourceForm.PROPOSALS_ARG, Map.of()));
        assertThat(EventSourceForms.shown(world)).contains("Header 'Environment' (3 values, e.g. Production)");
        // Each value's parts are said in the table shown before the form (decided by the user 2026-12-17).
        assertThat(EventSourceForm.sourcesTable(List.of())).isEmpty();
    }

    @Test
    void aSampleWhoseOnlyHeaderIsTheSourceTypeFieldListsNone() {
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(Map.of("Feed", "WEB",
                "Roles", "File Server"), Map.of("Roles", "DNS Server")));
        world.sourceTypeField(BUILD, "WEB", "meta:Roles");

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD));

        assertThat(draft).as(String.valueOf(draft)).doesNotContainKey("meta_headers");
    }

    @Test
    void aRedraftWithOnlyChoicesStillHoldsTheFormsForTheHeaders() {
        // Decided by the user 2026-12-15 (Haiku eval 154): event_source_choices never stands for the headers' answer.
        world.forms = true;
        listHeaders();

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.CHOICES_ARG, Map.of("System/Environment", "meta:Environment", "Device/HostName",
                        "field:host|meta:Hostname")));

        assertThat(JsonValues.maps(draft.get("meta_headers"))).extracting(header -> header.get("name"))
                .containsExactly("Environment", "Generator", "Hostname", "MySecurityClassification");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
    }

    @Test
    void standardisedValuesAreOfferedInTheSameFormsWrittenAsProposedOrAsReadAndWrittenAsAMap() {
        // Decided by the user 2026-12-17 (chat 234): one value written several ways, standardised as the user
        // confirms, every other value written as read.
        standardSample();
        world.forms = true;
        world.answers.put("Type another name", "Web shop");
        listHeaders(11L);
        final Map<String, Object> args = Map.of("stream_ids", List.of(11), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of("Environment", "System/Environment", "Org", "System/Organisation"),
                EventSourceForm.PROPOSALS_ARG, Map.of(),
                EventSourceStandard.ARG, Map.of("System/Environment", Map.of("Production", List.of("Prod")),
                        "System/Organisation", Map.of("Contoso Ltd", List.of("Contoso Limited"))));

        final Map<String, Object> showing = world.callOnce(tool, args);
        assertThat(String.valueOf(showing.get("table"))).contains(
                "| EventSource element | From | Sample values | Filled in | Written as |",
                "| Contoso Ltd, Contoso Limited | 2 of 2 parts | Contoso Ltd |");
        final Map<String, Object> draft = world.call(tool, args);

        assertThat(EventSourceForms.shown(world)).contains(
                "Header 'Environment' (2 values, e.g. Production)" + EventSourceStandard.STANDARDISED,
                "Header 'Environment' (2 values, e.g. Production)" + EventSourceStandard.AS_READ)
                .doesNotContain("written as");
        // What the standardised option writes is in the table shown before the form, for a client over /mcp too.
        assertThat(String.valueOf(showing.get("table"))).contains("| System/Environment | Header 'Environment', "
                                                                  + "standardised | Production (2 parts) |");
        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(draft.get("mapping")).get("common"))).contains(
                Map.of("path", "EventSource/System/Environment", "meta", "Environment",
                        "map", Map.of("Prod", "Production"), "keep_unmapped", true),
                Map.of("path", "EventSource/System/Organisation", "meta", "Org",
                        "map", Map.of("Contoso Limited", "Contoso Ltd"), "keep_unmapped", true));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=" + EventSourceForm.WRITTEN
                          + "{\"Prod\": \"Production\"}|meta:Environment");
    }

    @Test
    void aStandardisedVariantTheSampleNeverHoldsIsRefusedAndForgotten() {
        standardSample();
        listHeaders(11L);
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("stream_ids", List.of(11), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of("Environment", "System/Environment"),
                EventSourceForm.PROPOSALS_ARG, Map.of(),
                EventSourceStandard.ARG, Map.of("System/Environment", Map.of("Production", List.of("Prd")))));

        assertThat(String.valueOf(world.call(tool, args).get("error")))
                .contains("'Prd' is not a value the sample holds for it (it holds 'Production', 'Prod')");

        args.remove(EventSourceStandard.ARG);
        assertThat(world.call(tool, args)).doesNotContainKey("error");
    }

    // Stream 11: two parts writing their environment and organisation each its own way.
    private void standardSample() {
        Mockito.when(world.sampleStreamTexts.read(List.of(11L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 11", RECORDS), List.of()));
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(11L))).thenReturn(List.of(
                Map.of("Environment", "Production", "Org", "Contoso Ltd"),
                Map.of("Environment", "Prod", "Org", "Contoso Limited")));
    }

    @Test
    void aMatchingNamingAHeaderNoPartCarriesOrAnElementNoHeaderCanFillIsRefused() {
        listHeaders();
        assertThat(String.valueOf(world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of("RemoteHost", "Device/HostName"))).get("error")))
                .contains("no sample part carries");
        assertThat(String.valueOf(world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of("Environment", "System/Tags"))).get("error")))
                .contains("not an EventSource element");
        assertThat(String.valueOf(world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, "Environment")).get("error"))).contains("is an object");
    }

    @Test
    void anElementOneRecordFieldFillsIsUsedAndNamedNotAsked() {
        listHeaders();
        world.forms = true;

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of(), "system_name", "Web shop", "environment", "Prod",
                "source_name", "Web shop app", EventSourceForm.PROPOSALS_ARG, Map.of()));

        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                .isEqualTo("EventSource values from the records: Device/HostName from 'host'."));
        // Only the System/Name, Environment and Generator, the draft's own and not the user's, are asked.
        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("title=Generator", "'Web shop app' (proposed)", "'Web shop' (suggested)")
                .doesNotContain("title=Device/HostName", "fallback");
    }

    @Test
    void aRequiredElementSomeSampledRecordsLeaveEmptyIsAskedItsFallbackInTheSameRow() {
        // Decided by the user 2026-12-13: the fallback is asked at the draft, beside its source, where the sample
        // shows the source isn't always filled; nothing proposes one here, so it is asked plainly.
        world.forms = true;

        final Map<String, Object> draft = draft(GAPS, Map.of());

        final String shown = EventSourceForms.shown(world);
        // Filled in most records: a question of its own in the set of Device's values (decided by the user
        // 2026-12-14), the fallback beside the field, needed as the field is empty in some records (decided by the
        // user 2026-12-16).
        assertThat(shown).contains("title=Device/HostName,", "Record field 'host'", "title=" + DEVICE_FALLBACK,
                Consent.AT_LEAST_ONE + "=Device",
                Consent.LEAVE_OUT_KEY + "=" + Consent.LEAVE_OUT)
                .doesNotContain("Record field 'host', else", "sampled records");
        // One row: the source and its fallback together, the typed box shown for the field too.
        assertThat(shown.split("title=Device/HostName", -1)).hasSize(2);
        assertThat(shown).contains("options=[" + EventSourceForm.OTHER + ", Record field 'host'], required_for=["
                                   + EventSourceForm.OTHER + ", Record field 'host']");
        // The user took the field and typed its fallback, as the form requires.
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("Device/HostName=field:host|" + TranslationWorld.TYPED_BY_DEFAULT);
        assertThat(common(draft)).anySatisfy(entry -> assertThat(entry).containsEntry("path",
                "EventSource/Device/HostName").containsEntry("field", "host"));
    }

    @Test
    void aValueTheSameInEverySampledRecordThatHoldsOneIsProposedAsTheFallback() {
        world.forms = true;

        final Map<String, Object> draft = draft(SAME_HOST, Map.of());

        final String shown = EventSourceForms.shown(world);
        // Proposed, never applied unshown: the user takes it here.
        assertThat(shown).contains("Record field 'host', else 'gw01' (proposed)", "Record field 'host'");
        assertThat(common(draft)).contains(Map.of("path", "EventSource/Device/HostName", "field", "host", "default",
                "gw01"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("Device/HostName=field:host|gw01");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.FALLBACKS).orElseThrow())
                .isEqualTo(Map.of("Device/HostName", "gw01"));
    }

    @Test
    void aFallbackTypedInTheRowGoesWithTheSourceChosen() {
        world.forms = true;
        world.answers.put(DEVICE_FALLBACK, "gw-unknown");

        final Map<String, Object> draft = draft(SAME_HOST, Map.of());

        // The typed fallback replaces the proposed one.
        assertThat(common(draft)).contains(Map.of("path", "EventSource/Device/HostName", "field", "host", "default",
                "gw-unknown"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.FALLBACKS).orElseThrow())
                .isEqualTo(Map.of("Device/HostName", "gw-unknown"));
    }

    @Test
    void aHeaderIsAlwaysAskedItsFallbackAsPartsCanDiffer() {
        listHeaders();
        world.forms = true;

        final Map<String, Object> args = Map.of("stream_ids", List.of(7), "build", BUILD, EventSourceForm.HEADERS_ARG,
                matching(), EventSourceForm.PROPOSALS_ARG, Map.of());
        assertThat(world.callOnce(tool, args)).containsEntry("status", "needs_showing");
        world.call(tool, args);

        final String shown = EventSourceForms.shown(world);
        // Every part carries Environment, yet a later part may not.
        assertThat(shown).contains("title=Type the environment for where the chosen source is empty, or another "
                                   + "environment",
                // The same value in every part that carries it: proposed.
                "Header 'Generator', else 'logstash' (proposed)");
    }

    @Test
    void withoutFormsTheChatNoteAsksEachFallbackWithItsSourceInOneQuestion() {
        final Map<String, Object> asked = draft(SAME_HOST, Map.of());

        assertThat(JsonValues.strings(asked.get("notes"))).anySatisfy(note -> assertThat(note)
                .startsWith("EventSource values for the user to settle")
                .contains("Device/HostName: Record field 'host', else 'gw01' (proposed) or Record field 'host'",
                        "a fallback is asked, as record field 'host' is empty in 1 of 3 sampled records",
                        "\"field:host|gw01\"", "\"field:host|<fallback>\"", EventSourceForm.CHOICES_ARG));

        final Map<String, Object> answered = draft(SAME_HOST, Map.of(EventSourceForm.CHOICES_ARG, Map.of(
                "System/Name", "Web shop", "Device/HostName", "field:host|gw-unknown", "Generator",
                "Web shop app")));

        assertThat(JsonValues.strings(answered.get("notes")))
                .noneSatisfy(note -> assertThat(note).startsWith("EventSource values for the user to settle"));
        assertThat(common(answered)).contains(Map.of("path", "EventSource/Device/HostName", "field", "host",
                "default", "gw-unknown"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.FALLBACKS).orElseThrow())
                .isEqualTo(Map.of("Device/HostName", "gw-unknown"));
    }

    @Test
    void aRecordFieldGivenAsAPlainValueFallbackIsRefused() {
        // Kept from 2026-12-13: a record field doesn't fill the records where it is empty, so it is no plain-value
        // fallback; a source with a fallback (field:host|value) is fine.
        final Map<String, Object> refused = draft(SAME_HOST, Map.of(EventSourceForm.CHOICES_ARG, Map.of(
                "Device/HostName", "field:host|user")));

        assertThat(String.valueOf(refused.get("error"))).as("%s", refused).contains("Device/HostName",
                "'user' is a record field", "field:host|field:user");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY)).isEmpty();
    }

    // The draft of the records given, with the user's System/Name and Environment, and the arguments given.
    @Test
    void aChatAnswerNamingAFieldWithSpacesIsWrittenAsTheToolsNameIt() {
        // Asked by the user 2026-12-13: a JSON key or CSV heading with spaces in it, or at its ends, given in the
        // chat syntax: the field is named with its white space normalised, as the records are read (the XSLT reads
        // the key normalised).
        final String json = """
                {"time": "2026-10-01T10:00:00Z", "Host Name": "web01", " Pad Name ": "p1", "user": "alice", \
                "action": "login"}
                {"time": "2026-10-01T10:01:00Z", "Host Name": "", " Pad Name ": "", "user": "bob", "action": "logout"}
                """;
        final String csv = """
                time,Host Name, Pad Name ,user,action
                2026-10-01T10:00:00Z,web01,p1,alice,login
                2026-10-01T10:01:00Z,,,bob,logout
                """;
        final Map<String, String> expected = new LinkedHashMap<>();
        expected.put(json + "Host Name", "Host Name");
        expected.put(json + "Pad Name", "Pad Name");
        expected.put(csv + "Host Name", "Host Name");
        expected.put(csv + "Pad Name", "Pad Name");
        expected.forEach((given, field) -> {
            final String records = given.startsWith("{")
                    ? json
                    : csv;
            final String name = given.substring(records.length());

            final Map<String, Object> answered = draft(records, Map.of(EventSourceForm.CHOICES_ARG, Map.of(
                    "Device/HostName", "field:" + name + "|unknown", "Generator", "Web shop app")));

            assertThat(answered).as("%s", answered).doesNotContainKey("error");
            assertThat(common(answered)).as(given).contains(Map.of("path", "EventSource/Device/HostName", "field",
                    field, "default", "unknown"));
        });
    }

    @Test
    void aQuotedChatAnswerNamesAFieldHoldingTheSeparatorWrittenToTheMappingAndRead() {
        // Decided by the user 2026-12-13: field:"a|b"|x names the field a|b, with the fallback x.
        final String json = """
                {"time": "2026-10-01T10:00:00Z", "host|name": "web01", "user": "alice", "action": "login"}
                {"time": "2026-10-01T10:01:00Z", "host|name": "", "user": "bob", "action": "logout"}
                """;

        final Map<String, Object> answered = draft(json, Map.of(EventSourceForm.CHOICES_ARG, Map.of(
                "Device/HostName", "field:\"host|name\"|unknown", "Generator", "Web shop app")));

        assertThat(answered).as("%s", answered).doesNotContainKey("error");
        assertThat(common(answered)).contains(Map.of("path", "EventSource/Device/HostName", "field", "host|name",
                "default", "unknown"));
        final XsltGenerator.Generated generated = XsltGenerator.generate(TranslationMapping.fromJson(
                JsonValues.mapOrEmpty(answered.get("mapping"))), TranslationWorld.SCHEMA, "4.1.0");
        assertThat(generated.xslt()).as("%s", generated.problems()).contains("*[normalize-space(@key)='host|name']");
    }

    private Map<String, Object> draft(final String records, final Map<String, Object> more) {
        Mockito.when(world.sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", records), List.of()));
        // No suggestions of the agent's ({}), so the forms follow at once.
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("stream_ids", List.of(8), "build", BUILD,
                "system_name", "Web shop", "environment", "Prod", "source_name", "Web shop app",
                EventSourceForm.PROPOSALS_ARG, Map.of()));
        args.putAll(more);
        return world.call(tool, args);
    }

    private static List<Map<String, Object>> common(final Map<String, Object> draft) {
        return JsonValues.maps(JsonValues.mapOrEmpty(draft.get("mapping")).get("common"));
    }

    @Test
    void aProposalBeforeTheDraftListedTheHeadersIsRefusedOnceWithThem() {
        // Seen in eval case 154: Haiku read the headers itself and proposed on its first draft, never seeing the
        // candidates or the matching hint, and left MySecurityClassification unmatched.
        world.forms = true;
        final Map<String, Object> early = Map.of("Environment", "System/Environment", "Generator", "Generator");

        final String refused = String.valueOf(world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, early)).get("error"));

        assertThat(refused).contains(EventSourceForm.HEADERS_ARG + " came before", "MySecurityClassification",
                "OFFICIAL", "System/Classification/Text", EventSourceForm.MATCHING_HINT);
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);

        // Refused once: the proposal given again is taken, and the form follows (the optional values' table first).
        final Map<String, Object> taken = shownThenCalled(Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of()));
        assertThat(taken).doesNotContainKey("error").doesNotContainKey("meta_headers");
        assertThat(world.labelled).anyMatch(EventSourceForms.ANY);
    }

    @Test
    void aProposalAfterTheDraftListedTheHeadersIsTaken() {
        final Map<String, Object> listed = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD));
        assertThat(listed).containsKey("meta_headers");

        assertThat(world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD, EventSourceForm.HEADERS_ARG,
                matching()))).doesNotContainKey("error");
    }

    @Test
    void aDeclinedDraftFormIsKeptAndNotAskedAgainUntilTheUserSaysSomethingNew() {
        // Decided by the user 2026-12-12: kept with the build, as the save keeps it; the draft goes on.
        listHeaders();
        world.forms = true;
        final ChatTalk talk = new ChatTalk();
        world.chatPlace = talk;
        world.declined.add(EventSourceForms.FORM);

        final Map<String, Object> declined = shownThenCalled(Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of()));

        assertThat(declined).doesNotContainKey("error");
        assertThat(JsonValues.strings(declined.get("notes"))).anySatisfy(note -> assertThat(note)
                .startsWith("The user declined to give System/Name").contains("left as drafted"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.DECLINED)).isPresent();

        // Drafted again with nothing new from the user: not asked.
        talk.agentReplies();
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD));
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);

        // The user speaks: asked again.
        talk.userAsks();
        world.declined.clear();
        world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD));
        assertThat(world.labelled).anyMatch(EventSourceForms.ANY);
    }

    @Test
    void theAgentIsAskedForSuggestionsForEveryRequiredRowAndAnUnmappedRecordFieldItSuggestsIsOffered() {
        // Seen in Haiku eval 154: Environment had a header to offer, so the agent was never asked for its
        // suggestions, and the records' env field (Staging), which the draft didn't map, was never offered. Decided by
        // the user 2026-12-14: the suggestions are asked for every required row, still once a build.
        listHeaders(9L);
        world.forms = true;

        final Map<String, Object> wanting = world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching()));

        assertThat(JsonValues.strings(wanting.get(EventSourceStep.WANTED_KEY))).containsExactly("System/Name",
                "System/Environment", "Generator", "Device");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);

        final Map<String, Object> proposals = new LinkedHashMap<>();
        proposals.put("System/Name", "Web shop");
        proposals.put("System/Environment", List.of(Map.of("source", "field:env", "why", "the records name it")));
        world.answers.put("Environment", "Record field 'env'");
        final Map<String, Object> draft = shownThenCalled(Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, proposals));

        final String shown = EventSourceForms.shown(world);
        // Offered as from the records, after the header's own options.
        assertThat(shown).contains("title=Record field 'env', description=the records name it, "
                                   + "x-stroom-source=records");
        final String environment = shown.substring(shown.indexOf("title=Environment"));
        assertThat(environment.indexOf("Header 'Environment'")).isNotNegative()
                .isLessThan(environment.indexOf("Record field 'env'"));
        assertThat(common(draft)).contains(Map.of("path", "EventSource/System/Environment", "field", "env"));

        // Asked once a build: a redraft with nothing new asks the agent no more.
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD));
        assertThat(again).doesNotContainKey(EventSourceStep.WANTED_KEY);
    }

    @Test
    void theSuggestionsNoteAsksForAlternativesEachWithWhatItRestsOn() {
        // Seen in chat 225: System/Name and Environment were each offered one constant, where the agent's own forms
        // had offered 2-3 alternatives with reasons citing the evidence. Decided by the user 2026-12-16: the note asks
        // for alternatives where the data don't settle an element, each why saying what it rests on, and for record
        // fields or headers that vary per record.
        listHeaders(9L);
        world.forms = true;

        final Map<String, Object> wanting = world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching()));

        assertThat(JsonValues.strings(wanting.get("notes"))).anySatisfy(note -> assertThat(note)
                .startsWith("Suggest values for System/Name")
                .contains("Where the data don't settle an element, give 2-3 alternatives (e.g. Production and Test), "
                          + "each why saying what it rests on (the sample, the feed's name, an existing translation, "
                          + "the records' fields)")
                .contains("a record field or header whose value varies per record, mapped or not, as field:<name> "
                          + "or meta:<Header>"));
        assertThat(String.valueOf(JsonValues.mapOrEmpty(wanting.get("next")).get("do")))
                .contains("2-3 alternatives with reasons where the data don't settle one");
        // Decided by the user 2026-12-17 (chat 236): case and punctuation differences count as one value written
        // several ways, as abbreviations do; the agent proposes, the user confirms.
        assertThat(JsonValues.strings(wanting.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains("(in case or punctuation, e.g. Contoso Ltd, CONTOSO LTD, Contoso Ltd., or abbreviated, e.g. "
                          + "Contoso Limited), also give " + EventSourceStandard.ARG));
    }

    @Test
    void nextAsksForStandardisedValuesWhereAHeaderHoldsSeveralValues() {
        // Seen in chat 237: meta_headers listed Organisation as Contoso Ltd (14 parts) and Contoso Limited (1), the
        // note said to give event_source_standard mid-paragraph, and next asked only for suggestions: none was given.
        // Decided by the user 2026-12-17: next says it too, where a header or field holds two values or more; the
        // agent, not the server, tells which are one value written several ways.
        world.forms = true;

        final Map<String, Object> listed = world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD));

        assertThat(listed).containsKey("meta_headers").containsKey(EventSourceStep.WANTED_KEY);
        final Map<String, Object> next = JsonValues.mapOrEmpty(listed.get("next"));
        assertThat(String.valueOf(next.get("do"))).contains("Check header 'Environment' for one value written several "
                                                           + "ways (case, punctuation, abbreviation) and give "
                                                           + EventSourceStandard.ARG + " for each")
                .doesNotContain("Generator'", "Production", "Test");
        assertThat(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(next.get("call")).get("arguments")))
                .containsEntry(EventSourceStandard.ARG, "<for each value written several ways: {\"<element>\": "
                                                        + "{\"<written as>\": [\"<value read>\", ...]}}>");
    }

    @Test
    void theSourcesCheckedForOneValueWrittenSeveralWaysAreThoseHoldingAFewValues() {
        // The headers and the record fields read by the rows and the optional values, holding 2 to MOST_VALUES values.
        final EventSourceHeaders.Headers headers = new EventSourceHeaders.Headers(List.of(
                new EventSourceHeaders.Header("Organisation", Map.of("Contoso Ltd", 14, "Contoso Limited", 1), 15),
                new EventSourceHeaders.Header("Generator", Map.of("logstash", 15), 15)), 15);
        final EventSourceForm.Row row = new EventSourceForm.Row("System/Environment", List.of(
                new EventSourceForm.Option("Record field 'env'", new EventSourceForm.Answer("env", null, null)),
                new EventSourceForm.Option("Record field 'host'", new EventSourceForm.Answer("host", null, null)),
                new EventSourceForm.Option("Record field 'one'", new EventSourceForm.Answer("one", null, null))),
                "Type the environment");
        final EventSourceForm.Extra tenant = new EventSourceForm.Extra("System/Organisation",
                new EventSourceForm.Answer("tenant", null, null), true);
        final Map<String, List<String>> values = Map.of(
                "env", Arrays.asList("Prod", "PROD", null),
                "host", List.of("a", "b", "c", "d", "e", "f"),
                "one", List.of("x", "x", "x"),
                "tenant", List.of("Contoso", "contoso", "Contoso"),
                "unread", List.of("p", "q"));

        assertThat(EventSourceStep.severalValued(headers, List.of(row), List.of(tenant),
                field -> Optional.ofNullable(values.get(field))))
                .containsExactly("header 'Organisation'", "record field 'env'", "record field 'tenant'");
        assertThat(EventSourceStep.severalValued(new EventSourceHeaders.Headers(List.of(), 0), List.of(), List.of(),
                EventSourceForm.SampleFill.NONE)).isEmpty();
    }

    @Test
    void nextAsksForNoStandardisedValuesWhereEveryHeaderAndFieldHoldsOneValue() {
        oneValueHeaders(14L, NO_HOST);
        world.forms = true;

        final Map<String, Object> listed = world.call(tool, Map.of("stream_ids", List.of(14), "build", BUILD));

        assertThat(listed).containsKey(EventSourceStep.WANTED_KEY);
        final Map<String, Object> next = JsonValues.mapOrEmpty(listed.get("next"));
        assertThat(String.valueOf(next.get("do"))).startsWith("Suggest values for")
                .doesNotContain("written several ways", EventSourceStandard.ARG);
        assertThat(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(next.get("call")).get("arguments")))
                .doesNotContainKey(EventSourceStandard.ARG);
    }

    // A stream of the records given, its two parts carrying one value of each header.
    private void oneValueHeaders(final long stream, final String records) {
        Mockito.when(world.sampleStreamTexts.read(List.of(stream))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream " + stream, records), List.of()));
        final Map<String, String> part = new LinkedHashMap<>();
        part.put("Environment", "Production");
        part.put("Generator", "logstash");
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(stream))).thenReturn(List.of(part, part));
    }

    @Test
    void theSuggestionsNoteSaysWhatGeneratorIsWhereItIsWanted() {
        // Seen in chat 230: Haiku suggested the Generator "Azure Audit Translation" ("Name of this translation"), the
        // agent told nowhere what Generator is. Decided by the user 2026-12-16: one short line where it is wanted.
        listHeaders(9L);
        world.forms = true;

        final Map<String, Object> wanting = world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching()));

        assertThat(JsonValues.strings(wanting.get(EventSourceStep.WANTED_KEY))).contains("Generator");
        assertThat(JsonValues.strings(wanting.get("notes"))).anySatisfy(note -> assertThat(note)
                .startsWith("Suggest values for")
                .contains("Generator is the software that wrote or forwarded the records (an agent, collector or "
                          + "API), never this translation, its pipeline or Stroom; a header naming such software "
                          + "may be one."));
    }

    @Test
    void severalSuggestionsForAnElementAreOfferedInTheirOrderEachWithItsReason() {
        // Decided by the user 2026-12-16: alternatives are shown as options of their own, in the agent's order, each
        // with its why as the option's note (a guard: nothing caps or merges them).
        listHeaders(9L);
        world.forms = true;
        world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD, EventSourceForm.HEADERS_ARG, matching()));

        final Map<String, Object> proposals = new LinkedHashMap<>();
        proposals.put("System/Environment", List.of(
                Map.of("source", "Production", "why", "the feed's name ends PROD"),
                Map.of("source", "Test", "why", "the sample domain is contoso.example"),
                Map.of("source", "field:env", "why", "the records name it")));
        world.answers.put("Environment", "'Test' (suggested)");
        shownThenCalled(Map.of("stream_ids", List.of(9), "build", BUILD, EventSourceForm.HEADERS_ARG, matching(),
                EventSourceForm.PROPOSALS_ARG, proposals));

        final String shown = EventSourceForms.shown(world);
        final String environment = shown.substring(shown.indexOf("title=Environment"));
        final int production = environment.indexOf("title='Production' (suggested), description=the feed's name ends "
                                                   + "PROD");
        final int test = environment.indexOf("title='Test' (suggested), description=the sample domain is "
                                             + "contoso.example");
        final int field = environment.indexOf("title=Record field 'env', description=the records name it");
        assertThat(production).isNotNegative();
        assertThat(test).isGreaterThan(production);
        assertThat(field).isGreaterThan(test);
    }

    @Test
    void whileSuggestionsAreWantedTheNoteAndNextPointAtTheRedraftNotTheUser() {
        // Seen in chat 222: asked for its suggestions, the agent asked the user System/Name, Environment, Generator
        // and Device itself (ask_user), so the server's forms never ran. Decided by the user 2026-12-15: the note
        // says never to, and next is the redraft with the suggestions, not build_translation_xslt.
        listHeaders(9L);
        world.forms = true;

        final Map<String, Object> wanting = world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching()));

        assertThat(JsonValues.strings(wanting.get(EventSourceStep.WANTED_KEY))).isNotEmpty();
        assertThat(JsonValues.strings(wanting.get("notes"))).anySatisfy(note -> assertThat(note)
                .startsWith("Suggest values for System/Name")
                .contains("the server's forms then ask the user them: never ask the user these yourself, by "
                          + "ask_user or in the chat"));
        final Map<String, Object> next = JsonValues.mapOrEmpty(wanting.get("next"));
        final Map<String, Object> call = JsonValues.mapOrEmpty(next.get("call"));
        assertThat(call).containsEntry("tool", DraftTranslationMappingTool.NAME);
        assertThat(JsonValues.mapOrEmpty(call.get("arguments"))).containsEntry("build", BUILD)
                .containsEntry("stream_ids", List.of(9))
                .containsEntry(EventSourceForm.HEADERS_ARG, matching())
                .containsKey(EventSourceForm.PROPOSALS_ARG);
        assertThat(String.valueOf(next.get("then"))).contains("EventSource forms ask the user these values");
        assertThat(wanting).containsEntry("done", false);
        assertThat(String.valueOf(wanting.get("hint"))).contains("First draft again with "
                                                                 + EventSourceForm.PROPOSALS_ARG);

        // Answered: next is the plan's again.
        world.answers.put("Environment", "Header 'Environment'");
        final Map<String, Object> answered = shownThenCalled(Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of()));
        assertThat(answered).doesNotContainKey(EventSourceStep.WANTED_KEY);
        assertThat(JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(answered.get("next")).get("call")).get("tool"))
                .isNotEqualTo(DraftTranslationMappingTool.NAME);
        assertThat(String.valueOf(answered.get("hint"))).doesNotContain("First draft again");
    }

    @Test
    void theRedraftNextKeepsThePlansStepAndTheHeadersFirst() {
        final Map<String, Object> planCall = new LinkedHashMap<>();
        planCall.put("tool", "build_translation_xslt");
        planCall.put("arguments", Map.of("build", BUILD));
        final Map<String, Object> planNext = new LinkedHashMap<>();
        planNext.put("step", "translated");
        planNext.put("do", "Build the translation");
        planNext.put("call", planCall);
        planNext.put("progress", "3 of 9");
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("meta_headers", List.of(Map.of("name", "Environment")));
        result.put(EventSourceStep.WANTED_KEY, List.of("System/Name", "Device"));
        result.put("hint", "The user chose event-logging 4.1.0. Decide what the notes ask, then "
                           + "build_translation_xslt.");
        result.put("next", planNext);
        final String sample = "x".repeat(500);
        final ToolCall call = new ToolCall("1",
                DraftTranslationMappingTool.NAME, "{\"build\": \"" + BUILD + "\", \"sample\": \"" + sample + "\"}");

        final Map<String, Object> out = EventSourceStep.withRedraftNext(call, result);

        final Map<String, Object> next = JsonValues.mapOrEmpty(out.get("next"));
        assertThat(next).containsEntry("step", "translated").containsEntry("progress", "3 of 9");
        assertThat(String.valueOf(next.get("then"))).contains("then build_translation_xslt");
        final Map<String, Object> arguments = JsonValues.mapOrEmpty(JsonValues.mapOrEmpty(next.get("call"))
                .get("arguments"));
        // The long sample not repeated; the headers to match asked before the suggestions.
        assertThat(arguments).containsEntry("build", BUILD).containsEntry("sample", EventSourceStep.AS_IN_THIS_CALL);
        assertThat(List.copyOf(arguments.keySet())).containsSubsequence(EventSourceForm.HEADERS_ARG,
                EventSourceForm.PROPOSALS_ARG);
        // After what the user settled, before what to decide and save.
        assertThat(String.valueOf(out.get("hint"))).startsWith("The user chose event-logging 4.1.0. First draft again")
                .endsWith("build_translation_xslt.");

        // Nothing wanted: unchanged.
        result.remove(EventSourceStep.WANTED_KEY);
        assertThat(EventSourceStep.withRedraftNext(call, result)).isSameAs(result);
    }

    @Test
    void aSuggestedRecordFieldNoSampledRecordFillsIsRefused() {
        listHeaders(9L);

        final Map<String, Object> refused = world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG,
                Map.of("System/Environment", "field:environment_name")));

        assertThat(String.valueOf(refused.get("error"))).contains(EventSourceForm.PROPOSALS_ARG
                                                                  + " for System/Environment",
                "'environment_name' is filled in none of the 2 sampled records");
    }

    @Test
    void aSystemNameTheAgentPassesIsSuggestedInTheSystemFormNotSettledUnasked() {
        // Decided by the user 2026-12-14: the draft's system_name is the agent's word, not the user's: offered first
        // (the form's default), tagged as suggested, for the user to confirm or change.
        world.forms = true;

        final Map<String, Object> draft = draft(RECORDS, Map.of(EventSourceForm.PROPOSALS_ARG, Map.of()));

        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("title=System/Name", "default='Web shop' (suggested)",
                "{const='Web shop' (suggested), title='Web shop' (suggested), x-stroom-source=suggested, "
                + "x-stroom-value=Web shop}");
        // The user took it: written and kept as theirs.
        assertThat(common(draft)).contains(Map.of("path", "EventSource/System/Name", "value", "Web shop"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Name=Web shop");

        // The user's answer settles it: a redraft given the same name asks no more.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        draft(RECORDS, Map.of());
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith("EventSource System"));
    }

    @Test
    void aNameTheUserTypesOverTheSuggestedOneIsTheBuildsAndTheAgentsIsThenRefused() {
        world.forms = true;
        world.answers.put("Type another name", "Web shop EU");

        final Map<String, Object> draft = draft(RECORDS, Map.of(EventSourceForm.PROPOSALS_ARG, Map.of()));

        assertThat(common(draft)).contains(Map.of("path", "EventSource/System/Name", "value", "Web shop EU"));
        assertThat(world.world.records().system(BUILD).orElseThrow()).containsEntry("system_name", "Web shop EU");
        // The agent's name given again is not the user's.
        assertThat(String.valueOf(draft(RECORDS, Map.of()).get("error"))).contains(
                "system_name Web shop EU (not Web shop)");
    }

    @Test
    void aPlaceholderSystemNameIsNoSuggestion() {
        world.forms = true;
        world.answers.put("Type another name", "Web shop");

        final Map<String, Object> draft = draft(RECORDS, Map.of("system_name", "TODO the system's name",
                EventSourceForm.PROPOSALS_ARG, Map.of()));

        final String shown = EventSourceForms.shown(world);
        // The System/Name row offers nothing but a typed value; the Environment given is the agent's, suggested.
        assertThat(shown).contains("title=System/Name, description=The name of the system these events come from. "
                                   + "Nothing in the data says, so type it., default=" + EventSourceForm.OTHER)
                .doesNotContain("TODO");
        assertThat(common(draft)).contains(Map.of("path", "EventSource/System/Name", "value", "Web shop"));
    }

    @Test
    void aDeviceNothingFillsOffersOneAnotherValueAndAChoiceOfWhichValueItIs() {
        // Seen in eval 56: the Device question listed a "Type a value for Device/..." option per value (five).
        // Decided by the user 2026-12-14: one "Another value", which shows a choice of which value beside the typed
        // box.
        world.forms = true;
        world.answers.put("Device", EventSourceForm.OTHER);
        world.answers.put("Which Device value", "Device/Name");
        world.answers.put("Type the value", "Office 365");

        final Map<String, Object> draft = draft(NO_HOST, Map.of(EventSourceForm.PROPOSALS_ARG, Map.of()));

        final String shown = EventSourceForms.shown(world);
        assertThat(shown).doesNotContain("Type a value for").contains(
                "default=Device/HostName, oneOf=[{const=Device/HostName, title=HostName}",
                "{const=Device/Name, title=Name}",
                "x-stroom-typed-for={field=a1, options=[" + EventSourceForm.OTHER + "], required_for=["
                + EventSourceForm.OTHER + "]}");
        assertThat(common(draft)).contains(Map.of("path", "EventSource/Device/Name", "value", "Office 365"))
                .noneMatch(entry -> "EventSource/Device/HostName".equals(entry.get("path")));
    }

    @Test
    void theAgentsDeviceSuggestionTheSameAsAHostNameTabsOwnOptionAddsNoDeviceQuestion() {
        // Seen in chat 230: the Device form had a Device/HostName tab offering header LoggingHostname, and a Device
        // tab whose only option of its own was the agent's "Device/HostName: Header 'LoggingHostname'". Decided by the
        // user 2026-12-16: the suggestion giving the same answer as the element's own tab is dropped, and a Device
        // question left with nothing of its own is not shown.
        hostnameInEveryPart();
        world.forms = true;

        draftOfHostnameParts(Map.of("Device", List.of(Map.of("source", "meta:Hostname", "why", "the host header"))));

        final String device = deviceForm();
        assertThat(device).contains("title=Device/HostName,", "Header 'Hostname'")
                .doesNotContain("title=Device,", "Device/HostName: Header 'Hostname'");
    }

    @Test
    void theAgentsDeviceSuggestionOtherThanTheTabsOwnStillHasADeviceQuestion() {
        hostnameInEveryPart();
        world.forms = true;

        draftOfHostnameParts(Map.of("Device", List.of(
                Map.of("source", "meta:Hostname", "why", "the host header"),
                Map.of("source", "Office 365", "why", "a cloud service"))));

        final String device = deviceForm();
        assertThat(device).contains("title=Device/HostName,", "title=Device,", "'Office 365' (suggested)");
        // The suggestion the same as the tab's own option is still dropped from the Device question.
        assertThat(device).doesNotContain("Device/HostName: Header 'Hostname'");
    }

    @Test
    void everyDeviceQuestionLeftOutIsStillRefusedWhereTheDuplicateSuggestionIsDropped() {
        hostnameInEveryPart();
        world.forms = true;
        world.answers.put("Device/HostName", Consent.LEAVE_OUT);

        draftOfHostnameParts(Map.of("Device", List.of(Map.of("source", "meta:Hostname", "why", "the host header"))));

        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource Device: "))
                .hasSize(2)
                .last()
                .asString()
                .contains("Device: at least one of its values is required");
    }

    @Test
    void aHeaderMatchedToADeviceLocationStillAsksTheDeviceForm() {
        // Seen in Haiku eval 156 (2026-12-16): the Location header matched to Device/Location/Site, no Device value
        // that identifies the device in the data, and the agent's Device suggestions given, yet no Device form was
        // shown and the draft still reported Device as required. Decided by the user 2026-12-16: a Device value
        // other than the set's own children (a Location's, a Classification's) never counts as its value.
        Mockito.when(world.sampleStreamTexts.read(List.of(12L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 12", NO_HOST), List.of()));
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(12L))).thenReturn(List.of(
                Map.of("Feed", "WEB", "Location", "Sydney"), Map.of("Feed", "WEB", "Location", "Sydney")));
        listHeaders(12L);
        world.forms = true;

        final Map<String, Object> args = Map.of("stream_ids", List.of(12), "build", BUILD, "system_name", "Web shop",
                "environment", "Prod", "source_name", "Web shop app",
                EventSourceForm.HEADERS_ARG, Map.of("Location", "Device/Location/Site"),
                EventSourceForm.PROPOSALS_ARG, Map.of("Device", List.of(
                        Map.of("source", "Office 365", "why", "a cloud service with no host"))));
        // The optional values' table (the Location header's) shown first, then the forms.
        assertThat(world.call(tool, args)).containsEntry("status", "needs_showing");
        world.call(tool, args);

        assertThat(deviceForm()).contains("title=Device,", "'Office 365' (suggested)");
    }

    @Test
    void theAgentsOtherSuggestionForAHostNameWithItsOwnQuestionIsAnOptionThereNotADeviceQuestion() {
        // Seen in chat 231: two questions both writing Device/HostName, the Device question's "Device/HostName:
        // 'Microsoft 365' (suggested)" beside the Device/HostName tab of the header, so both were answered. Decided by
        // the user 2026-12-16: a suggestion for an element with a question of its own is one more option there.
        hostnameInEveryPart();
        world.forms = true;

        draftOfHostnameParts(Map.of("Device/HostName", List.of(Map.of("source", "web-gateway", "why",
                "the gateway's name"))));

        final String device = deviceForm();
        assertThat(device).contains("title=Device/HostName,", "Header 'Hostname'", "'web-gateway' (suggested)")
                .doesNotContain("title=Device,", "Device/HostName: 'web-gateway'");
        // After the data's own option.
        assertThat(device.indexOf("'web-gateway' (suggested)")).isGreaterThan(device.indexOf("Header 'Hostname'"));
    }

    @Test
    void anUnnamedRecordFieldDeviceSuggestionIsAnOptionOfTheHostNamesOwnQuestion() {
        // A field: or meta: Device suggestion naming no element stays at Device/HostName (decided by the user
        // 2026-12-16), so it joins that element's own question.
        hostnameInEveryPart();
        world.forms = true;

        draftOfHostnameParts(Map.of("Device", List.of(Map.of("source", "field:user", "why", "the user's host"))));

        assertThat(deviceForm()).contains("title=Device/HostName,", "Record field 'user'")
                .doesNotContain("title=Device,", "Device/HostName: Record field 'user'");
    }

    @Test
    void anUnnamedPlainValueDeviceSuggestionIsADeviceName() {
        // Seen in chat 231: "Microsoft 365", given for Device naming no element, was placed at Device/HostName though
        // the agent's reason said Device/Name. Decided by the user 2026-12-16: a plain value naming no element is a
        // Device/Name.
        hostnameInEveryPart();
        world.forms = true;

        draftOfHostnameParts(Map.of("Device", List.of(Map.of("source", "Microsoft 365", "why",
                "a cloud service with no host"))));

        assertThat(deviceForm()).contains("title=Device/HostName,", "title=Device,",
                "Device/Name: 'Microsoft 365' (suggested)").doesNotContain("Device/HostName: 'Microsoft 365'");
    }

    // Records naming no host, in parts that each carry a Hostname header (stream 11).
    private void hostnameInEveryPart() {
        Mockito.when(world.sampleStreamTexts.read(List.of(11L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 11", NO_HOST), List.of()));
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(11L))).thenReturn(List.of(
                Map.of("Feed", "WEB", "Hostname", "web01"), Map.of("Feed", "WEB", "Hostname", "web02")));
        listHeaders(11L);
    }

    // The draft of stream 11, the Hostname header matched to Device/HostName, with the agent's suggestions given.
    private void draftOfHostnameParts(final Map<String, Object> proposals) {
        world.call(tool, Map.of("stream_ids", List.of(11), "build", BUILD, "system_name", "Web shop",
                "environment", "Prod", "source_name", "Web shop app",
                EventSourceForm.HEADERS_ARG, Map.of("Hostname", "Device/HostName"),
                EventSourceForm.PROPOSALS_ARG, proposals));
    }

    // The first Device form shown: its message and fields.
    private String deviceForm() {
        return EventSourceForms.shown(world).lines()
                .filter(line -> line.startsWith("EventSource Device: "))
                .findFirst()
                .orElse("");
    }

    @Test
    void choicesGivenBeforeAnyFormArePreselectedInTheRequiredFormsNotSettledUnasked() {
        // Seen in Haiku eval 154: the agent's own choices, given with its suggestions before any form, were taken as
        // settled, so the System, Generator and Device forms were never shown and the records' env field never
        // offered. Decided by the user 2026-12-16: they are pre-selected (first) in the forms, which are still shown.
        listHeaders(9L);
        world.forms = true;
        world.answers.put("Environment", "Record field 'env'");

        final Map<String, Object> draft = shownThenCalled(Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG,
                Map.of("System/Environment", List.of(Map.of("source", "field:env", "why", "the records name it"))),
                EventSourceForm.CHOICES_ARG, agentsChoices()));

        assertThat(EventSourceForms.intros(world)).extracting(intro -> intro.substring(0, intro.indexOf(':')))
                .contains("EventSource System", "EventSource Generator", "EventSource Device");
        final String shown = EventSourceForms.shown(world);
        // Each choice first (the form's default), as the agent's other suggestions read; one the same as an option of
        // the row's own moved first, not repeated.
        assertThat(shown).contains("default='Web shop' (suggested)",
                "default=Header 'Environment', else 'Production'", "default='Acme agent' (suggested)",
                "default=Record field 'host'", "title=Record field 'env'");
        assertThat(shown.split("title=Record field 'host', x-stroom-source", -1)).hasSize(2);
        // The user's answers are the build's: the Environment they changed, the rest they confirmed.
        assertThat(common(draft)).contains(Map.of("path", "EventSource/System/Environment", "field", "env"),
                Map.of("path", "EventSource/System/Name", "value", "Web shop"),
                Map.of("path", "EventSource/Generator", "value", "Acme agent"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=field:env").doesNotContain("Production");
    }

    @Test
    void choicesGivenWhereNoFormCanBeShownAreSettled() {
        listHeaders(9L);

        final Map<String, Object> draft = world.call(tool, Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of(),
                EventSourceForm.CHOICES_ARG, agentsChoices()));

        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        assertThat(common(draft)).contains(Map.of("path", "EventSource/System/Environment", "meta", "Environment",
                "default", "Production"), Map.of("path", "EventSource/Generator", "value", "Acme agent"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("Generator=Acme agent", "System/Environment=meta:Environment|Production");
    }

    @Test
    void aChoiceGivenAfterItsFormWasDeclinedIsSettled() {
        listHeaders(9L);
        world.forms = true;
        final ChatTalk talk = new ChatTalk();
        world.chatPlace = talk;
        world.declined.add("EventSource Generator");
        final Map<String, Object> args = Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of());
        shownThenCalled(args);
        assertThat(EventSourceForms.intros(world)).anyMatch(intro -> intro.startsWith("EventSource Generator"));

        // The user says in the chat what it is: the agent's choice now is their answer.
        talk.userAsks();
        world.declined.clear();
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> answered = new LinkedHashMap<>(args);
        answered.put(EventSourceForm.CHOICES_ARG, Map.of("Generator", "Acme agent"));
        final Map<String, Object> draft = shownThenCalled(answered);

        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith("EventSource Generator"));
        assertThat(common(draft)).contains(Map.of("path", "EventSource/Generator", "value", "Acme agent"));
    }

    @Test
    void aChoiceGivenAfterItsFormWasPutAsideIsSettledTheSameChoiceRepeatedStillPreselected() {
        listHeaders(9L);
        world.forms = true;
        world.sentInstead.put("EventSource Generator", "What is a generator?");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("stream_ids", List.of(9), "build", BUILD,
                EventSourceForm.HEADERS_ARG, matching(), EventSourceForm.PROPOSALS_ARG, Map.of(),
                EventSourceForm.CHOICES_ARG, Map.of("Generator", "Acme agent")));
        shownThenCalled(args);
        assertThat(EventSourceForms.shown(world)).contains("default='Acme agent' (suggested)");

        // Called again with the same arguments, as the note says: the agent's choice is still only pre-selected.
        world.sentInstead.clear();
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.formsShown.clear();
        world.answers.put("Generator", "Header 'Generator': logstash");
        final Map<String, Object> again = shownThenCalled(args);
        assertThat(EventSourceForms.shown(world)).contains("default='Acme agent' (suggested)");
        assertThat(common(again)).anySatisfy(entry -> assertThat(entry)
                .containsEntry("path", "EventSource/Generator").containsEntry("meta", "Generator"));

        // A choice other than the one pre-selected, after the form was put aside: the user's word in the chat.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        args.put(EventSourceForm.CHOICES_ARG, Map.of("Generator", "Acme gateway"));
        final Map<String, Object> changed = shownThenCalled(args);
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith("EventSource Generator"));
        assertThat(common(changed)).contains(Map.of("path", "EventSource/Generator", "value", "Acme gateway"));
    }

    @Test
    void aChoiceForAValueOneRecordFieldFillsIsAskedTheSameAsTheDraftNot() {
        // The host field fills every record, so Device is not asked; the agent's other value for it is still put to
        // the user (decided by the user 2026-12-16), the record field beside it.
        world.forms = true;

        final Map<String, Object> draft = draft(RECORDS, Map.of(EventSourceForm.CHOICES_ARG,
                Map.of("Device/HostName", "web-gateway")));

        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("title=Device", "default='web-gateway' (suggested)", "Record field 'host'");
        assertThat(common(draft)).contains(Map.of("path", "EventSource/Device/HostName", "value", "web-gateway"));

        // The same as the draft writes: nothing to ask of it.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.formsShown.clear();
        draft(RECORDS, Map.of("build", "web-v2", EventSourceForm.CHOICES_ARG,
                Map.of("Device/HostName", "field:host")));
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith("EventSource Device"));
    }

    // The agent's own choices for the required elements, as Haiku gave them in eval 154.
    private static Map<String, Object> agentsChoices() {
        final Map<String, Object> choices = new LinkedHashMap<>();
        choices.put("System/Name", "Web shop");
        choices.put("System/Environment", "meta:Environment|Production");
        choices.put("Generator", "Acme agent");
        choices.put("Device/HostName", "field:host");
        return choices;
    }

    // The draft called as an agent following its hint does: again with the same arguments where it shows a table
    // first.
    private Map<String, Object> shownThenCalled(final Map<String, Object> args) {
        final Map<String, Object> first = world.call(tool, args);
        return "needs_showing".equals(first.get("status"))
                ? world.call(tool, args)
                : first;
    }

    @Test
    void valuesDifferingOnlyInCaseOrPunctuationProposedAsOneAreOfferedStandardisedAndWrittenAsAMap() {
        // Decided by the user 2026-12-17 (chat 236): case and punctuation differences are one value written several
        // ways; the agent proposes them (same words, so never refused as words added) and the user confirms.
        variantSample();
        world.forms = true;
        world.answers.put("Type another name", "Web shop");
        listHeaders(12L);
        final Map<String, Object> args = Map.of("stream_ids", List.of(12), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of("Org", "System/Organisation", "Classification",
                        "System/Classification/Text"),
                EventSourceForm.PROPOSALS_ARG, Map.of(),
                EventSourceStandard.ARG, Map.of("System/Organisation", Map.of("Contoso Ltd",
                        List.of("CONTOSO LTD", "contoso-ltd."))));

        final Map<String, Object> draft = shownThenCalled(args);

        assertThat(draft).doesNotContainKey("error");
        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(draft.get("mapping")).get("common"))).contains(
                Map.of("path", "EventSource/System/Organisation", "meta", "Org",
                        "map", Map.of("CONTOSO LTD", "Contoso Ltd", "contoso-ltd.", "Contoso Ltd"),
                        "keep_unmapped", true));
    }

    // Stream 12: parts writing their organisation in several cases and punctuations, and their marking with a
    // qualifier added in one.
    private void variantSample() {
        Mockito.when(world.sampleStreamTexts.read(List.of(12L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 12", RECORDS), List.of()));
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(12L))).thenReturn(List.of(
                Map.of("Org", "Contoso Ltd", "Classification", "OFFICIAL"),
                Map.of("Org", "Contoso Ltd", "Classification", "OFFICIAL"),
                Map.of("Org", "CONTOSO LTD", "Classification", "OFFICIAL-SENSITIVE"),
                Map.of("Org", "contoso-ltd.", "Classification", "OFFICIAL"),
                Map.of("Org", "Contoso Limited", "Classification", "OFFICIAL")));
    }

    // The draft without a proposal, as an agent's first: the headers listed for it to match.
    private void listHeaders() {
        listHeaders(7L);
    }

    // The draft of the stream without a proposal, as an agent's first: the headers listed for it to match.
    private void listHeaders(final long stream) {
        final boolean forms = world.forms;
        world.forms = false;
        assertThat(world.call(tool, Map.of("stream_ids", List.of(stream), "build", BUILD)))
                .containsKey("meta_headers");
        world.forms = forms;
    }

    // The agent's proposal: each header to the element its value fits.
    private static Map<String, Object> matching() {
        final Map<String, Object> matched = new LinkedHashMap<>();
        matched.put("Environment", "System/Environment");
        matched.put("Generator", "Generator");
        matched.put("Hostname", "Device/HostName");
        matched.put("MySecurityClassification", "System/Classification/Text");
        return matched;
    }
}
