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

import io.modelcontextprotocol.spec.McpSchema.ElicitFormRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// A build's survey sample (decided by the user, 2026-12-03), through the REAL tools on a real Stroom: the build's
/// first survey of an existing feed asks which sample to read, reads it, and the catalogue reads the fewest of its
/// streams holding every kind of event found.
@SuppressWarnings("unchecked")
class TestE2eSurveySample extends AbstractE2eTest {

    private static final String FEED = "E2E-SAMPLE-FEED";
    private static final int STREAMS = 30;
    // Each stream holds logins, and one of these: the catalogue's streams hold every one.
    private static final List<String> RARE = List.of("lock", "unlock", "reset", "expire", "rename");

    @Test
    void theFirstSurveyAsksForTheSampleReadsItAndTheCatalogueReadsTheStreamsHoldingEveryKind() {
        createFeed("sample-src", FEED);
        for (int stream = 0; stream < STREAMS; stream++) {
            upload(FEED, lines(stream));
        }
        json("start_build", args("build", "smp", "feeds", List.of(FEED)));
        final int before = client.forms().size();
        final int tablesBefore = tablesShown().size();

        // The client's user takes the recommended sample: a number of streams spread over the feed's life.
        final Map<String, Object> survey = json("survey_feed", args("feed", FEED, "build", "smp"));

        // The form short, its options' streams and sizes shown first (decided by the user 2026-12-17).
        final List<ElicitFormRequest> asked = formsSince(before);
        assertThat(asked).extracting(ElicitFormRequest::message).anySatisfy(message -> assertThat(message)
                .contains("Which streams of feed '" + FEED + "' should the build's survey read?"));
        assertThat(tablesShown().subList(tablesBefore, tablesShown().size())).anySatisfy(table -> assertThat(table)
                .contains("| Streams spread over the feed's life (recommended) | " + STREAMS + " of its " + STREAMS
                          + " averaging", "| The latest 24 hours |"));
        assertThat(map(survey, "sample")).as("survey: %s", survey)
                .containsEntry("reading", STREAMS)
                .containsEntry("how", "chosen by the user in a form");
        assertThat(ids(survey, "streams_read")).hasSize(STREAMS);
        assertThat(survey).containsEntry("saturated", true);

        // The plan's next call (the converter's, then the catalogue's) names the fewest streams holding every kind
        // (logins, and the five rare ones: five streams), and the catalogue says so.
        final Map<String, Object> status = json("build_status", args("build", "smp"));
        final Map<String, Object> call = map(map(status, "next"), "call");
        final List<Object> streamIds = (List<Object>) map(call, "arguments").get("stream_ids");
        assertThat(streamIds).as("next: %s", status).hasSize(RARE.size());
        final Map<String, Object> listed = json("catalogue_event_types", args("build", "smp", "stream_ids",
                streamIds));
        assertThat(map(listed, "sample_streams")).as("catalogue: %s", listed)
                .containsEntry("shapes_held", RARE.size() + 1)
                .containsEntry("shapes", RARE.size() + 1);
    }

    // Key=value lines: logins, and one rarer action, the stream's own of five.
    private static String lines(final int stream) {
        final StringBuilder out = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            out.append("time=2026-11-20T09:%02d:%02d.000Z user=u%d action=login\n".formatted(stream, i, i));
        }
        out.append("time=2026-11-20T09:%02d:59.000Z user=u9 action=%s\n".formatted(stream,
                RARE.get(stream % RARE.size())));
        return out.toString();
    }
}
