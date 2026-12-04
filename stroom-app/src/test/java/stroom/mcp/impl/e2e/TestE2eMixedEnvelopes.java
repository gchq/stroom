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

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/// An aggregated feed whose source types write different envelopes, through the REAL tools on a real Stroom: an
/// SAP-like security audit export (delimited lines with a header) and an application's JSON arrays, in parts of the
/// same streams (decided by the user, 2026-12-04: a format per source type). Before, the survey decided one format
/// and skipped every part of the other ("reads as delimited, not json array; skipped"), so one source type was
/// never seen.
///
/// The build's survey reads every part in its own format, profiles each source type with its envelope format, and
/// record_source_types shows each one's; the group chosen (the delimited source type) is surveyed again within its
/// scope, read in its own format, the JSON source type's records counted under it and passed over; the catalogue of
/// the group reads its records.
///
/// A group's pipeline over streams whose parts are in another envelope is not walked through processing: one parser
/// can't read both, and how a group's pipeline passes over another group's parts needs a decision (lane read's
/// report, 2026-12-04).
@SuppressWarnings("unchecked")
class TestE2eMixedEnvelopes extends AbstractE2eTest {

    private static final String FEED = "E2E-MIXED-ENVELOPES";
    private static final String FOLDER = "E2E Feeds/MixedEnvelopes";
    private static final String BUILD = "mixed-envelopes-1";
    private static final String FIELD = "sourcetype | LogType";
    private static final String SAP = "sap:audit";
    private static final String APP = "app:json";

    @Test
    void eachSourceTypeIsSurveyedInItsOwnEnvelopeAndAGroupIsReadInItsFormat() {
        createFeed("mixed-envelopes-src", FEED);
        final long first = storeParts(FEED, List.of(Map.entry(Map.of("Feed", FEED), jsonArray(0, 40)),
                Map.entry(Map.of("Feed", FEED), delimited(0, 50)), Map.entry(Map.of("Feed", FEED),
                        jsonArray(40, 40)), Map.entry(Map.of("Feed", FEED), delimited(50, 50))));
        final long second = storeParts(FEED, List.of(Map.entry(Map.of("Feed", FEED), delimited(100, 30)),
                Map.entry(Map.of("Feed", FEED), jsonArray(80, 30))));
        promote("mixed-envelopes-src", Map.of("Feed", FOLDER));

        json("start_build", args("build", BUILD, "feeds", List.of(FEED)));
        final Map<String, Object> surveyed = json("survey_feed", args("feed", FEED, "build", BUILD, "stream_ids",
                List.of(first, second), "source_type_field", FIELD));
        dump("survey_feed " + BUILD, surveyed);
        assertThat(String.valueOf(surveyed.get("per_stream"))).doesNotContain("skipped");
        assertThat(number(surveyed.get("records_read"))).isEqualTo(240);
        assertThat(map(surveyed, "formats")).containsOnlyKeys("json array", "delimited");
        assertThat(String.valueOf(surveyed.get("shapes"))).contains("Event=AU", "action=");
        final Map<String, Object> sources = map(surveyed, "source_types");
        assertThat(map(sources, "records_read_by_value")).containsOnlyKeys(SAP, APP);
        assertThat(map(sources, "formats_by_value")).containsEntry(SAP, "delimited")
                .containsEntry(APP, "json array");

        // Each source type's envelope shown with its profile; the delimited one chosen for this build's group.
        final Map<String, Object> shown = json("record_source_types", args("build", BUILD, "feed", FEED,
                "system_name", "MIXED", "environment", "Prod"));
        assertThat(shown).containsEntry("status", "needs_review");
        assertThat(String.valueOf(shown.get("table"))).contains("delimited envelope", "json array envelope");
        final String sapRow = rowName(shown, SAP);
        client.answeringWith(TestE2eSourceTypeGroups.scopeOf(List.of(sapRow), null));
        final Map<String, Object> written = json("record_source_types", args("build", BUILD, "feed", FEED,
                "system_name", "MIXED", "environment", "Prod", "reviewed", shown.get("review_id"), "rows",
                shown.get("rows"), "group", "SAP audit"));
        assertThat(strings(written, "scope")).containsExactly(sapRow);
        assertThat(written).doesNotContainKey("warning");

        // Surveyed within the group's scope: its parts read in its format, the JSON source type's passed over.
        final long third = storeParts(FEED, List.of(Map.entry(Map.of("Feed", FEED), jsonArray(110, 20)),
                Map.entry(Map.of("Feed", FEED), delimited(130, 20))));
        final Map<String, Object> scoped = json("survey_feed", args("feed", FEED, "build", BUILD, "stream_ids",
                List.of(third)));
        dump("survey_feed scoped " + BUILD, scoped);
        assertThat(String.valueOf(scoped.get("per_stream"))).doesNotContain("skipped");
        assertThat(scoped).containsEntry("format", "delimited");
        assertThat(number(scoped.get("records_read"))).isEqualTo(20);
        assertThat(String.valueOf(scoped.get("shapes"))).contains("Event=AU").doesNotContain("action=");
        assertThat(number(map(scoped, "scope").get("records_passed_over"))).isEqualTo(20);

        // The group's catalogue reads its own records, in their format.
        final Map<String, Object> catalogue = json("catalogue_event_types", args("build", BUILD, "stream_ids",
                List.of(first)));
        dump("catalogue_event_types " + BUILD, catalogue);
        assertThat(String.valueOf(catalogue)).contains("Event").doesNotContain("reads as");
    }

    private void promote(final String build, final Map<String, Object> destinations) {
        final Map<String, Object> review = json("promote_build", args("build", build, "destinations",
                destinations));
        assertThat(review).as("the layout first: %s", review).containsEntry("status", "needs_review");
        final Map<String, Object> promoted = json("promote_build", args("build", build, "destinations",
                destinations, "reviewed", review.get("review_id")));
        assertThat(promoted).as("promoted: %s", promoted).containsKey("promoted");
    }

    private static String rowName(final Map<String, Object> shown, final String value) {
        for (final Object row : (List<Object>) shown.get("rows")) {
            final String text = String.valueOf(row);
            final int at = text.indexOf(" = ");
            if (at > 0 && text.substring(at + 3).equals(value)) {
                return text.substring(0, at);
            }
        }
        throw new AssertionError("No row for " + value + ": " + shown.get("rows"));
    }

    // A JSON array of an application's logins and logouts.
    private static String jsonArray(final int from, final int count) {
        return IntStream.range(from, from + count)
                .mapToObj(i -> "{\"time\": \"2026-12-01T10:%02d:00Z\", \"sourcetype\": \"app:json\", "
                                       .formatted(i % 60)
                               + "\"action\": \"" + (i % 2 == 0
                        ? "login"
                        : "logout") + "\", \"user\": \"u" + i + "\"}")
                .collect(Collectors.joining(",\n", "[\n", "\n]\n"));
    }

    // Delimited lines with a header, as an SAP-like security audit export writes them, its kinds in Event.
    private static String delimited(final int from, final int count) {
        return IntStream.range(from, from + count)
                .mapToObj(i -> "sap:audit;20261201;10%02d00;100;USER%d;SU01;AU%d".formatted(i % 60, i, i % 8))
                .collect(Collectors.joining("\n", "LogType;Date;Time;Client;User;TCode;Event\n", "\n"));
    }
}
