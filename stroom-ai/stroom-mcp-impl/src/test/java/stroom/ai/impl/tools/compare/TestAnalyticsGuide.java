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

package stroom.ai.impl.tools.compare;

import stroom.ai.impl.tools.instructions.ScoringPolicy;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// The analytics guide's constants held to the code's: each row of its table is a constant of the scoring, ranking or
/// defaults (these) or of a timeline's silences and completeness (`TestAnalyticsGuideTimeline`), so the guide can't
/// state a number the code doesn't use.
class TestAnalyticsGuide {

    /// Where the guide is on the classpath.
    static final String GUIDE = "/stroom/mcp/impl/knowledge/guides/analytics.md";
    /// The rows a timeline's constants hold, checked by the timeline's test.
    static final Set<String> TIMELINE_ROWS = Set.of("silence fewest events for a cadence", "silence usual gaps",
            "silence fewest events elsewhere", "incomplete unclassified share");
    private static final Pattern ROW = Pattern.compile("^\\| ([a-z][a-z -]*[a-z]) \\| ([0-9.]+) \\|$",
            Pattern.MULTILINE);

    @Test
    void theGuidesConstantsAreTheCodes() throws IOException {
        final Map<String, Double> code = new LinkedHashMap<>();
        code.put("threshold", ActivityScoring.Z_THRESHOLD);
        code.put("least skill threshold", ScoringPolicy.MIN_THRESHOLD);
        code.put("mad scale", ActivityStatistics.MAD_SCALE);
        code.put("mean absolute deviation scale", ActivityStatistics.MEAN_AD_SCALE);
        code.put("constant baseline z", ActivityStatistics.CONSTANT_BASELINE_Z);
        code.put("largest z", ActivityScoring.MAX_Z);
        code.put("fewest baseline values", (double) ActivityStatistics.MIN_BASELINE);
        code.put("same weekdays", (double) ActivityScoring.SAME_WEEKDAY_WEEKS);
        code.put("least events change", ActivityScoring.MIN_EVENTS_CHANGE);
        code.put("least active hours change", ActivityScoring.MIN_HOURS_CHANGE);
        code.put("least count change", ActivityScoring.MIN_COUNT_CHANGE);
        code.put("least time change minutes", ActivityScoring.MIN_TIME_CHANGE);
        code.put("least relative change", ActivityScoring.MIN_RELATIVE_CHANGE);
        code.put("source share", ActivityScoring.SOURCE_SHARE);
        code.put("quiet run days", (double) ActivityScoring.QUIET_RUN_DAYS);
        code.put("novelty burn-in days", (double) ActivityScoring.NOVELTY_BURN_IN_DAYS);
        code.put("change point fewest weeks a side", (double) ActivityScoring.CHANGE_MIN_WEEKS);
        code.put("source shift days", (double) ActivityScoring.SOURCE_SHIFT_DAYS);
        code.put("fewest days a window", (double) ActivityScoring.MIN_WINDOW_DAYS);
        code.put("drift fewest months", (double) ActivityScoring.MIN_DRIFT_MONTHS);
        code.put("least rhythm distance", ActivityScoring.MIN_RHYTHM_DISTANCE);
        code.put("fewest peers", (double) ActivityScoring.MIN_PEERS);
        code.put("ranked features", (double) PopulationScreen.RANKED_FINDINGS);
        code.put("people ranked", (double) PopulationScreen.TOP);
        code.put("population share", PopulationScreen.COMMON_SHARE);
        code.put("fewest people sharing", (double) PopulationScreen.MIN_COMMON);
        code.put("person window days", (double) CompareActivityTool.DEFAULT_WINDOW_DAYS);
        code.put("person baseline days", (double) CompareActivityTool.DEFAULT_BASELINE_DAYS);
        code.put("screen window days", (double) CompareActivityTool.SCREEN_WINDOW_DAYS);
        code.put("screen baseline days", (double) CompareActivityTool.SCREEN_DAYS);
        code.put("usual source share", SourceCoverage.USUAL_SHARE);
        code.put("usual source fewest active days", (double) SourceCoverage.MIN_ACTIVE_DAYS);

        final Map<String, Double> stated = constants();

        code.forEach((name, value) -> assertThat(stated).as(name).containsEntry(name, value));
        // Every row is a constant of the code: these, or the timeline's.
        assertThat(stated.keySet()).allSatisfy(name -> assertThat(code.containsKey(name)
                                                                  || TIMELINE_ROWS.contains(name)).as(name).isTrue());
    }

    @Test
    void theGuideIsNeverNamedInTheServerInstructions() throws IOException {
        assertThat(read("/stroom/mcp/impl/knowledge/server-instructions.md")).doesNotContain("analytics");
        assertThat(read(GUIDE)).startsWith("# Analytics").contains("Read only when the user asks");
    }

    /// @return The guide's constants table, by name.
    /// @throws IOException If the guide can't be read.
    static Map<String, Double> constants() throws IOException {
        final Map<String, Double> out = new LinkedHashMap<>();
        final Matcher matcher = ROW.matcher(read(GUIDE));
        while (matcher.find()) {
            out.put(matcher.group(1), Double.parseDouble(matcher.group(2)));
        }
        assertThat(out).as("the guide's constants table").isNotEmpty();
        return out;
    }

    private static String read(final String path) throws IOException {
        try (final InputStream in = TestAnalyticsGuide.class.getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
