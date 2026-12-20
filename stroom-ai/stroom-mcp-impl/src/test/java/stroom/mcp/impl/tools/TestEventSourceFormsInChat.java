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
import stroom.ai.impl.tools.StroomTool;
import stroom.ai.impl.tools.ToolSession;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The EventSource forms in Stroom AI's chat, where each form stops the call and the chat makes the same call again
/// once the user has answered it: every form, of the draft and of the save, is shown once when answered; a refused
/// answer asked again in the same call and a form put aside are the only forms shown again.
class TestEventSourceFormsInChat {

    private static final String BUILD = "web-v1";
    private static final String VPN = "acme-v1";
    private static final String RECORDS = """
            {"time": "2026-10-01T10:00:00Z", "host": "web01", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "host": "web02", "user": "bob", "action": "logout"}
            """;
    private static final String NO_HOST = """
            {"time": "2026-10-01T10:00:00Z", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "user": "bob", "action": "logout"}
            """;
    private static final String LOGINS = """
            time,action,user,result,sid,host,port
            2026-09-28T10:00:00.000Z,login,alice,ok,s1,ws01,22
            2026-09-28T10:03:00.000Z,login,bob,fail,s2,ws03,22
            """;
    // The most times the chat makes one call again.
    private static final int MOST_CALLS = 15;

    private final TranslationWorld world = new TranslationWorld();
    private final DraftTranslationMappingTool draft = world.draftTool();
    private final BuildTranslationXsltTool save = world.buildTool();

    @BeforeEach
    void sample() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", RECORDS), List.of()));
        final Map<String, String> first = new LinkedHashMap<>();
        first.put("Environment", "Production");
        first.put("Generator", "logstash");
        first.put("MySecurityClassification", "OFFICIAL");
        final Map<String, String> second = new LinkedHashMap<>(first);
        second.put("Environment", "Test");
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(first, second));
    }

    @Test
    void eachOfTheDraftsFormsIsShownOnceWithTheUsersOwnAnswers() {
        listHeaders();
        inChat();
        world.answers.put("System/Name", EventSourceForm.OTHER);
        world.answers.put("Type another name", "Acme shop");
        world.answers.put("Generator", EventSourceForm.OTHER);
        world.answers.put("Type the generator", "Acme agent");

        final Map<String, Object> drafted = called(draft, draftArgs(Map.of()));

        assertThat(drafted).as("%s", drafted).doesNotContainKey("error");
        // No Device form: the records' host fills it.
        assertThat(formsShown()).containsExactly("EventSource System", "EventSource Generator",
                "EventSource optional values");
        // The required values' sources above the System form, the optional values above theirs.
        assertThat(world.chat).filteredOn(said -> said.startsWith("table: ")).containsExactly(
                "table: What the sample shows of the required EventSource values:",
                "table: Optional EventSource values found (the schema doesn't require them):");
        assertThat(common(drafted)).contains(Map.of("path", "EventSource/System/Name", "value", "Acme shop"),
                Map.of("path", "EventSource/Generator", "value", "Acme agent"));
    }

    @Test
    void theDeviceFormWithItsSetQuestionIsShownOnce() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", NO_HOST), List.of()));
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(
                Map.of("Environment", "Production", "Generator", "logstash", "Hostname", "web01"),
                Map.of("Environment", "Test", "Generator", "logstash", "Hostname", "web02")));
        listHeaders();
        inChat();
        world.answers.put("Device/HostName", Consent.LEAVE_OUT);
        world.answers.put("Device", "Device/Name: 'Office 365' (suggested)");

        final Map<String, Object> drafted = called(draft, draftArgs(Map.of(EventSourceForm.HEADERS_ARG,
                Map.of("Environment", "System/Environment", "Generator", "Generator", "Hostname", "Device/HostName"),
                EventSourceForm.PROPOSALS_ARG, Map.of("Device/Name", List.of(Map.of("source", "Office 365", "why",
                        "a cloud service"))))));

        assertThat(drafted).as("%s", drafted).doesNotContainKey("error");
        assertThat(formsShown()).contains("EventSource Device").doesNotHaveDuplicates();
        assertThat(EventSourceForms.shown(world)).contains("title=Device,");
        assertThat(common(drafted)).contains(Map.of("path", "EventSource/Device/Name", "value", "Office 365"));
    }

    @Test
    void theAgentsChoicePreselectedAndChangedByTheUserIsTheUsersOnTheCallsMadeAgain() {
        listHeaders();
        inChat();
        world.answers.put("Environment", "Header 'Environment' (2 values, e.g. Production)");

        final Map<String, Object> drafted = called(draft, draftArgs(Map.of(EventSourceForm.CHOICES_ARG,
                Map.of("System/Environment", "Prod"))));

        assertThat(drafted).as("%s", drafted).doesNotContainKey("error");
        assertThat(formsShown()).doesNotHaveDuplicates();
        assertThat(common(drafted)).contains(Map.of("path", "EventSource/System/Environment", "meta",
                "Environment"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=meta:Environment");
    }

    @Test
    void theAgentsEnvironmentGivenAndAHeaderChosenByTheUserIsNotAskedAgain() {
        listHeaders();
        inChat();
        world.answers.put("Environment", "Header 'Environment' (2 values, e.g. Production)");

        final Map<String, Object> drafted = called(draft, draftArgs(Map.of("environment", "Prod")));

        assertThat(drafted).as("%s", drafted).doesNotContainKey("error");
        assertThat(formsShown()).doesNotHaveDuplicates();
        assertThat(common(drafted)).contains(Map.of("path", "EventSource/System/Environment", "meta",
                "Environment"));
    }

    @Test
    void changeSomeOfTheOptionalValuesIsNotAskedAgainWhenTheAgentGivesItsChoices() {
        listHeaders();
        inChat();
        world.answers.put("Optional values", EventSourceForm.CHANGE_SOME);
        world.answers.put(EventSourceForm.CHANGE_TITLE, "Leave the classification out");

        final Map<String, Object> drafted = called(draft, draftArgs(Map.of()));
        assertThat(drafted).as("%s", drafted).doesNotContainKey("error");
        world.callId = "2";
        final Map<String, Object> changed = called(draft, draftArgs(Map.of(EventSourceForm.CHOICES_ARG,
                mapOfNull("System/Classification/Text"))));

        assertThat(changed).as("%s", changed).doesNotContainKey("error");
        assertThat(formsShown()).doesNotHaveDuplicates();
        assertThat(String.valueOf(changed.get("mapping"))).doesNotContain("MySecurityClassification");
    }

    @Test
    void aRefusedAnswerIsAskedAgainOnceInTheCallAndNoMore() {
        listHeaders();
        inChat();
        // Another value with nothing typed: refused, asked again at once (intended), then the call refused.
        world.answers.put("Generator", EventSourceForm.OTHER);

        final Map<String, Object> refused = called(draft, draftArgs(Map.of()));

        // Refused again, Generator is kept as declined; the call, stopped by the optional values' form after it, is
        // made again and says so, the optional values' form shown once.
        assertThat(JsonValues.strings(refused.get("notes"))).contains("The user declined to give Generator in the "
                                                                       + "EventSource form: left as drafted. "
                                                                       + EventSourceAnswers.HOW_TO_ASK_AGAIN);
        assertThat(formsShown()).filteredOn("EventSource Generator"::equals).hasSize(2);
        assertThat(formsShown()).filteredOn(form -> !"EventSource Generator".equals(form)).doesNotHaveDuplicates();
    }

    @Test
    void aFormPutAsideIsShownAgainOnTheNextCallWithNoFormAnsweredBefore() {
        listHeaders();
        inChat();
        world.sentInstead.put("EventSource Generator", "Which agent is it?");

        final Map<String, Object> aside = called(draft, draftArgs(Map.of()));
        assertThat(aside).as("%s", aside).doesNotContainKey("error");
        world.sentInstead.clear();
        world.callId = "2";
        final Map<String, Object> drafted = called(draft, draftArgs(Map.of()));

        assertThat(drafted).as("%s", drafted).doesNotContainKey("error");
        // Generator shown again (intended): put aside (the user's message, not a stop), it is asked on the next call;
        // System, answered, isn't.
        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource Generator"))
                .hasSizeGreaterThan(1);
        assertThat(formsShown()).doesNotHaveDuplicates().contains("EventSource Generator");
    }

    @Test
    void eachOfTheSavesFormsFinishingTheDraftsStepIsShownOnce() {
        final Map<String, Object> mapping = headersAnswered();
        inChat();
        world.answers.put("Environment", "Header 'Environment' (2 values, e.g. Production)");
        world.answers.put("Generator", "Header 'Generator': logstash");

        final Map<String, Object> saved = called(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));

        assertThat(saved).as("%s", saved).containsKey("saved");
        assertThat(formsShown()).isNotEmpty().doesNotHaveDuplicates();
    }

    @Test
    void theSavesFormsWithTheOptionalValuesTableAreEachShownOnce() {
        listHeaders();
        // Matched (the classification to an optional element) on a draft asking the agent for its suggestions, which
        // it never gives: the step left unfinished for the save.
        world.forms = true;
        final Map<String, Object> args = new LinkedHashMap<>(draftArgs(Map.of()));
        args.remove(EventSourceForm.PROPOSALS_ARG);
        final Map<String, Object> drafted = world.call(draft, args);
        assertThat(drafted).as("%s", drafted).containsKey(EventSourceStep.WANTED_KEY);
        inChat();
        world.answers.put("Environment", "Header 'Environment' (2 values, e.g. Production)");

        final Map<String, Object> saved = called(save, Map.of("mapping", drafted.get("mapping"), "build", BUILD,
                "name", "W", "sample", RECORDS));

        assertThat(saved).as("%s", saved).containsKey("saved");
        assertThat(formsShown()).contains("EventSource optional values").doesNotHaveDuplicates();
        // The required values' sources above the System form, the optional values above theirs.
        assertThat(world.chat).filteredOn(said -> said.startsWith("table: ")).containsExactly(
                "table: What the sample shows of the required EventSource values:",
                "table: Optional EventSource values found (the schema doesn't require them):");
    }

    @Test
    void theSavesOwnFormOfValuesLeftUnfilledIsShownOnce() {
        inChat();
        world.answers.put("Environment", EventSourceForm.OTHER);
        world.answers.put("Type another environment", "Prod");

        final Map<String, Object> saved = called(save, Map.of("mapping", withoutEnvironment(), "build", VPN, "name",
                "S", "sample", LOGINS));

        assertThat(saved).as("%s", saved).containsKey("saved");
        assertThat(formsShown()).isNotEmpty().doesNotHaveDuplicates();
    }

    // As Stroom AI's chat: forms and tables shown, each form stopping the call.
    private void inChat() {
        world.forms = true;
        world.sessionKind = ToolSession.Kind.CHAT;
        world.sessionId = "42";
        world.showsTables = true;
        world.waitsForUser = true;
    }

    // The call made as the chat makes it: again, with the same arguments, after each form the user answered.
    private Map<String, Object> called(final StroomTool tool, final Map<String, Object> args) {
        for (int i = 0; i < MOST_CALLS; i++) {
            try {
                return world.call(tool, args);
            } catch (final AiChatRunManager.WaitingForUserException e) {
                // The chat makes the call again once the user has answered.
            }
        }
        throw new AssertionError("Still asking after " + MOST_CALLS + " calls: " + world.chat);
    }

    // Each EventSource form the user was first shown (the call stopping for it), in order, without its numbering.
    private List<String> formsShown() {
        return world.waitedForLabelled.stream()
                .filter(EventSourceForms.ANY)
                .map(label -> label.substring(0, label.indexOf(": ")))
                .toList();
    }

    // The draft's arguments: the headers matched, no suggestions of the agent's, and those given.
    private static Map<String, Object> draftArgs(final Map<String, Object> more) {
        final Map<String, Object> matched = new LinkedHashMap<>();
        matched.put("Environment", "System/Environment");
        matched.put("Generator", "Generator");
        matched.put("MySecurityClassification", "System/Classification/Text");
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app", EventSourceForm.HEADERS_ARG, matched,
                EventSourceForm.PROPOSALS_ARG, Map.of()));
        args.putAll(more);
        return args;
    }

    // The draft without a proposal, no forms: the headers listed for the agent to match.
    private void listHeaders() {
        world.forms = false;
        assertThat(world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD, "system_name", "Web shop",
                "source_name", "Web shop app"))).containsKey("meta_headers");
    }

    // The headers listed and answered (none fits) with no forms: the draft's step left unfinished for the save.
    private Map<String, Object> headersAnswered() {
        listHeaders();
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app", EventSourceForm.HEADERS_ARG, Map.of()));
        assertThat(drafted).as("%s", drafted).doesNotContainKey("error");
        return JsonValues.mapOrEmpty(drafted.get("mapping"));
    }

    // The test mapping without its System/Environment, which the schema requires.
    private static Map<String, Object> withoutEnvironment() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.removeIf(entry -> "EventSource/System/Environment".equals(entry.get("path")));
        mapping.put("common", common);
        return mapping;
    }

    private static Map<String, Object> mapOfNull(final String key) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put(key, null);
        return out;
    }

    private static List<Map<String, Object>> common(final Map<String, Object> drafted) {
        return JsonValues.maps(JsonValues.mapOrEmpty(drafted.get("mapping")).get("common"));
    }
}
