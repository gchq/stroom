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

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/// The analytics guide's constants of a timeline's silences and completeness held to the code's (the scoring's are
/// held by `stroom.ai.impl.tools.compare.TestAnalyticsGuide`).
class TestAnalyticsGuideTimeline {

    private static final Pattern ROW = Pattern.compile("^\\| ([a-z][a-z -]*[a-z]) \\| ([0-9.]+) \\|$",
            Pattern.MULTILINE);

    @Test
    void theGuidesTimelineConstantsAreTheCodes() throws IOException {
        final Map<String, Double> stated = new LinkedHashMap<>();
        try (final InputStream in = TestAnalyticsGuideTimeline.class.getResourceAsStream(
                "/stroom/mcp/impl/knowledge/guides/analytics.md")) {
            assertThat(in).isNotNull();
            final Matcher matcher = ROW.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            while (matcher.find()) {
                stated.put(matcher.group(1), Double.parseDouble(matcher.group(2)));
            }
        }

        assertThat(stated).containsEntry("silence fewest events for a cadence",
                        (double) TimelineSessions.CADENCE_EVENTS)
                .containsEntry("silence usual gaps", (double) TimelineSessions.SILENCE_GAPS)
                .containsEntry("silence fewest events elsewhere", (double) TimelineSessions.SILENCE_EVENTS)
                .containsEntry("incomplete unclassified share", TimelineCompleteness.UNCLASSIFIED_SHARE);
    }
}
