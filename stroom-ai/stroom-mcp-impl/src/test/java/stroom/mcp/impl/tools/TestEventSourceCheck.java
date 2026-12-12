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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// build_translation_xslt's EventSource check: the draft's form asked at the save where no draft of the build
/// finished its EventSource step (decided by the user 2026-12-12).
class TestEventSourceCheck {

    private static final String BUILD = "web-v1";
    private static final String RECORDS = """
            {"time": "2026-10-01T10:00:00Z", "host": "web01", "user": "alice", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "host": "web02", "user": "bob", "action": "logout"}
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
    void aDraftStepNeverFinishedIsAskedInTheSavesFormWithTheHeadersOffered() {
        // Seen in Haiku evals 01 and 56: the draft listed the headers for the agent to match, the agent never drafted
        // again, so no form was shown and it asked the Environment itself.
        final Map<String, Object> mapping = headersListed();
        world.forms = true;
        world.answers.put("System/Environment: ", "");
        world.answers.put("System/Environment", "Header 'Environment': Production (1 part), Test (1 part)");
        world.answers.put("Generator: ", "");
        world.answers.put("Generator", "Header 'Generator': logstash (2 parts)");

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(world.asked).filteredOn(EventSourceForm.INTRO::equals).hasSize(1);
        final String shown = String.valueOf(world.formsShown.get(world.asked.indexOf(EventSourceForm.INTRO)));
        // The draft's rows, each header no element was matched to offered on them; a row with no option of its own
        // proposes the typed value, never a header.
        assertThat(shown).contains("title=System/Environment,", "title=Generator,",
                "Header 'Environment': Production (1 part), Test (1 part)", "Header 'Generator': logstash (2 parts)",
                EventSourceForm.NO_HEADER).doesNotContain("title=Device/HostName,");
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        assertThat(world.xslt(uuid).getData()).contains("stroom:meta('Environment')", "stroom:meta('Generator')");
        // Kept as the draft keeps them, and the step finished: the next save asks nothing.
        assertThat(world.world.records().draftChoice(BUILD, EventSourceForm.KEPT_KEY).orElseThrow()).asString()
                .contains("System/Environment=meta:Environment", "Generator=meta:Generator");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow())
                .isEqualTo(Map.of("done", true));
        world.asked.clear();
        assertThat(world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample", RECORDS)))
                .containsKey("saved");
        assertThat(world.asked).doesNotContain(EventSourceForm.INTRO);
    }

    @Test
    void aFinishedDraftStepIsNotAskedAgainAtTheSave() {
        headersListed("Prod");
        world.forms = true;
        final Map<String, Object> drafted = world.call(draft, Map.of("stream_ids", List.of(7), "build", BUILD,
                "system_name", "Web shop", "environment", "Prod", "source_name", "Web shop app",
                EventSourceForm.HEADERS_ARG, Map.of()));
        assertThat(world.asked).contains(EventSourceForm.INTRO);
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow())
                .isEqualTo(Map.of("done", true));
        world.asked.clear();

        world.call(save, Map.of("mapping", drafted.get("mapping"), "build", BUILD, "name", "W", "sample", RECORDS));

        assertThat(world.asked).doesNotContain(EventSourceForm.INTRO);
    }

    @Test
    void aSaveFormDeclinedGoesOnAsDraftedAndIsNotAskedAgainUntilTheUserSaysSomethingNew() {
        final Map<String, Object> mapping = headersListed("Prod");
        world.forms = true;
        final ChatTalk talk = new ChatTalk();
        world.chatPlace = talk;
        world.declined.add(EventSourceForm.INTRO);

        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));

        assertThat(saved).as(String.valueOf(saved)).containsKey("saved");
        assertThat(JsonValues.strings(saved.get("warnings"))).anySatisfy(warning -> assertThat(warning)
                .isEqualTo("The user declined to give Generator in the EventSource form: left as drafted."));
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.DECLINED)).isPresent();
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));

        // Saved again with nothing new from the user: not asked.
        talk.agentReplies();
        world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample", RECORDS));
        assertThat(world.asked).filteredOn(EventSourceForm.INTRO::equals).hasSize(1);

        // The user speaks: the step finished, the draft's answers stand; nothing asked again at the save.
        talk.userAsks();
        world.declined.clear();
        world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample", RECORDS));
        assertThat(world.asked).filteredOn(EventSourceForm.INTRO::equals).hasSize(1);
    }

    @Test
    void withoutAChatPlaceADeclinedSaveFormIsNeverAskedAgain() {
        // An MCP client: where the chat stands isn't known, so only event_source_choices settles it.
        final Map<String, Object> mapping = headersListed("Prod");
        world.forms = true;
        world.declined.add(EventSourceForm.INTRO);
        final Map<String, Object> saved = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name", "W",
                "sample", RECORDS));
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(saved.get("saved")).get("uuid"));
        world.declined.clear();

        world.call(save, Map.of("mapping", mapping, "uuid", uuid, "sample", RECORDS));

        assertThat(world.asked).filteredOn(EventSourceForm.INTRO::equals).hasSize(1);
    }

    @Test
    void withoutFormsTheSaveSaysWhatToAskAndTheChatsAnswerFinishesTheStep() {
        final Map<String, Object> mapping = headersListed();

        // The schema requires the Environment: refused, the rows to ask in the chat with the headers offered.
        final String refused = String.valueOf(world.call(save, Map.of("mapping", mapping, "build", BUILD, "name",
                "W", "sample", RECORDS)).get("error"));

        assertThat(refused).startsWith("Nothing was saved").contains("EventSource values for the user to settle",
                "System/Environment: " + EventSourceForm.NO_HEADER + " or Header 'Environment'",
                EventSourceForm.CHOICES_ARG);

        final Map<String, Object> answered = world.call(save, Map.of("mapping", mapping, "build", BUILD, "name",
                "W", "sample", RECORDS, EventSourceForm.CHOICES_ARG, Map.of("System/Environment",
                        "meta:Environment|Production", "Generator", "meta:Generator")));

        assertThat(answered).as(String.valueOf(answered)).containsKey("saved");
        final String uuid = String.valueOf(JsonValues.mapOrEmpty(answered.get("saved")).get("uuid"));
        assertThat(JsonValues.strings(answered.get("warnings")))
                .noneSatisfy(warning -> assertThat(warning).startsWith("EventSource values for the user to settle"));
        assertThat(world.xslt(uuid).getData()).contains("stroom:meta('Environment')", "stroom:meta('Generator')");
        assertThat(world.world.records().draftChoice(BUILD, EventSourceAnswers.STEP).orElseThrow())
                .isEqualTo(Map.of("done", true));
    }

    // The draft without a proposal, as Haiku's was: the headers listed for the agent to match, its EventSource step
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
}
