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

package stroom.ai.impl.tools.skills;

import stroom.ai.impl.tools.StrictSchemas;
import stroom.ai.impl.workspace.Findings;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A model judgement's answer ([SkillJudgement]): compact arrays of a finding's values, as asked, or the objects a
/// model may still answer with, each read into the findings convention's columns.
class TestSkillJudgement {

    // What the model was given: events 1:2 and 1:3, and a timeline's folder.
    private static final String GIVEN = """
            ### Step 1: esql_query {...}
            time,StreamId,EventId
            2026-01-01T02:00:00Z,1,2
            Large upload at 1:3
            ### File /outputs/timelines/jbloggs/timeline.json (written by the calls)
            """;

    @Test
    void aCompactFindingIsReadIntoTheConventionsColumns() {
        final List<List<String>> rows = SkillJudgement.findings(SkillJudgement.read("""
                {"findings": [["unusual_transfer", "2026-01-01T02:00:00Z", "", "Proxy", "1:2;1:3",
                "large upload at night", "medium"]]}"""), "jbloggs", "Exfiltration", GIVEN).rows();

        assertThat(rows).singleElement().isEqualTo(List.of("unusual_transfer", "jbloggs", "2026-01-01T02:00:00Z",
                "", "Proxy", "1:2;1:3", "large upload at night", "medium", "Exfiltration"));
        assertThat(Findings.COLUMNS).hasSize(rows.getFirst().size());
    }

    @Test
    void theKeyedFormIsStillReadAndAnEntryOfNeitherFormIsRefused() {
        final List<List<String>> rows = SkillJudgement.findings(SkillJudgement.read("""
                {"findings": [{"indicator": "unusual_transfer", "evidence": "1:2", "why": "large upload",
                "confidence": "high"}]}"""), "jbloggs", "Exfiltration", GIVEN).rows();

        assertThat(rows).singleElement().isEqualTo(List.of("unusual_transfer", "jbloggs", "", "", "", "1:2",
                "large upload", "high", "Exfiltration"));
        assertThatThrownBy(() -> SkillJudgement.read("{\"findings\": [\"x\"]}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("a finding in the model's answer wasn't an array or an object");
    }

    @Test
    void anAnswerThatIsntFindingsCantBeRead() {
        assertThatThrownBy(() -> SkillJudgement.read("no JSON here"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the model's answer wasn't JSON");
        assertThatThrownBy(() -> SkillJudgement.read("} {"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the model's answer wasn't JSON");
        assertThatThrownBy(() -> SkillJudgement.read("{\"other\": []}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the model's answer had no findings list");
    }

    @Test
    void findingsCitingEventsOrTimelinesTheModelWasntGivenAreDroppedAndSaid() {
        final SkillJudgement.Judged judged = SkillJudgement.findings(SkillJudgement.read("""
                {"findings": [
                ["given", "", "", "", "1:2;1:3", "both given", "high"],
                ["made_up", "", "", "", "1:2;7:99", "one made up", "high"],
                ["absence", "", "", "", "timeline:/outputs/timelines/jbloggs", "nothing", "low"],
                ["other_timeline", "", "", "", "timeline:/outputs/timelines/someone", "nothing", "low"],
                ["digits_alone", "", "", "", "3:9", "numbers on other lines", "low"]]}"""),
                "jbloggs", "Exfiltration", GIVEN + "StreamId 3\nEventId 9\n");

        assertThat(judged.rows()).extracting(List::getFirst).containsExactly("given", "absence");
        assertThat(judged.note()).hasValue("3 of the model's finding(s) dropped: they cite events or timelines it "
                                           + "wasn't given (7:99, timeline:/outputs/timelines/someone, 3:9)");
    }

    @Test
    void theSchemaKeepsToStrictMode() {
        StrictSchemas.assertStrict(SkillJudgement.SCHEMA);
    }

    @Test
    void theQuestionAsksForTheCompactFormWithItsSchema() {
        assertThat(SkillJudgement.SYSTEM).contains("[[\"<indicator>\", \"<time>\", \"<end>\", \"<source>\", "
                                                   + "\"<evidence>\", \"<why>\", \"<confidence>\"], ...]");
        final Map<?, ?> schema = JsonUtil.readValue(SkillJudgement.SCHEMA, Map.class);
        assertThat(schema.get("required")).isEqualTo(List.of("findings"));
    }
}
