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

import stroom.ai.impl.tools.JsonValues;
import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// draft_translation_mapping's EventSource forms as decided by the user 2026-12-14: only the required elements asked,
/// one form a group (System, Generator, Device) in the schema's order, then the optional values' form after their
/// table; the agent's suggestions asked for once; a set at least one of whose values is needed (Device) asked a
/// question per value the data fill well; a form declined or put aside leaving only its group unanswered.
class TestEventSourceGroups {

    private static final String BUILD = "web-v1";
    // The Environment header's option where one of the two parts lacks it.
    private static final String LACKING = "Header 'Environment': Production, in 1 of 2 parts";
    private static final EventSchema SCHEMA = EventSchema.parse(TranslationWorld.resource(
            "event-logging-v4.1.0.xsd"));
    private static final String RECORDS = """
            {"time": "2026-10-01T10:00:00Z", "host": "web01", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "host": "web02", "user": "bob", "action": "logout"}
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
        Mockito.when(world.sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", NO_HOST), List.of()));
        final Map<String, String> first = new LinkedHashMap<>();
        first.put("Environment", "Production");
        first.put("MySecurityClassification", "OFFICIAL");
        final Map<String, String> second = new LinkedHashMap<>();
        second.put("Environment", "Test");
        second.put("MySecurityClassification", "OFFICIAL");
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(first, second));
    }

    @Test
    void theGroupsAreAskedInTheSchemasOrderAndOneWithNothingToAskIsSkipped() {
        world.forms = true;
        // The Device nothing fills: its value typed, as the form requires.
        world.answers.put("Type the value", "web01");

        world.call(tool, Map.of("stream_ids", List.of(8), "build", BUILD, "system_name", "Shop", "environment",
                "Prod", "source_name", "Shop app", EventSourceForm.PROPOSALS_ARG, Map.of()));

        // The System/Name and Environment given (the agent's, so suggested and pre-selected, decided by the user
        // 2026-12-20), the Generator drafted (not the user's) and the Device nothing fills.
        assertThat(EventSourceForms.intros(world)).extracting(intro -> intro.substring(0, intro.indexOf(':')))
                .containsExactly("EventSource System", "EventSource Generator",
                        "EventSource Device");
        assertThat(EventSourceForms.shown(world)).contains("title=Environment", "default='Prod' (suggested)");
    }

    @Test
    void theAgentIsAskedForSuggestionsOnceAndTheyAreOfferedInTheForm() {
        world.forms = true;

        final Map<String, Object> first = world.call(tool, Map.of("stream_ids", List.of(8), "build", BUILD,
                "source_name", "Shop app"));

        // Every required element asked, the drafted Generator too (decided by the user 2026-12-14): the agent
        // suggests first, no form yet.
        assertThat(JsonValues.strings(first.get(EventSourceStep.WANTED_KEY))).containsExactly("System/Name",
                "System/Environment", "Generator", "Device");
        assertThat(JsonValues.strings(first.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains(EventSourceForm.PROPOSALS_ARG, "Device/Name for a device named rather than a host"));
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);

        final Map<String, Object> proposals = new LinkedHashMap<>();
        proposals.put("System/Environment", List.of(Map.of("source", "Production", "why", "a live service")));
        proposals.put("Device/Name", Map.of("source", "Shop cloud", "why", "a cloud service with no host"));
        proposals.put("System/Name", "Shop");
        world.call(tool, Map.of("stream_ids", List.of(8), "build", BUILD, "source_name", "Shop app",
                EventSourceForm.PROPOSALS_ARG, proposals));

        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("'Production' (suggested)", "description=a live service",
                "x-stroom-source=suggested", "title=Device,", "Device/Name: 'Shop cloud' (suggested)",
                "x-stroom-at-least-one=Device");
        // Taken as the user's choice (the proposal is each row's default here): written, and kept.
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=Production", "Device/Name=Shop cloud", "System/Name=Shop");

        // Asked once a build: a redraft with nothing new asks neither again.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> again = world.call(tool, Map.of("stream_ids", List.of(8), "build", BUILD,
                "source_name", "Shop app"));
        assertThat(again).doesNotContainKey(EventSourceStep.WANTED_KEY);
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
    }

    @Test
    void noSuggestionsGivenTheFormFollowsWithoutAskingAgain() {
        world.forms = true;
        world.call(tool, Map.of("stream_ids", List.of(8), "build", BUILD, "source_name", "Shop app"));

        // The agent drafts again without suggestions: asked once only, so the forms follow.
        final Map<String, Object> second = world.call(tool, Map.of("stream_ids", List.of(8), "build", BUILD,
                "source_name", "Shop app"));

        assertThat(second).doesNotContainKey(EventSourceStep.WANTED_KEY);
        assertThat(world.labelled).anyMatch(EventSourceForms.ANY);
    }

    @Test
    void aDeclinedFormLeavesOnlyItsGroupUnansweredTheNextFormsStillShown() {
        listHeaders();
        world.forms = true;
        world.chatPlace = new ChatTalk();
        world.declined.add("EventSource System");

        final Map<String, Object> draft = shownThenCalled(Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of("Environment", "System/Environment"),
                EventSourceForm.PROPOSALS_ARG, Map.of(), "source_name", "Shop app"));

        assertThat(EventSourceForms.intros(world)).extracting(intro -> intro.substring(0, intro.indexOf(':')))
                .containsExactly("EventSource System", "EventSource Generator");
        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                .startsWith("The user declined to give System/Name, System/Environment"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.DECLINED).orElseThrow()).asString()
                .contains("System/Name").doesNotContain("Generator");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("Generator=Shop app");
    }

    @Test
    void aFormPutAsideKeepsTheAnswersBeforeItAndTheNextCallShowsOnlyTheFormsLeft() {
        listHeaders();
        world.forms = true;
        world.answers.put("Type another name", "Web shop");
        world.sentInstead.put("EventSource Generator", "What is a generator?");
        final Map<String, Object> args = Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of("Environment", "System/Environment",
                        "MySecurityClassification", "System/Classification/Text"), EventSourceForm.PROPOSALS_ARG,
                Map.of(), "source_name", "Shop app");

        final Map<String, Object> putAside = shownThenCalled(args);

        // The System form's answers kept; the Generator's put aside, not declined; the optional values' not shown.
        assertThat(JsonValues.strings(putAside.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains("instead of answering", "still unanswered: Generator, Optional values",
                        "same arguments"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Name=Web shop", "System/Environment=meta:Environment");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.DECLINED)).isEmpty();
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith("EventSource optional"));

        // Called again: only the forms left, numbered among themselves.
        world.sentInstead.clear();
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.formsShown.clear();
        final Map<String, Object> again = shownThenCalled(args);
        assertThat(EventSourceForms.intros(world)).extracting(intro -> intro.substring(0, intro.indexOf(':')))
                .containsExactly("EventSource Generator", "EventSource optional values");
        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(again.get("mapping")).get("common"))).contains(
                Map.of("path", "EventSource/System/Name", "value", "Web shop"),
                Map.of("path", "EventSource/Generator", "value", "Shop app"));

        // Then nothing is left to ask: the loop ends.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.call(tool, args);
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
    }

    @Test
    void everyQuestionOfASetLeftOutIsAskedAgainOnceThenRefused() {
        world.forms = true;
        world.chatPlace = new ChatTalk();
        world.answers.put("Device/HostName", Consent.LEAVE_OUT);
        final Map<String, String> host = new LinkedHashMap<>();
        host.put("Hostname", "web01");
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(host, host));
        world.forms = false;
        listHeaders();
        world.forms = true;

        final Map<String, Object> refused = world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Shop", "environment", "Prod", "source_name", "Shop app",
                EventSourceForm.HEADERS_ARG, Map.of("Hostname", "Device/HostName"), EventSourceForm.PROPOSALS_ARG,
                Map.of()));

        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource Device"))
                .hasSize(2);
        assertThat(world.asked).anySatisfy(intro -> assertThat(intro).contains("Asked again:",
                "not every Device question can be left out"));
        // Said up front too, from the first asking (decided by the user 2026-12-20, chat 246).
        assertThat(world.asked).filteredOn(intro -> intro.contains("Device value of the events' EventSource"))
                .hasSize(2)
                .allSatisfy(intro -> assertThat(intro).contains("Keep at least one Device value."));
        assertThat(String.valueOf(refused.get("error"))).contains("refused again", EventSourceForm.CHOICES_ARG);

        // Not asked again until the user says something new.
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD, "system_name", "Shop", "environment",
                "Prod", "source_name", "Shop app"));
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith("EventSource Device"));
    }

    @Test
    void anotherValueChosenWithNothingTypedIsAskedAgainAtOnceThenRefused() {
        // Decided by the user 2026-12-16: refused with the reason in the same call, as other refused answers are,
        // not left to be asked again silently on the next call.
        listHeaders();
        world.forms = true;
        world.chatPlace = new ChatTalk();
        world.answers.put("Generator", EventSourceForm.OTHER);

        final Map<String, Object> refused = shownThenCalled(Map.of("stream_ids", List.of(7), "build", BUILD,
                EventSourceForm.HEADERS_ARG, Map.of("Environment", "System/Environment"),
                EventSourceForm.PROPOSALS_ARG, Map.of(), "source_name", "Shop app"));

        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource Generator"))
                .hasSize(2)
                .last()
                .asString()
                .contains("Asked again:", "Generator: '" + EventSourceForm.OTHER + "' was chosen, but nothing "
                                          + "was typed.");
        // Blank again: kept as declined, the call refused, as another answer refused twice is.
        assertThat(String.valueOf(refused.get("error"))).contains("refused again", "Generator: '"
                                                                                   + EventSourceForm.OTHER
                                                                                   + "' was chosen",
                EventSourceForm.CHOICES_ARG);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.DECLINED).orElseThrow()).asString()
                .contains("Generator");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .doesNotContain("Generator");
    }

    @Test
    void anotherValueChosenWithAValueTypedIsTaken() {
        listHeaders();
        world.forms = true;
        world.answers.put("Generator", EventSourceForm.OTHER);
        world.answers.put("Type another generator", "Shop gateway");

        shownThenCalled(Map.of("stream_ids", List.of(7), "build", BUILD, EventSourceForm.HEADERS_ARG,
                Map.of("Environment", "System/Environment"), EventSourceForm.PROPOSALS_ARG, Map.of(), "source_name",
                "Shop app"));

        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource Generator"))
                .hasSize(1);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("Generator=Shop gateway");
    }

    @Test
    void aHeaderChosenWithItsOptionalFallbackLeftBlankIsTakenAsItIs() {
        // The typed box is the header's fallback, not required: blank is the header alone, as before.
        listHeaders();
        world.forms = true;
        world.answers.put("Type another name", "Web shop");

        shownThenCalled(Map.of("stream_ids", List.of(7), "build", BUILD, EventSourceForm.HEADERS_ARG,
                Map.of("Environment", "System/Environment"), EventSourceForm.PROPOSALS_ARG, Map.of(), "source_name",
                "Shop app"));

        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("default=Header 'Environment'", "required_for=[" + EventSourceForm.OTHER + "]");
        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource System"))
                .hasSize(1)
                .allSatisfy(intro -> assertThat(intro).doesNotContain("Asked again"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=meta:Environment");
    }

    @Test
    void aHeaderMissingFromSomePartsNeedsItsFallbackTypedForARequiredValue() {
        // Seen in chat 231: the Environment header, missing from 1 of 15 parts, accepted with its fallback blank, so
        // that part's events lacked System/Environment (required). Decided by the user 2026-12-16: the fallback box
        // is then required, the browser checking it as it does another value's.
        environmentInOnePart();
        listHeaders();
        world.forms = true;
        world.answers.put("Type another name", "Web shop");

        shownThenCalled(environmentArgs());

        assertThat(EventSourceForms.shown(world)).contains("default=" + LACKING, "required_for=["
                                                                                 + EventSourceForm.OTHER + ", "
                                                                                 + LACKING + "]");
        // As a user must, the fallback typed.
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=meta:Environment|" + TranslationWorld.TYPED_BY_DEFAULT);
    }

    @Test
    void aHeaderMissingFromSomePartsChosenWithItsFallbackBlankIsAskedAgainAtOnceThenRefused() {
        environmentInOnePart();
        listHeaders();
        world.forms = true;
        world.chatPlace = new ChatTalk();
        world.answers.put("Type another name", "Web shop");
        world.answers.put("Environment", LACKING);

        final Map<String, Object> refused = shownThenCalled(environmentArgs());

        final String why = "System/Environment: '" + LACKING + "' leaves 1 part without a value: type one for them.";
        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource System"))
                .hasSize(2)
                .last()
                .asString()
                .contains("Asked again:", why);
        assertThat(String.valueOf(refused.get("error"))).contains("refused again", why);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.DECLINED).orElseThrow()).asString()
                .contains("System/Environment");
    }

    // Stream 7's parts, the Environment header in the first only.
    private void environmentInOnePart() {
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(
                Map.of("Environment", "Production", "MySecurityClassification", "OFFICIAL"),
                Map.of("MySecurityClassification", "OFFICIAL")));
    }

    private static Map<String, Object> environmentArgs() {
        return Map.of("stream_ids", List.of(7), "build", BUILD, EventSourceForm.HEADERS_ARG,
                Map.of("Environment", "System/Environment"), EventSourceForm.PROPOSALS_ARG, Map.of(), "source_name",
                "Shop app");
    }

    @Test
    void changeSomeChosenWithNothingTypedIsAskedAgainAtOnceThenRefused() {
        listHeaders();
        world.forms = true;
        world.chatPlace = new ChatTalk();
        world.answers.put("Optional values", EventSourceForm.CHANGE_SOME);

        final Map<String, Object> refused = shownThenCalled(optionalArgs());

        assertThat(EventSourceForms.intros(world)).filteredOn(intro -> intro.startsWith("EventSource optional"))
                .hasSize(2)
                .last()
                .asString()
                .contains("Asked again:", "'" + EventSourceForm.CHANGE_SOME + "' was chosen, but nothing was "
                                          + "typed.");
        assertThat(String.valueOf(refused.get("error"))).contains("refused again", EventSourceForm.CHANGE_SOME);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.DECLINED).orElseThrow()).asString()
                .contains(EventSourceAnswers.OPTIONAL);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.OPTIONAL_DECIDED)).isEmpty();
    }

    @Test
    void aSetsValuesTheDataFillWellAreAQuestionEachThreeAtMostTheRestOptional() {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("common", List.of(
                Map.of("path", "EventSource/Device/HostName", "field", "host"),
                Map.of("path", "EventSource/Device/IPAddress", "field", "ip"),
                Map.of("path", "EventSource/Device/MACAddress", "field", "mac"),
                Map.of("path", "EventSource/Device/Name", "field", "name")));
        final Map<String, List<String>> values = new HashMap<>();
        values.put("host", Arrays.asList("a", "b", "c", "d"));
        values.put("ip", Arrays.asList("1", "2", "3", "4"));
        values.put("mac", Arrays.asList("m", "m2", "m3", null));
        values.put("name", Arrays.asList("n", null, null, null));
        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(List.of(Map.of("DevId", "7"),
                Map.of("DevId", "8")));

        final EventSourceForm.Plan plan = EventSourceForm.plan(mapping, EventSourceForm.candidates(SCHEMA),
                headers, Map.of("DevId", "Device/Id"), Map.of("System/Environment", "Prod", "Generator", "app"),
                Map.of("System/Name", EventSourceForm.Answer.parse("Shop")), Set.of(), List.of(),
                EventSourceForm.required(SCHEMA),
                field -> Optional.ofNullable(values.get(field)));

        // Strong (most of the sample filled), the best filled first: three questions, in the Device set.
        assertThat(plan.rows()).extracting(EventSourceForm.Row::element).containsExactly("Device/HostName",
                "Device/IPAddress", "Device/Id");
        assertThat(plan.rows()).allSatisfy(row -> assertThat(row.set()).isEqualTo("Device"))
                .allSatisfy(row -> assertThat(row.options()).extracting(EventSourceForm.Option::label)
                        .endsWith(Consent.LEAVE_OUT));
        // The fourth strong one, and the weak one, to the optional values: never dropped.
        assertThat(plan.optional()).extracting(EventSourceForm.Extra::element).containsExactly(
                "Device/MACAddress", "Device/Name");
        assertThat(plan.fromRecords()).isEmpty();
    }

    @Test
    void theOptionalValuesLeftOutAreTakenOutAndKeptSo() {
        listHeaders();
        world.forms = true;
        world.answers.put("Optional values", EventSourceForm.LEAVE_ALL);

        final Map<String, Object> draft = shownThenCalled(optionalArgs());

        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(draft.get("mapping")).get("common")))
                .noneMatch(entry -> String.valueOf(entry.get("path")).contains("Classification"));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.OPTIONAL_DECIDED).orElseThrow())
                .isEqualTo(Map.of("System/Classification/Text", EventSourceAnswers.LEFT_OUT));
    }

    @Test
    void changingSomeOptionalValuesGivesTheUsersWordsToTheAgentWhoseChoicesSettleThem() {
        listHeaders();
        world.forms = true;
        world.answers.put("Optional values", EventSourceForm.CHANGE_SOME);
        world.answers.put(EventSourceForm.CHANGE_TITLE, "drop the classification");

        final Map<String, Object> draft = shownThenCalled(optionalArgs());

        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains("\"drop the classification\"", EventSourceForm.CHOICES_ARG, "to leave one out"));
        assertThat(JsonValues.strings(world.world.records().draftChoice(BUILD,
                EventSourceAnswers.OPTIONAL_PENDING).orElseThrow())).containsExactly("System/Classification/Text");

        // The agent's choices: null leaves it out; asked no more.
        // Blank, as a null may be dropped on its way.
        final Map<String, Object> choices = new HashMap<>();
        choices.put("System/Classification/Text", "");
        final Map<String, Object> args = new LinkedHashMap<>(optionalArgs());
        args.put(EventSourceForm.CHOICES_ARG, choices);
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> settled = world.call(tool, args);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.OPTIONAL_DECIDED).orElseThrow())
                .isEqualTo(Map.of("System/Classification/Text", EventSourceAnswers.LEFT_OUT));
        assertThat(JsonValues.strings(world.world.records().draftChoice(BUILD,
                EventSourceAnswers.OPTIONAL_PENDING).orElse(List.of()))).isEmpty();
        assertThat(settled).doesNotContainKey("status");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
    }

    @Test
    void withoutFormsTheOptionalValuesTableIsInTheResultForTheAgentToShow() {
        listHeaders();
        final Map<String, Object> draft = world.call(tool, optionalArgs());

        assertThat(String.valueOf(draft.get(EventSourceStep.OPTIONAL_TABLE_KEY)))
                .contains("| System/Classification/Text | header 'MySecurityClassification' | OFFICIAL |");
        assertThat(JsonValues.strings(draft.get("notes"))).anySatisfy(note -> assertThat(note)
                .contains(EventSourceStep.OPTIONAL_TABLE_KEY, "accept all, leave them all out, or change some"));
    }

    // The draft without a proposal, as an agent's first, without forms: the headers listed for it to match.
    private void listHeaders() {
        final boolean forms = world.forms;
        world.forms = false;
        assertThat(world.call(tool, Map.of("stream_ids", List.of(7), "build", BUILD))).containsKey("meta_headers");
        world.forms = forms;
    }

    // A draft with the classification header matched: an optional value, nothing required to ask.
    private static Map<String, Object> optionalArgs() {
        return Map.of("stream_ids", List.of(7), "build", BUILD, "system_name", "Shop", "environment", "Prod",
                "source_name", "Shop app", EventSourceForm.HEADERS_ARG, Map.of("MySecurityClassification",
                        "System/Classification/Text"), EventSourceForm.PROPOSALS_ARG, Map.of());
    }

    // The draft called as an agent following its hint does: again with the same arguments where it shows a table
    // first.
    private Map<String, Object> shownThenCalled(final Map<String, Object> args) {
        final Map<String, Object> first = world.call(tool, args);
        return "needs_showing".equals(first.get("status"))
                ? world.call(tool, args)
                : first;
    }
}
