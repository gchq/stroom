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

package stroom.mcp.impl.e2e;

import stroom.mcp.impl.McpTestClient;
import stroom.mcp.impl.e2e.InsiderDataset.Options;
import stroom.mcp.impl.e2e.InsiderDataset.Source;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// `run_skill` over `/mcp` on the insider-risk dataset's reduced form ([AbstractInsiderE2eTest]), on a real Stroom
/// and Elasticsearch: a skill of two explicit calls (an ES|QL query of the person's first endpoint events, then a
/// `table` step writing them as findings) runs by code for the leaver, the privileged-misuse admin and a person
/// with no events: each person's calls made as written, their findings gathered into one `skill-findings.csv`
/// (each citing its event as StreamId:EventId), and `summary.csv` a row each, the person with no events among them
/// with none. check_skill says it runs by code; without `runAnyway` only the estimate is given.
class TestE2eRunSkill extends AbstractInsiderE2eTest {

    private static final String SKILL = "Person first events";
    private static final String TIMELINE_SKILL = "Person timeline event";
    private static final String NOBODY = "P99999";
    private static final Pattern RUN_DIR = Pattern.compile("(/outputs/skill-runs/[^ ]+)/skill-findings\\.csv");

    @Test
    void aCodeRunSkillRunsForEachPersonAndGathersTheirFindings() {
        final Loaded loaded = load(Options.reduced());
        documentationDoc(folder("System/E2E run skill " + System.nanoTime()), "SKILLS", skill());

        final String check = replyText("check_skill", Map.of("name", SKILL));
        show("check_skill", check);
        assertThat(check).contains("runs: code (run_skill makes its 2 calls (esql_query, table) a person as "
                                   + "written, no model)");

        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("name", SKILL);
        arguments.put("people", List.of(InsiderDataset.LEAVER, InsiderDataset.ADMIN, NOBODY));
        arguments.put("arguments", Map.of("index", loaded.index(Source.ENDPOINT)));
        final String estimate = replyText("run_skill", arguments);
        show("run_skill without run_anyway", estimate);
        assertThat(estimate).startsWith("Not run: '" + SKILL + "' for 3 people (" + InsiderDataset.LEAVER + ", "
                                        + InsiderDataset.ADMIN + ", " + NOBODY + ") runs by code: 2 call(s) a "
                                        + "person (esql_query, table), 6 in all")
                .endsWith("call again with run_anyway=true if they agree.");

        arguments.put("run_anyway", true);
        final String ran = replyText("run_skill", arguments);
        show("run_skill", ran);
        assertThat(ran).startsWith("Ran '" + SKILL + "' (runs: code) for 3 people (run as run_anyway asked: ")
                .contains("4 finding(s)");
        final Matcher dir = RUN_DIR.matcher(ran);
        assertThat(dir.find()).as(ran).isTrue();

        final String gathered = read(dir.group(1) + "/skill-findings.csv");
        show("gathered", gathered);
        final List<String> rows = gathered.lines().toList();
        assertThat(rows.getFirst()).isEqualTo("indicator,person,time,end,source,evidence,why,confidence,skill");
        assertThat(rows.subList(1, rows.size())).hasSize(4)
                .allSatisfy(row -> assertThat(row).matches("first_event,P1000[12],[^,]+,,endpoint,\\d+:\\d+,"
                                                           + "one of their first events,low," + SKILL))
                .anySatisfy(row -> assertThat(row).contains("," + InsiderDataset.LEAVER + ","))
                .anySatisfy(row -> assertThat(row).contains("," + InsiderDataset.ADMIN + ","));
        final String summary = read(dir.group(1) + "/summary.csv");
        show("summary", summary);
        assertThat(summary.lines().toList()).containsExactly("person,status,findings,by_indicator,detail",
                InsiderDataset.LEAVER + ",ran,2,first_event 2,2 call(s)",
                InsiderDataset.ADMIN + ",ran,2,first_event 2,2 call(s)",
                NOBODY + ",ran,0,,2 call(s)");
    }

    @Test
    void aFindingCitingAnIncompleteTimelinesEventIsGatheredAtMostMedium() {
        final Loaded loaded = load(Options.reduced());
        documentationDoc(folder("System/E2E run skill timeline " + System.nanoTime()), "SKILLS",
                timelineSkill());

        final Map<String, Object> arguments = new LinkedHashMap<>();
        arguments.put("name", TIMELINE_SKILL);
        arguments.put("people", List.of(InsiderDataset.LEAVER));
        arguments.put("arguments", Map.of("index", loaded.index(Source.ENDPOINT)));
        arguments.put("run_anyway", true);
        final String ran = replyText("run_skill", arguments);
        show("run_skill", ran);
        final Matcher dir = RUN_DIR.matcher(ran);
        assertThat(dir.find()).as(ran).isTrue();

        final String snapshot = read("/outputs/timelines/" + InsiderDataset.LEAVER + "/timeline.json");
        show("timeline.json", snapshot);
        // The person field is found by the field convention (no AGENTS doc confirms it): a guess, so incomplete.
        assertThat(snapshot).contains("\"incomplete\"").contains("a guess no one has confirmed");
        assertThat(ran).contains("1 of them citing events of an incomplete timeline, so at most medium confidence");
        final String gathered = read(dir.group(1) + "/skill-findings.csv");
        show("gathered", gathered);
        assertThat(gathered.lines().skip(1)).singleElement().asString()
                .startsWith("first_timeline_event," + InsiderDataset.LEAVER + ",")
                .contains("one of their timeline events; the timeline is incomplete (")
                .endsWith(",medium," + TIMELINE_SKILL);
    }

    // A skill of two explicit calls: the person's timeline over two days, then its first event as a finding (its
    // time and source the timeline's own columns).
    private static String timelineSkill() {
        return """
                # Person timeline event

                Builds a person's endpoint timeline and writes its first event as a finding.

                ## Parameters
                - person (required): the person's id, given each person in turn by run_skill.
                - index (required): the endpoint index.

                ## Steps
                1. Build the timeline:
                   ```json
                   {"tool": "activity_timeline", "arguments": {"person": "{person}", "time_from": \
                "2026-09-15T00:00:00Z", "time_to": "2026-09-17T00:00:00Z", "time_zone": "UTC", "view": "spans", \
                "sources": ["{index}"]}}
                   ```
                2. Write its first event as a finding:
                   ```json
                   {"tool": "table", "arguments": {"path": "/outputs/timelines/{person}/events.csv", \
                "where": [{"column": "StreamId", "op": "not_empty"}], "limit": 1, "eval": [\
                {"as": "indicator", "expression": "'first_timeline_event'"}, \
                {"as": "person", "expression": "'{person}'"}, {"as": "end", "expression": "''"}, \
                {"as": "evidence", "expression": "concat(${StreamId}, ':', ${EventId})"}, \
                {"as": "why", "expression": "'one of their timeline events'"}, \
                {"as": "confidence", "expression": "'high'"}, {"as": "skill", "expression": "''"}], \
                "select": ["indicator", "person", "time", "end", "source", "evidence", "why", "confidence", \
                "skill"], "out": "/outputs/run/skill-findings.csv"}}
                   ```

                ## Output
                skill-findings.csv, a row.
                """;
    }

    // A skill of two explicit calls: the person's first two endpoint events, then those as findings.
    private static String skill() {
        return """
                # Person first events

                Lists a person's first endpoint events as findings.

                ## Parameters
                - person (required): the person's id, given each person in turn by run_skill.
                - index (required): the endpoint index.

                ## Steps
                1. Find the person's first events:
                   ```json
                   {"tool": "esql_query", "arguments": {"index": "{index}", "where": [{"field": "user.id", \
                "value": "{person}"}], "pipeline": "KEEP @timestamp, StreamId, EventId | SORT @timestamp | LIMIT 2", \
                "time_zone": "UTC", "out": "/outputs/run/events.md"}}
                   ```
                2. Write them as findings:
                   ```json
                   {"tool": "table", "arguments": {"path": "/outputs/run/events.md", "eval": [\
                {"as": "indicator", "expression": "'first_event'"}, {"as": "person", "expression": "'{person}'"}, \
                {"as": "time", "expression": "${@timestamp}"}, {"as": "end", "expression": "''"}, \
                {"as": "source", "expression": "'endpoint'"}, \
                {"as": "evidence", "expression": "concat(${StreamId}, ':', ${EventId})"}, \
                {"as": "why", "expression": "'one of their first events'"}, \
                {"as": "confidence", "expression": "'low'"}, {"as": "skill", "expression": "''"}], \
                "select": ["indicator", "person", "time", "end", "source", "evidence", "why", "confidence", \
                "skill"], "out": "/outputs/run/skill-findings.csv"}}
                   ```

                ## Output
                skill-findings.csv, a row an event.
                """;
    }

    private void show(final String what, final String text) {
        dump(what, Map.of("text", text));
    }

    // A workspace file's text, read through read_file as a client would.
    private String read(final String path) {
        final StringBuilder sb = new StringBuilder();
        int start = 1;
        while (true) {
            final String page = McpTestClient.text(client.call("read_file", Map.of("path", path,
                    "start_line", start, "line_count", 500)));
            int last = -1;
            for (final String line : page.split("\n")) {
                final int tab = line.indexOf('\t');
                if (tab > 0 && line.substring(0, tab).strip().matches("\\d+")) {
                    last = Integer.parseInt(line.substring(0, tab).strip());
                    sb.append(line.substring(tab + 1)).append('\n');
                }
            }
            if (last < start) {
                return sb.toString();
            }
            start = last + 1;
        }
    }
}
