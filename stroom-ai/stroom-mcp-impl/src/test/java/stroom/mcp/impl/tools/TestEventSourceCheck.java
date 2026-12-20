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
import stroom.ai.impl.tools.ToolName;
import stroom.ai.impl.tools.instructions.InstructionRules.RequiredImport;
import stroom.docref.DocRef;
import stroom.pipeline.shared.XsltDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// build_translation_xslt's EventSource check: the draft's form asked at the save where no draft of the build
/// finished its EventSource step, and the user's answers that can't take effect said, never dropped silently.
class TestEventSourceCheck {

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
    private static final String VPN = "acme-v1";
    private static final String LOGINS = """
            time,action,user,result,sid,host,port
            2026-09-28T10:00:00.000Z,login,alice,ok,s1,ws01,22
            2026-09-28T10:03:00.000Z,login,bob,fail,s2,ws03,22
            """;

    private final TranslationWorld world = new TranslationWorld();
    private final DraftTranslationMappingTool draft = world.draftTool();
    private final BuildTranslationXsltTool save = world.buildTool();

    @BeforeEach
    void sample() {
        Mockito.when(world.sampleStreamTexts.read(List.of(7L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 7", RECORDS), List.of()));
        final Map<String, String> first = new LinkedHashMap<>();
        first.put("Feed", "WEB");
        first.put("Environment", "Production");
        first.put("Generator", "logstash");
        final Map<String, String> second = new LinkedHashMap<>();
        second.put("Environment", "Test");
        second.put("Generator", "logstash");
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(first, second));
    }

    @Test
    void theUploadersHeaderIsNeverOfferedInTheSavesForm() {
        // Stroom's own UploadedBy header isn't to be offered for the Environment or the Generator.
        final Map<String, String> uploaded = new LinkedHashMap<>();
        uploaded.put(FeedUploads.UPLOADED_BY, "admin");
        uploaded.put("Environment", "Production");
        uploaded.put("Generator", "logstash");
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(uploaded));
        final Map<String, Object> mapping = headersAnswered();
        world.forms = true;
        world.answers.put("Environment", "Header 'Environment': Production");
        world.answers.put("Generator", "Header 'Generator': logstash");

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(EventSourceForms.firsts(world)).hasSize(1);
        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("Header 'Environment': Production", "Header 'Generator': logstash")
                .doesNotContain("UploadedBy");
    }

    @Test
    void aDraftStepNeverFinishedIsAskedInTheSavesFormWithTheHeadersOffered() {
        // No draft showed a form, so the agent would ask the Environment itself. The headers answered (none fits), the
        // save asks the draft's form with them offered.
        final Map<String, Object> mapping = headersAnswered();
        world.forms = true;
        world.answers.put("Environment", "Header 'Environment' (2 values, e.g. Production)");
        world.answers.put("Generator", "Header 'Generator': logstash");

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(EventSourceForms.firsts(world)).hasSize(1);
        final String shown = EventSourceForms.shown(world);
        // The draft's rows, each header no element was matched to offered on them; a row with no option of its own
        // proposes another value, typed, never a header.
        assertThat(shown).contains("title=Environment,", "title=Generator,",
                "Header 'Environment' (2 values, e.g. Production)", "Header 'Generator': logstash",
                "default=" + EventSourceForm.OTHER).doesNotContain("title=Device,", "No header");
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains("stroom:meta('Environment')", "stroom:meta('Generator')");
        // Kept as the draft keeps them, and the step finished: the next save asks nothing.
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=meta:Environment", "Generator=meta:Generator");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow())
                .isEqualTo(Map.of("done", true));
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        assertThat(world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample", RECORDS)))
                .containsKey("saved");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
    }

    @Test
    void aSaveBeforeTheHeadersAreAnsweredIsHeldWithTheirNamesAndAsksNothing() {
        // The agent drafts with only event_source_choices, then saves; were the save's form to go on without a
        // header's element, the header would never be written.
        world.forms = true;
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app", EventSourceForm.CHOICES_ARG,
                Map.of("System/Environment", "meta:Environment")));
        assertThat(drafted).as(String.valueOf(drafted)).containsKey("meta_headers");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);

        for (final Map<String, Object> choices : List.<Map<String, Object>>of(Map.of(), Map.of(
                EventSourceForm.CHOICES_ARG, Map.of("Generator", "meta:Generator")))) {
            final Map<String, Object> args = new LinkedHashMap<>(Map.of("mapping", drafted.get("mapping"), "build",
                    BUILD, "name", "W", "sample", RECORDS));
            args.putAll(choices);

            final String refused = String.valueOf(world.call(save, args).get("error"));

            assertThat(refused).startsWith("Nothing was saved: the sample's parts carry stream meta headers "
                                           + "(Environment, Generator)")
                    .contains(ToolName.DRAFT_TRANSLATION_MAPPING.id(), EventSourceForm.HEADERS_ARG + "={");
            assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
            assertThat(world.xslt("W")).isNull();
        }
    }

    @Test
    void theSaveNeverHoldsForTheBuildsSourceTypeField() {
        // The source type field, chosen after the draft listed the headers, is neither held for nor offered.
        final Map<String, Object> mapping = headersListed();
        world.sourceTypeField(BUILD, "WEB", "meta:generator");
        world.forms = true;

        final String refused = String.valueOf(world.call(save, Map.of("mapping", mapping, "build", BUILD, "name",
                "W", "sample", RECORDS)).get("error"));

        assertThat(refused).startsWith("Nothing was saved: the sample's parts carry stream meta headers "
                                       + "(Environment) and");

        // The only other header answered: the save asks its form, the source type field not offered in it.
        world.world.records().rememberDraftChoice(BUILD, EventSourceForm.HEADERS_ARG, Map.of());
        world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W", "sample", RECORDS));

        assertThat(EventSourceForms.firsts(world)).hasSize(1);
        assertThat(EventSourceForms.shown(world)).contains("Header 'Environment'").doesNotContain("Header 'Generator'");
    }

    @Test
    void theSaveFinishingTheDraftsStepAsksTheOptionalValuesAsTheDraftDoes() {
        // The agent matches a header to an optional element, skips the draft's ask for suggestions and saves; were
        // the save to ask only the required groups, the header would be lost.
        final Map<String, Object> mapping = optionalMatched();
        final Map<String, Object> args = Map.of("mapping", mapping, "build", BUILD, "name", "W", "sample", RECORDS);

        // The optional values' table shown in the chat first, the save stopping there with nothing asked or saved.
        final Map<String, Object> showing = world.callOnce(save, args);
        assertThat(showing).as(String.valueOf(showing)).containsEntry("status", "needs_showing")
                .doesNotContainKey("saved");
        assertThat(String.valueOf(showing.get("table"))).contains(
                "| System/Classification/Text | header 'MySecurityClassification' | OFFICIAL |");
        assertThat(JsonValues.mapOrEmpty(showing.get("next"))).containsEntry("tool",
                ToolName.BUILD_TRANSLATION_XSLT.id());
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);

        // The same call again: the required groups' forms, then the optional values' last, numbered as the draft's.
        final Map<String, Object> saved = world.call(save, args);

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        final List<String> intros = EventSourceForms.intros(world);
        assertThat(intros.getLast()).startsWith(EventSourceForm.OPTIONAL_FORM_TITLE + ": ");
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains("stroom:meta('MySecurityClassification')");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.OPTIONAL_DECIDED).orElseThrow())
                .isEqualTo(Map.of("System/Classification/Text", EventSourceAnswers.ACCEPTED));
    }

    @Test
    void optionalValuesLeftOutAtTheSaveAreNotAskedAgain() {
        final Map<String, Object> mapping = optionalMatched();
        final Object step = world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow();
        world.answers.put("Optional values", EventSourceForm.LEAVE_ALL);
        final Map<String, Object> args = Map.of("mapping", mapping, "build", BUILD, "name", "W", "sample", RECORDS);
        world.callOnce(save, args);
        final Map<String, Object> saved = world.call(save, args);
        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).doesNotContain("MySecurityClassification");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.OPTIONAL_DECIDED).orElseThrow())
                .isEqualTo(Map.of("System/Classification/Text", EventSourceAnswers.LEFT_OUT));
        // The step left unfinished again (a later draft that listed the headers): the left-out value isn't asked.
        world.world.records().rememberDraftChoice(BUILD, EventSourceAnswers.STEP, step);
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();

        final Map<String, Object> again = world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample",
                RECORDS));

        assertThat(again).as(String.valueOf(again)).doesNotContainKey("status");
        assertThat(EventSourceForms.intros(world)).noneMatch(intro -> intro.startsWith(
                "EventSource optional values"));
    }

    @Test
    void optionalValuesDecidedAtTheDraftAreNotAskedAgainAtTheSave() {
        final Map<String, Object> mapping = optionalMatched();
        world.world.records().rememberDraftChoice(BUILD, EventSourceAnswers.OPTIONAL_DECIDED,
                Map.of("System/Classification/Text", EventSourceAnswers.LEFT_OUT));

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved").doesNotContainKey("status");
        assertThat(EventSourceForms.intros(world)).isNotEmpty().noneMatch(intro -> intro.startsWith(
                "EventSource optional values"));
    }

    @Test
    void aSaveAfterTheAgentMatchedTheHeadersGoesOn() {
        headersListed();
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app", EventSourceForm.HEADERS_ARG,
                Map.of("Environment", "System/Environment", "Generator", "Generator")));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow()).asString()
                .contains("done=false");
        world.forms = true;

        final Map<String, Object> saved = world.call(save, Map.of("mapping", drafted.get("mapping"), "build", BUILD,
                "name", "W", "sample", RECORDS));

        assertThat(String.valueOf(saved.get("error"))).as(String.valueOf(saved))
                .doesNotContain("stream meta headers");
        assertThat(EventSourceForms.firsts(world)).hasSize(1);
    }

    @Test
    void aSampleWhosePartsCarryOnlyStroomsOwnHeadersIsNeverHeld() {
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(Map.of("Feed", "WEB",
                "GUID", "g-1")));
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app"));
        assertThat(drafted).as(String.valueOf(drafted)).doesNotContainKey("meta_headers");
        world.forms = true;

        final Map<String, Object> saved = world.call(save, Map.of("mapping", drafted.get("mapping"), "build", BUILD,
                "name", "W", "sample", RECORDS));

        assertThat(String.valueOf(saved.get("error"))).as(String.valueOf(saved))
                .doesNotContain("stream meta headers");
    }

    @Test
    void aRequiredValueLeftBlankInTheDraftStepsFormIsAskedAgainAtOnceThenRefused() {
        // The user takes the Environment row's first option, another value (there is no "No header" option), and types
        // nothing: refused with the reason in the same call, asked again once.
        final Map<String, Object> mapping = headersAnswered();
        world.forms = true;
        world.chatPlace = new ChatTalk();
        world.answers.put("Environment", EventSourceForm.OTHER);

        final String refused = String.valueOf(world.call(save, Map.of("mapping", mapping, "build", BUILD, "name",
                "W", "sample", RECORDS)).get("error"));

        assertThat(refused).startsWith("The user's answer was refused again: System/Environment: '"
                                       + EventSourceForm.OTHER + "' was chosen, but nothing was typed.");
        assertThat(EventSourceForms.firsts(world)).hasSize(2)
                .last()
                .asString()
                .contains("Asked again: System/Environment: '" + EventSourceForm.OTHER + "' was chosen");
    }

    @Test
    void aSaveFinishingTheDraftsStepAsksTheFallbackOfAFieldItsSampleLeavesEmptyInTheFieldsRow() {
        // The save's form, where the draft never finished its step, reads its own sample's records as the draft does,
        // so a field some records leave empty is asked its fallback in its row.
        final Map<String, Object> mapping = headersAnswered("Prod");
        world.forms = true;
        world.answers.put(DEVICE_FALLBACK, "gw-unknown");
        world.answers.put("Generator", "Header 'Generator': logstash");

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", GAPS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("title=" + DEVICE_FALLBACK + ", or another host name",
                "title=Device/HostName,", "Record field 'host'")
                .doesNotContain("sampled records");
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains("gw-unknown");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("Device/HostName=field:host|gw-unknown");
    }

    @Test
    void theDraftsSystemNameIsSuggestedInTheSavesFormWhereTheDraftNeverFinishedItsStep() {
        // The agent's system_name settles nothing unasked, at the save as at the draft.
        final Map<String, Object> mapping = headersAnswered("Prod");
        world.forms = true;
        world.answers.put("Generator", "Header 'Generator': logstash");

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("title=System/Name", "default='Web shop' (suggested)",
                "x-stroom-source=suggested");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Name=Web shop");
    }

    @Test
    void theAgentsOwnSystemValuesFromADraftThatStoppedBeforeItsFormsArePreselectedInTheSavesForm() {
        // A draft given system_name and environment where forms can be shown, stopping before its forms for the
        // agent's suggestions, which the agent never gives: the values are the agent's, not the build's, so the save
        // finishing the step pre-selects them in its form for the user to confirm or change, rather than asking the
        // elements as though nothing were given.
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of());
        world.forms = true;
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app", "environment", "Staging"));
        assertThat(drafted).as(String.valueOf(drafted)).containsKey("event_source_proposals_wanted");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow()).asString()
                .contains("done=false");
        assertThat(EventSourceForms.shown(world)).doesNotContain("title=System/Name");
        world.answers.put("Generator", "Header 'Generator': logstash");

        final Map<String, Object> saved = world.call(save, Map.of("mapping", JsonValues.mapOrEmpty(
                drafted.get("mapping")), "build", BUILD, "name", "W", "sample", RECORDS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(EventSourceForms.shown(world)).contains("title=System/Name", "default='Web shop' (suggested)",
                "default='Staging' (suggested)");
        // The user took them (the defaults): the build's now.
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Name=Web shop", "Staging");
    }

    @Test
    void aFinishedDraftStepIsNotAskedAgainAtTheSave() {
        headersListed("Prod");
        world.forms = true;
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "environment", "Prod", "source_name", "Web shop app",
                EventSourceForm.HEADERS_ARG, Map.of(), EventSourceForm.PROPOSALS_ARG, Map.of()));
        assertThat(world.labelled).anyMatch(EventSourceForms.ANY);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow())
                .isEqualTo(Map.of("done", true));
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();

        world.call(save, Map.of("mapping", drafted.get("mapping"), "build", BUILD, "name", "W", "sample", RECORDS));

        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
    }

    @Test
    void aSaveFormDeclinedGoesOnAsDraftedAndIsNotAskedAgainUntilTheUserSaysSomethingNew() {
        final Map<String, Object> mapping = headersAnswered("Prod");
        world.forms = true;
        final ChatTalk talk = new ChatTalk();
        world.chatPlace = talk;
        world.declined.add(EventSourceForms.FORM);

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        // The draft's System/Name, the agent's, asked as suggested too.
        assertThat(JsonValues.strings(saved.get("warnings"))).anySatisfy(warning -> assertThat(warning)
                .isEqualTo("The user declined to give System/Name, Generator in the EventSource form: left as "
                           + "drafted."));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.DECLINED)).isPresent();
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));

        // Saved again with nothing new from the user: not asked.
        talk.agentReplies();
        world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample", RECORDS));
        assertThat(EventSourceForms.firsts(world)).hasSize(1);

        // The user speaks: the step finished, the draft's answers stand; nothing asked again at the save.
        talk.userAsks();
        world.declined.clear();
        world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample", RECORDS));
        assertThat(EventSourceForms.firsts(world)).hasSize(1);
    }

    @Test
    void withoutAChatPlaceADeclinedSaveFormIsNeverAskedAgain() {
        // An MCP client: where the chat stands isn't known, so only event_source_choices settles it.
        final Map<String, Object> mapping = headersAnswered("Prod");
        world.forms = true;
        world.declined.add(EventSourceForms.FORM);
        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        world.declined.clear();

        world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample", RECORDS));

        assertThat(EventSourceForms.firsts(world)).hasSize(1);
    }

    @Test
    void withoutFormsTheSaveSaysWhatToAskAndTheChatsAnswerFinishesTheStep() {
        final Map<String, Object> mapping = headersAnswered();

        // The schema requires the Environment: refused, the rows to ask in the chat with the headers offered.
        final String refused = String.valueOf(world.call(save, Map.of("mapping", mapping, "build", BUILD, "name",
                "W", "sample", RECORDS)).get("error"));

        assertThat(refused).startsWith("Nothing was saved").contains("EventSource values for the user to settle",
                "System/Environment: Header 'Environment'",
                EventSourceForm.CHOICES_ARG);

        final Map<String, Object> answered = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name",
                "W", "sample", RECORDS, EventSourceForm.CHOICES_ARG, Map.of("System/Name", "Web shop",
                        "System/Environment", "meta:Environment|Production", "Generator", "meta:Generator")));

        assertThat(answered).as(String.valueOf(answered)).containsKey("saved");
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(answered.get("saved")).get("uuid"));
        assertThat(JsonValues.strings(answered.get("warnings")))
                .noneSatisfy(warning -> assertThat(warning).startsWith("EventSource values for the user to settle"))
                .noneSatisfy(warning -> assertThat(warning).contains("wasn't used"));
        assertThat(world.xslt(uuid).getData()).contains("stroom:meta('Environment')", "stroom:meta('Generator')");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow())
                .isEqualTo(Map.of("done", true));
    }

    @Test
    void anAnswerForAnElementAlreadyWrittenOrWrittenByNothingIsSaidNotUsed() {
        final Map<String, Object> saved = world.call(save, Map.of("mapping", TranslationWorld.mapping(), "build",
                VPN, "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("Generator", "acme",
                        "System/Organisation", "Acme")));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(JsonValues.strings(saved.get("warnings"))).contains(
                "EventSource/Generator is already written as 'vpnd': the answer 'acme' wasn't used (change it with "
                + "changes=).",
                "Nothing in the mapping writes EventSource/System/Organisation, so the answer 'Acme' wasn't used (add "
                + "it with changes=).");
        // Kept with the build, as given.
        assertThat(world.world.records().draftChoice(VPN, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("Generator=acme");
    }

    @Test
    void aFallbackForEntriesKeepingTheirOwnDefaultIsSaidNotUsed() {
        world.world.guard().buildFolder(VPN);

        final Map<String, Object> saved = world.call(save, Map.of("mapping", TranslationWorld.mapping(), "build",
                VPN, "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("Device/HostName",
                        "field:host|vpn-gateway")));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(JsonValues.strings(saved.get("warnings"))).contains("EventSource/Device/HostName keeps its own "
                                                                       + "default 'unknown': the fallback "
                                                                       + "'vpn-gateway' wasn't used.");
    }

    @Test
    void anAnswerForAnElementTheSitesSharedTemplateWritesIsSaidOnTheCallThatGivesItOnly() {
        // The generator writes no entry of the mapping's below a shared call's element (it would be written twice),
        // so there is nothing to hold the answer. Said once, not at every save.
        final String href = siteDevice();
        final Map<String, Object> mapping = withSiteDevice(href);
        final String said = "The site's shared template device (" + href + ") writes EventSource/Device/HostName, "
                            + "so the user's answer for it wasn't used (no entry of the mapping is written there).";

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", VPN, "name", "S",
                "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("Device/HostName", "vpn-gateway")));

        assertThat(JsonValues.strings(saved.get("warnings"))).as(String.valueOf(saved)).contains(said);
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        final Map<String, Object> again = world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample",
                LOGINS));
        assertThat(again).as(String.valueOf(again)).containsKey("saved");
        assertThat(JsonValues.strings(again.get("warnings"))).doesNotContain(said);
    }

    @Test
    void aFallbackGivenAtTheDraftIsKeptWithTheBuildAndTheSaveAppliesItAskingNothing() {
        // The save reads the build's answers, never stepping history. The agent's mapping lost the default; the save
        // writes it again from the answer kept.
        Mockito.when(world.sampleStreamTexts.read(List.of(8L))).thenReturn(new SampleStreamTexts.Texts(
                Map.of("stream 8", GAPS), List.of()));
        world.forms = true;
        world.answers.put(DEVICE_FALLBACK, "gw-unknown");
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(8), "build", BUILD,
                "system_name", "Web shop", "environment", "Prod", "source_name", "Web shop app",
                EventSourceForm.PROPOSALS_ARG, Map.of()));
        final Map<String, Object> mapping = JsonValues.mapOrEmpty(drafted.get("mapping"));
        final List<Map<String, Object>> common = new ArrayList<>();
        JsonValues.maps(mapping.get("common")).forEach(entry -> {
            final Map<String, Object> copy = new LinkedHashMap<>(entry);
            if ("EventSource/Device/HostName".equals(copy.get("path"))) {
                assertThat(copy.remove("default")).isEqualTo("gw-unknown");
            }
            common.add(copy);
        });
        mapping.put("common", common);
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", GAPS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains("gw-unknown");
    }

    @Test
    void anOldBuildsEmptyElementNoteIsNeverRead() {
        // step_sample's note of an empty element can go stale; a build holding one is not asked a fallback from it.
        world.world.guard().buildFolder(VPN);
        world.world.records().rememberDraftChoice(VPN, "event_source_empty", Map.of("Device", 3));
        world.forms = true;

        final Map<String, Object> saved = world.call(save, Map.of("mapping", withoutDefaults(), "build", VPN,
                "name", "S", "sample", LOGINS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
    }

    @Test
    void aRecordFieldGivenAsAPlainValueFallbackIsRefusedAndASourceWithAFallbackSaves() {
        world.world.guard().buildFolder(VPN);

        final Map<String, Object> refused = world.call(save, Map.of("mapping", withoutDefaults(), "build", VPN,
                "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("Device/HostName",
                        "field:host|user")));

        assertThat(String.valueOf(refused.get("error"))).as("%s", refused).startsWith("Nothing was saved")
                .contains("'user' is a record field", "field:host|field:user");
        assertThat(world.xslt("S")).isNull();

        final Map<String, Object> saved = world.call(save, Map.of("mapping", withoutDefaults(), "build", VPN,
                "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("Device/HostName",
                        "field:host|vpn-gateway")));

        assertThat(saved).as("%s", saved).containsKey("saved");
        assertThat(JsonValues.strings(saved.get("warnings"))).noneSatisfy(warning -> assertThat(warning)
                .contains("wasn't used"));
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains("vpn-gateway");
        // Kept: the next save writes it again, asking nothing.
        world.forms = true;
        assertThat(world.call(save, Map.of("mapping", withoutDefaults(), "uuid", uuid, "sample", LOGINS)))
                .containsKey("saved");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        assertThat(world.xslt(uuid).getData()).contains("vpn-gateway");
    }

    // The test mapping with no entry's default: Device left to its records.
    private static Map<String, Object> withoutDefaults() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Map<String, Object>> common = new ArrayList<>();
        JsonValues.maps(mapping.get("common")).forEach(entry -> {
            final Map<String, Object> copy = new LinkedHashMap<>(entry);
            copy.remove("default");
            common.add(copy);
        });
        mapping.put("common", common);
        return mapping;
    }

    @Test
    void theDraftNeverAsksAnElementTheSitesSharedTemplateWritesAndSaysAnAnswerForItNotUsed() {
        // The generator can't override the template, so asking would be pointless.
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

        headersListed("Prod");

        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "environment", "Prod", "source_name", "Web shop app",
                EventSourceForm.HEADERS_ARG, Map.of(), EventSourceForm.CHOICES_ARG,
                Map.of("Device/HostName", "web-gw")));

        final List<String> notes = JsonValues.strings(drafted.get("notes"));
        assertThat(notes).as(String.valueOf(drafted)).noneSatisfy(note -> assertThat(note)
                .startsWith("EventSource values for the user to settle").contains("Device/"));
        assertThat(notes).as(String.valueOf(drafted)).contains("The site's shared template event-source-meta "
                                                               + "(Event-Source-Meta) writes EventSource/Device/"
                                                               + "HostName, so the user's answer for it wasn't used "
                                                               + "(no entry of the mapping is written there).");
        assertThat(JsonValues.maps(JsonValues.mapOrEmpty(drafted.get("mapping")).get("common")))
                .noneSatisfy(entry -> assertThat(String.valueOf(entry.get("path"))).startsWith("EventSource/Device"));
    }

    @Test
    void choicesGivenWithoutABuildAreSaidNotTaken() {
        final Map<String, Object> checked = world.call(save, Map.of("mapping", TranslationWorld.mapping(), "sample",
                LOGINS, EventSourceForm.CHOICES_ARG, Map.of("System/Environment", "Prod")));

        assertThat(JsonValues.strings(checked.get("warnings"))).as(String.valueOf(checked)).contains(
                EventSourceForm.CHOICES_ARG + " wasn't taken: the user's answers are kept with a build, and this "
                + "call names none (give build, or the uuid of an XSLT in one, with them).");
    }

    @Test
    void anotherValueLeftBlankInTheSavesOwnFormIsAskedAgainAtOnceThenRefused() {
        // The save's check (no draft step left): the form was shown, so "no form could be shown" would be wrong; an
        // option needing typed text sent blank is refused with the reason in the same call.
        world.forms = true;
        world.answers.put("Environment", EventSourceForm.OTHER);

        final String refused = String.valueOf(world.call(save, Map.of("mapping", withoutEnvironment(), "build", VPN,
                "name", "S", "sample", LOGINS)).get("error"));

        assertThat(EventSourceForms.intros(world)).hasSize(2).last().asString().contains("Asked again: "
                                                                                       + "System/Environment: '"
                                                                                       + EventSourceForm.OTHER
                                                                                       + "' was chosen, but "
                                                                                       + "nothing was typed.");
        assertThat(refused).startsWith("The user's answer was refused again: System/Environment: '"
                                       + EventSourceForm.OTHER + "' was chosen, but nothing was typed.")
                .contains(EventSourceForm.CHOICES_ARG);
    }

    @Test
    void whatTheCheckSaidOfTheAnswersComesWithARefusal() {
        final String refused = String.valueOf(world.call(save, Map.of("mapping", withoutEnvironment(), "build", VPN,
                "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("System/Organisation", "Acme")))
                .get("error"));

        assertThat(refused).startsWith("Nothing was saved").contains("Nothing in the mapping writes "
                                                                     + "EventSource/System/Organisation, so the "
                                                                     + "answer 'Acme' wasn't used");
    }

    @Test
    void whatTheCheckSaidOfTheAnswersComesWithAReviewRound() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Object> events = new ArrayList<>(JsonValues.listOrEmpty(mapping.get("events")));
        final Map<String, Object> rest = new LinkedHashMap<>(JsonValues.mapOrEmpty(events.get(1)));
        rest.put("allow_unknown", "status lines carry no activity");
        events.set(1, rest);
        mapping.put("events", events);

        final Map<String, Object> shown = world.call(save, Map.of("mapping", mapping, "build", VPN, "name", "N",
                "sample", LOGINS + "2026-09-28T10:04:00.000Z,status,,,,ws01,0\n", EventSourceForm.CHOICES_ARG,
                Map.of("System/Organisation", "Acme")));

        assertThat(shown.get("status")).as(String.valueOf(shown)).isEqualTo("needs_review");
        assertThat(JsonValues.strings(shown.get("warnings"))).anySatisfy(warning -> assertThat(warning)
                .startsWith("Nothing in the mapping writes EventSource/System/Organisation"));
    }

    @Test
    void choicesGivenToASaveFinishingTheDraftsStepArePreselectedNotSettledUnasked() {
        // At the save as at the draft: the agent's choices given before the form was shown are pre-selected in it (its
        // default), for the user to confirm or change.
        final Map<String, Object> mapping = headersAnswered();
        world.forms = true;
        world.answers.put("Environment", "Header 'Environment' (2 values, e.g. Production)");

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS, EventSourceForm.CHOICES_ARG, Map.of("System/Environment",
                        "meta:Environment|Production", "Generator", "Acme agent")));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        final String shown = EventSourceForms.shown(world);
        assertThat(shown).contains("default=Header 'Environment', else 'Production'",
                "default='Acme agent' (suggested)");
        // The Environment the user changed is the build's; the Generator they confirmed.
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=meta:Environment,", "Generator=Acme agent")
                .doesNotContain("Production");
    }

    @Test
    void aChoiceGivenToTheSavesOwnFormBeforeItWasShownIsPreselected() {
        world.forms = true;

        final Map<String, Object> saved = world.call(save, Map.of("mapping", withoutEnvironment(), "build", VPN,
                "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("System/Environment", "Prod")));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.labelled).anyMatch(EventSourceForms.ANY);
        assertThat(EventSourceForms.shown(world)).contains("default='Prod' (suggested)");
        assertThat(world.world.records().draftChoice(VPN, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=Prod");
    }

    @Test
    void aChoiceNoFormOfTheSaveShowsIsTakenAsBefore() {
        // The element is written already, so no form of the save asks it: there is nothing to pre-select it in.
        world.forms = true;

        final Map<String, Object> saved = world.call(save, Map.of("mapping", TranslationWorld.mapping(), "build",
                VPN, "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("Generator", "acme")));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        assertThat(JsonValues.strings(saved.get("warnings"))).contains("EventSource/Generator is already written as "
                                                                       + "'vpnd': the answer 'acme' wasn't used "
                                                                       + "(change it with changes=).");
        assertThat(world.world.records().draftChoice(VPN, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("Generator=acme");
    }

    @Test
    void aChoiceGivenToTheSaveWhereNoFormCanBeShownIsSettled() {
        final Map<String, Object> saved = world.call(save, Map.of("mapping", withoutEnvironment(), "build", VPN,
                "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("System/Environment", "Prod")));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        assertThat(world.world.records().draftChoice(VPN, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=Prod");
    }

    @Test
    void aChoiceGivenToTheSaveAfterItsFormWasDeclinedIsSettled() {
        world.forms = true;
        final ChatTalk talk = new ChatTalk();
        world.chatPlace = talk;
        world.declined.add("EventSource System");
        assertThat(String.valueOf(world.call(save, Map.of("mapping", withoutEnvironment(), "build", VPN, "name",
                "S", "sample", LOGINS)).get("error"))).contains("declined");

        talk.userAsks();
        world.declined.clear();
        world.asked.clear();
        world.labelled.clear();
        world.askedFor.clear();
        final Map<String, Object> saved = world.call(save, Map.of("mapping", withoutEnvironment(), "build", VPN,
                "name", "S", "sample", LOGINS, EventSourceForm.CHOICES_ARG, Map.of("System/Environment", "Prod")));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        assertThat(world.world.records().draftChoice(VPN, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=Prod");
    }

    @Test
    void aSaveWritingOnlyADeviceLocationAsksDevice() {
        // A Device/Location value says where the device is, not which it is, so the save's form still asks Device.
        world.forms = true;
        world.answers.put("Device", EventSourceForm.OTHER);
        world.answers.put("Which Device value", "Device/Name");
        world.answers.put("Type the value", "Acme VPN gateway");

        final Map<String, Object> saved = world.call(save, Map.of("mapping", withDeviceLocationOnly(), "build", VPN,
                "name", "S", "sample", LOGINS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(EventSourceForms.shown(world)).contains("title=Device,");
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains("Acme VPN gateway", "Sydney");
    }

    // The test mapping with its Device's only value a location.
    private static Map<String, Object> withDeviceLocationOnly() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.removeIf(entry -> String.valueOf(entry.get("path")).startsWith("EventSource/Device/"));
        common.add(Map.of("path", "EventSource/Device/Location/Site", "value", "Sydney"));
        mapping.put("common", common);
        return mapping;
    }

    // The site's Device template, in the build's folder; its href.
    private String siteDevice() {
        world.world.guard().buildFolder(VPN);
        world.world.add(XsltDoc.TYPE, "Site Device", world.world.folder("System/Shared").uuid, "u-device");
        world.world.docs.put("u-device", XsltDoc.builder().uuid("u-device").name("Site Device")
                .data("<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"3.0\">"
                      + "<xsl:template name=\"device\"><Device><HostName>h</HostName></Device></xsl:template>"
                      + "</xsl:stylesheet>").build());
        return SourceTypeGroups.href("u-device", "Site Device");
    }

    // The test mapping with the site's Device template called in place of its own Device entries.
    private static Map<String, Object> withSiteDevice(final String href) {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.removeIf(entry -> String.valueOf(entry.get("path")).startsWith("EventSource/Device/"));
        mapping.put("common", common);
        mapping.put("shared", List.of(Map.of("href", href, "template", "device", "at", "EventSource/Device")));
        return mapping;
    }

    // The test mapping without its System/Environment, which the schema requires.
    private static Map<String, Object> withoutEnvironment() {
        final Map<String, Object> mapping = TranslationWorld.mapping();
        final List<Map<String, Object>> common = new ArrayList<>(JsonValues.maps(mapping.get("common")));
        common.removeIf(entry -> "EventSource/System/Environment".equals(entry.get("path")));
        mapping.put("common", common);
        return mapping;
    }

    // The draft without a proposal: the headers listed for the agent to match, its EventSource step
    // left unfinished. The draft's mapping.
    private Map<String, Object> headersListed() {
        return headersListed(null);
    }

    // The same, the user's Environment given to the draft where not null.
    private Map<String, Object> headersListed(final String environment) {
        final boolean forms = world.forms;
        world.forms = false;
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app"));
        if (environment != null) {
            args.put("environment", environment);
        }
        final Map<String, Object> drafted = world.call(draft, args);
        assertThat(drafted).containsKey("meta_headers");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow()).asString()
                .contains("done=false");
        world.forms = forms;
        return JsonValues.mapOrEmpty(drafted.get("mapping"));
    }

    // The parts carrying a classification header too: listed, then matched (the classification to an optional element)
    // on a draft that asks the agent for its suggestions, which it never gives: the step left unfinished. The second
    // draft's mapping; forms shown from here.
    private Map<String, Object> optionalMatched() {
        final Map<String, String> first = new LinkedHashMap<>();
        first.put("Environment", "Production");
        first.put("Generator", "logstash");
        first.put("MySecurityClassification", "OFFICIAL");
        final Map<String, String> second = new LinkedHashMap<>(first);
        second.put("Environment", "Test");
        Mockito.when(world.sampleStreamTexts.partHeaders(List.of(7L))).thenReturn(List.of(first, second));
        headersListed();
        world.forms = true;
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app", EventSourceForm.HEADERS_ARG,
                Map.of("Environment", "System/Environment", "Generator", "Generator", "MySecurityClassification",
                        "System/Classification/Text")));
        assertThat(drafted).as(String.valueOf(drafted)).containsKey(EventSourceStep.WANTED_KEY);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow()).asString()
                .contains("done=false");
        assertThat(world.labelled).noneMatch(EventSourceForms.ANY);
        return JsonValues.mapOrEmpty(drafted.get("mapping"));
    }

    // The headers listed, then the agent's answer that none fits an element ({}) drafted again where no form can be
    // shown: its EventSource step still unfinished. The second draft's mapping.
    private Map<String, Object> headersAnswered() {
        return headersAnswered(null);
    }

    // The same, the user's Environment given to the drafts where not null.
    private Map<String, Object> headersAnswered(final String environment) {
        headersListed(environment);
        final boolean forms = world.forms;
        world.forms = false;
        final Map<String, Object> args = new LinkedHashMap<>(Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "source_name", "Web shop app", EventSourceForm.HEADERS_ARG, Map.of()));
        if (environment != null) {
            args.put("environment", environment);
        }
        final Map<String, Object> drafted = world.call(draft, args);
        assertThat(drafted).as(String.valueOf(drafted)).doesNotContainKey("error");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow()).asString()
                .contains("done=false");
        world.forms = forms;
        return JsonValues.mapOrEmpty(drafted.get("mapping"));
    }
}
