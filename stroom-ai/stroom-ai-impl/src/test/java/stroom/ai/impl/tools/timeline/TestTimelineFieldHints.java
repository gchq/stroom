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

package stroom.ai.impl.tools.timeline;

import stroom.ai.impl.tools.instructions.InstructionRules;
import stroom.ai.impl.tools.timeline.TimelineFields.Found;
import stroom.ai.impl.tools.timeline.TimelineFields.Origin;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/// A flat index's likely fields, by each thing's own words, never used unasked.
class TestTimelineFieldHints {

    private static final List<String> FLAT = List.of("EventTime", "UserName", "Host", "EventCode", "Object",
            "Text", "Process", "process.command_line", "StreamId", "EventId", "SessionId");
    private static final Set<String> SKIP = Set.of("EventTime", "StreamId", "EventId");

    @Test
    void eachThingNotMappedIsMatchedByItsOwnWordsWithAtMostOneMore() {
        final Map<String, List<String>> hints = TimelineFieldHints.unmapped(Map.of(), FLAT, SKIP);

        assertThat(hints).containsExactly(
                Map.entry(InstructionRules.USER_FIELD, List.of("UserName")),
                Map.entry(InstructionRules.EVENT_TYPE_FIELD, List.of("EventCode")),
                Map.entry(InstructionRules.HOST_FIELD, List.of("Host")),
                Map.entry(InstructionRules.OBJECT_FIELD, List.of("Object")),
                // The command line has two words more than 'process': not the process.
                Map.entry(InstructionRules.APPLICATION_FIELD, List.of("Process")),
                Map.entry(InstructionRules.TEXT_FIELD, List.of("Text")),
                Map.entry(InstructionRules.SESSION_FIELD, List.of("SessionId")));
    }

    @Test
    void aThingMappedOrAFieldTakenIsNotNamedAndTheNoteSaysWhatToGive() {
        final Map<String, List<String>> hints = TimelineFieldHints.unmapped(Map.of(InstructionRules.USER_FIELD,
                new Found("UserName", Origin.CALL, null)), List.of("EventTime", "UserName", "Host", "EventCode"),
                SKIP);

        assertThat(hints).containsOnlyKeys(InstructionRules.EVENT_TYPE_FIELD, InstructionRules.HOST_FIELD);
        assertThat(TimelineFieldHints.without(hints, List.of("EventCode"))).containsOnlyKeys(
                InstructionRules.HOST_FIELD);
        assertThat(TimelineFieldHints.said(hints)).isEqualTo("not mapped: event type (maybe EventCode), host "
                                                             + "(maybe Host); give them in the call's sources "
                                                             + "({index, eventTypeField, host}) or an AGENTS doc's "
                                                             + "## Fields lines");
        assertThat(TimelineFieldHints.said(Map.of())).isNull();
        assertThat(TimelineFieldHints.unmapped(Map.of(), List.of(), SKIP)).isEmpty();
    }

    @Test
    void anObjectOrTitlesLikelyFieldsAreItsHintsThenTextFieldsNothingElseTakes() {
        final Map<String, List<String>> hints = Map.of(InstructionRules.OBJECT_FIELD, List.of("Object"),
                InstructionRules.HOST_FIELD, List.of("Host"));

        // The hint first; then the text fields in the index's order, without those taken or likely for another
        // thing; at most three.
        assertThat(TimelineFieldHints.contentFields(hints, List.of("UserName", "Host", "Category", "Object",
                "Source", "Detail"), List.of("UserName"))).containsExactly("Object", "Category", "Source");
        // No hint: by what the index says of its fields alone.
        assertThat(TimelineFieldHints.contentFields(Map.of(), List.of("UserName", "Url"), List.of("UserName")))
                .containsExactly("Url");
        assertThat(TimelineFieldHints.contentFields(Map.of(), List.of("UserName"), List.of("UserName"))).isEmpty();
    }

    @Test
    void theNoteOfNoObjectOrTitleSaysWhatToGive() {
        // Said of the call, not the index: eval case 114 (2026-12-06), the agent told the user the index had no
        // object field, though it has Object.
        assertThat(TimelineFieldHints.noContent(List.of("Object", "Category"))).isEqualTo(
                "this call mapped no object or title field, so its events have nothing to group into tasks or "
                + "themes (maybe Object or Category; give one in the call's sources ({index, object} or {index, "
                + "title}))");
        assertThat(TimelineFieldHints.noContent(List.of())).isEqualTo(
                "this call mapped no object or title field, so its events have nothing to group into tasks or "
                + "themes (give one in the call's sources ({index, object} or {index, title}))");
    }

    @Test
    void theNoteOfNoUserNamesTheOtherThingsNotMappedSoOneCallCanGiveThemAll() {
        final Map<String, List<String>> hints = new LinkedHashMap<>();
        hints.put(InstructionRules.USER_FIELD, List.of("UserName"));
        hints.put(InstructionRules.HOST_FIELD, List.of("Host"));
        hints.put(InstructionRules.OBJECT_FIELD, List.of("Object"));
        hints.put(InstructionRules.TITLE_FIELD, List.of("WindowTitle", "Title"));
        assertThat(TimelineFieldHints.noUser(hints)).isEqualTo(
                "no field holding the user was found (maybe UserName); also not mapped: host (maybe Host), object "
                + "(maybe Object), title (maybe WindowTitle or Title); give sources [{index, user, host, object, "
                + "title}], or ## Fields lines in the AGENTS doc where it is");
        // Only the user's.
        assertThat(TimelineFieldHints.noUser(Map.of(InstructionRules.USER_FIELD, List.of("UserName")))).isEqualTo(
                "no field holding the user was found (maybe UserName); give sources [{index, user}], or a ## Fields "
                + "line in the AGENTS doc where it is");
        // No likely user field, other things likely.
        assertThat(TimelineFieldHints.noUser(Map.of(InstructionRules.HOST_FIELD, List.of("Host")))).isEqualTo(
                "no field holding the user was found; also not mapped: host (maybe Host); give sources [{index, "
                + "user, host}], or ## Fields lines in the AGENTS doc where it is");
        assertThat(TimelineFieldHints.noUser(Map.of())).isEqualTo(
                "no field holding the user was found; give sources [{index, user}], or a ## Fields line in the "
                + "AGENTS doc where it is");
    }
}
