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

package stroom.ai.impl.workspace;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFindings {

    private static final String HEADER = "indicator,person,time,end,source,evidence,why,confidence,skill";

    @Test
    void aFileInTheConventionIsKept() {
        Findings.checkCsv(HEADER + "\n"
                          + "staging_chain,jsmith,2026-11-20T10:00:00Z,2026-11-20T10:20:00Z,edr,12:1;12:7,"
                          + "\"archive, then upload\",high,data-movement\n"
                          + "source_silence,jsmith,2026-11-21T09:00:00Z,,edr,timeline:/outputs/timelines/jsmith,"
                          + "silent on ws-01 only,medium,site-presence\n");
    }

    @Test
    void theColumnsMayComeInAnyOrderAndCase() {
        Findings.check(List.of("Skill", "Confidence", "Why", "Evidence", "Source", "End", "Time", "Person",
                "Indicator"), List.of(List.of("s", "Low", "w", "3:4", "edr", "", "", "p", "i")));
    }

    @Test
    void aMissingColumnIsRefusedSayingTheConvention() {
        assertThatThrownBy(() -> Findings.checkCsv("indicator,person,time,source,evidence,why,confidence,skill\n"))
                .isInstanceOf(Findings.NotKept.class)
                .hasMessageStartingWith("Not written: a skill-findings.csv keeps to the findings convention, and "
                                        + "it lacks end.")
                .hasMessageContaining("Its columns are " + String.join(", ", Findings.COLUMNS));
    }

    @Test
    void aVerdictOrScoreColumnIsRefused() {
        // Findings are indicators to weigh, never conclusions: the convention has no verdict or score.
        assertThatThrownBy(() -> Findings.checkCsv(HEADER + ",score,verdict\n"))
                .isInstanceOf(Findings.NotKept.class)
                .hasMessageContaining("it has columns the convention hasn't (score, verdict")
                .hasMessageContaining("there is no verdict or score");
    }

    @Test
    void eachRowsConfidenceEvidenceAndWhyAreChecked() {
        assertThatThrownBy(() -> Findings.checkCsv(HEADER + "\ni,p,t,,s,,w,certain,k\n"))
                .hasMessageContaining("row 1: confidence 'certain' isn't one of high, medium, low");
        assertThatThrownBy(() -> Findings.checkCsv(HEADER + "\ni,p,t,,s,stream 12,w,low,k\n"))
                .hasMessageContaining("row 1: evidence 'stream 12' isn't StreamId:EventId or timeline:<folder>");
        assertThatThrownBy(() -> Findings.checkCsv(HEADER + "\ni,p,t,,s,1:2,\"two\nlines\",low,k\n"))
                .hasMessageContaining("row 1: why runs to more than one line");
        assertThatThrownBy(() -> Findings.checkCsv(HEADER + "\n,p,t,,s,,w,low,k\n"))
                .hasMessageContaining("row 1: no indicator");
    }

    @Test
    void evidenceIsCappedAtFiftyEvents() {
        final List<String> events = new ArrayList<>();
        for (int i = 1; i <= Findings.MAX_EVIDENCE; i++) {
            events.add("7:" + i);
        }
        final List<String> columns = Findings.COLUMNS;
        Findings.check(columns, List.of(List.of("i", "p", "t", "", "s", String.join(";", events), "w", "low", "k")));

        events.add("7:51");
        assertThatThrownBy(() -> Findings.check(columns, List.of(List.of("i", "p", "t", "", "s",
                String.join(";", events), "w", "low", "k"))))
                .hasMessageContaining("51 events in evidence, more than 50");
    }

    @Test
    void onlyFilesNamedFindingsAreFindings() {
        assertThat(Findings.isFindings(WorkspacePath.parse("/outputs/run/skill-findings.csv"))).isTrue();
        assertThat(Findings.isFindings(WorkspacePath.parse("/outputs/Skill-Findings.CSV"))).isTrue();
        assertThat(Findings.isFindings(WorkspacePath.parse("/outputs/findings.csv"))).isFalse();
        assertThat(Findings.isFindings(WorkspacePath.parse("/outputs/timeline-findings.csv"))).isFalse();
        assertThat(Findings.isFindings("/outputs/x/skill-findings.csv")).isTrue();
        assertThat(Findings.isFindings("findings.tsv")).isFalse();
    }

    @Test
    void theEvidenceListsItsEvents() {
        assertThat(Findings.events(" 12:1; 12:7 ;;13:2")).containsExactly("12:1", "12:7", "13:2");
        assertThat(Findings.events(null)).isEmpty();
        assertThat(Findings.events("12:1;timeline:/outputs/timelines/akhan")).containsExactly("12:1");
        assertThat(Findings.timelines("12:1; Timeline:/outputs/timelines/akhan")).containsExactly(
                "/outputs/timelines/akhan/");
    }

    @Test
    void everyRowMustCiteItsEvidenceAnEventOrForAnAbsenceItsTimeline() {
        // Decided by the user 2026-11-27: no finding without evidence.
        for (final String evidence : List.of("", " ", ";")) {
            assertThatThrownBy(() -> Findings.check(Findings.COLUMNS, List.of(List.of("i", "p", "t", "", "s",
                    evidence, "w", "low", "k"))))
                    .as("'" + evidence + "'")
                    .hasMessageContaining("row 1: no evidence: cite at least one event as StreamId:EventId")
                    .hasMessageContaining("timeline:<folder> (e.g. timeline:/outputs/timelines/akhan)");
        }
        // A timeline cited for an absence is a workspace folder.
        Findings.check(Findings.COLUMNS, List.of(List.of("i", "p", "t", "", "s", "timeline:/outputs/timelines/akhan",
                "w", "low", "k")));
        assertThatThrownBy(() -> Findings.check(Findings.COLUMNS, List.of(List.of("i", "p", "t", "", "s",
                "timeline:akhan", "w", "low", "k"))))
                .hasMessageContaining("evidence 'timeline:akhan' isn't StreamId:EventId or timeline:<folder>");
    }
}
