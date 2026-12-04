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

import java.util.ArrayList;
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
/// A group's pipeline over streams whose parts are in another envelope is walked through processing where every
/// envelope is a record a line (decided by the user, 2026-12-04: structured events in a mixed feed are one a line):
/// each group's Data Splitter reads its delimited lines and keeps the JSON lines whole, parsed in the XSLT as held
/// JSON, and each group translates its own records and passes over the other's. A JSON array beside delimited lines
/// can't be one pipeline's (its parser is fixed): record_source_types warns of such a group.
@SuppressWarnings("unchecked")
class TestE2eMixedEnvelopes extends AbstractE2eTest {

    private static final String FEED = "E2E-MIXED-ENVELOPES";
    private static final String FOLDER = "E2E Feeds/MixedEnvelopes";
    private static final String BUILD = "mixed-envelopes-1";
    private static final String FIELD = "sourcetype | LogType";
    private static final String SAP = "sap:audit";
    private static final String APP = "app:json";
    private static final String LINES_FEED = "E2E-LINE-ENVELOPES";
    private static final String LINES_FOLDER = "E2E Feeds/LineEnvelopes";
    private static final String LINES_SAP_BUILD = "line-envelopes-sap";
    private static final String LINES_APP_BUILD = "line-envelopes-app";
    private static final String LINES_FIELD = "sourcetype | col1";
    private static final String SM20 = "SM20";
    // The JSON lines group's mapping: each line kept whole by the Data Splitter (no part reads it) and parsed in
    // the XSLT as held JSON.
    private static final String APP_MAPPING = """
            {"input": "data_splitter", "json_fields": ["unparsed"],
             "common": [{"path": "EventSource/System/Name", "value": "MIXED"},
                        {"path": "EventSource/System/Environment", "value": "Prod"},
                        {"path": "EventSource/Generator", "value": "App"},
                        {"path": "EventSource/Device/Name", "value": "app01"},
                        {"path": "EventSource/User/Id", "field": "unparsed.user"}],
             "events": [{"name": "login", "when": [{"field": "unparsed.action", "equals": "login"}],
                         "fields": [{"path": "EventTime/TimeCreated", "field": "unparsed.time",
                                     "time_format": "yyyy-MM-dd'T'HH:mm:ssX"},
                                    {"path": "EventDetail/TypeId", "value": "Logon"},
                                    {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                    {"path": "EventDetail/Authenticate/User/Id", "field": "unparsed.user"}]},
                        {"name": "logout", "when": [{"field": "unparsed.action", "equals": "logout"}],
                         "fields": [{"path": "EventTime/TimeCreated", "field": "unparsed.time",
                                     "time_format": "yyyy-MM-dd'T'HH:mm:ssX"},
                                    {"path": "EventDetail/TypeId", "value": "Logoff"},
                                    {"path": "EventDetail/Authenticate/Action", "value": "Logoff"},
                                    {"path": "EventDetail/Authenticate/User/Id", "field": "unparsed.user"}]}]}""";
    // The SAP-like group's mapping: its lines' columns, the delimited part's records.
    private static final String SAP_MAPPING = """
            {"input": "data_splitter",
             "common": [{"path": "EventTime/TimeCreated", "field": "col2", "time_format": "yyyyMMdd",
                         "timezone": "UTC"},
                        {"path": "EventSource/System/Name", "value": "MIXED"},
                        {"path": "EventSource/System/Environment", "value": "Prod"},
                        {"path": "EventSource/Generator", "value": "SAP audit"},
                        {"path": "EventSource/Device/Name", "value": "sapprd"},
                        {"path": "EventSource/User/Id", "field": "col5"}],
             "events": [{"name": "audit", "when": [{"field": "variant", "equals": "delimited"}],
                         "fields": [{"path": "EventDetail/TypeId", "field": "col7"},
                                    {"path": "EventDetail/Description", "field": "col8"},
                                    {"path": "EventDetail/Authenticate/Action", "value": "Logon"},
                                    {"path": "EventDetail/Authenticate/User/Id", "field": "col5"}]}]}""";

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
        // The census first (decided by the user, 2026-12-04): every record's source type, in each part's envelope.
        assertThat(map(surveyed, "census")).containsEntry("complete", true);
        assertThat(list(map(surveyed, "census"), "values").stream()
                .mapToLong(value -> number(value.get("records"))).sum()).isEqualTo(240);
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
        // The group's survey: its records in their own envelope, the JSON source type's passed over.
        final Map<String, Object> group = json("survey_feed", args("feed", FEED, "build", BUILD, "stream_ids",
                List.of(first, second)));
        dump("survey_feed group " + BUILD, group);
        assertThat(String.valueOf(group.get("per_stream"))).doesNotContain("skipped");
        assertThat(number(group.get("records_read"))).isEqualTo(130);
        assertThat(String.valueOf(group.get("shapes"))).contains("Event=AU").doesNotContain("action=");

        // Surveyed within the group's scope: its parts read in its format, the JSON source type's passed over.
        final long third = storeParts(FEED, List.of(Map.entry(Map.of("Feed", FEED), jsonArray(110, 20)),
                Map.entry(Map.of("Feed", FEED), delimited(130, 20))));
        // The build's sample was the feed's streams then (decided by the user, 2026-12-04): widened to every
        // stream, which replaces it; the streams the group's survey read stay read.
        final Map<String, Object> scoped = json("survey_feed", args("feed", FEED, "build", BUILD, "max_streams",
                3));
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

    @Test
    void eachGroupOfAFeedOfLineEnvelopesIsBuiltAndProcessesItsOwnRecords() {
        // Decided by the user, 2026-12-04: structured events in a mixed feed are one a line, so a group's Data
        // Splitter carries the feed's lines, whatever their envelope: an SAP-like export's NUL-separated lines
        // (their message's parts separated by US) and an application's JSON lines, in parts of the same streams.
        createFeed("line-envelopes-src", LINES_FEED);
        final List<Long> streams = List.of(
                storeParts(LINES_FEED, List.of(Map.entry(Map.of("Feed", LINES_FEED), nulLines(0, 30)),
                        Map.entry(Map.of("Feed", LINES_FEED), jsonLines(0, 20)))),
                storeParts(LINES_FEED, List.of(Map.entry(Map.of("Feed", LINES_FEED), jsonLines(20, 20)),
                        Map.entry(Map.of("Feed", LINES_FEED), nulLines(30, 30)))));
        final long total = 100;
        promote("line-envelopes-src", Map.of("Feed", LINES_FOLDER));

        // --- The first build: the SAP-like group. ---
        json("start_build", args("build", LINES_SAP_BUILD, "feeds", List.of(LINES_FEED)));
        final Map<String, Object> surveyed = json("survey_feed", args("feed", LINES_FEED, "build",
                LINES_SAP_BUILD, "stream_ids", streams, "source_type_field", LINES_FIELD));
        dump("survey_feed " + LINES_SAP_BUILD, surveyed);
        assertThat(map(surveyed, "census")).containsEntry("complete", true);
        assertThat(list(map(surveyed, "census"), "values").stream()
                .mapToLong(value -> number(value.get("records"))).sum()).isEqualTo(total);
        final Map<String, Object> sources = map(surveyed, "source_types");
        assertThat(map(sources, "records_read_by_value")).containsOnlyKeys(SM20, APP);
        final Map<String, Object> shown = json("record_source_types", args("build", LINES_SAP_BUILD, "feed",
                LINES_FEED, "system_name", "MIXED", "environment", "Prod"));
        dump("record_source_types " + LINES_SAP_BUILD, shown);
        client.answeringWith(TestE2eSourceTypeGroups.scopeOf(List.of(rowName(shown, SM20)), null));
        final Map<String, Object> scoped = json("record_source_types", args("build", LINES_SAP_BUILD, "feed",
                LINES_FEED, "system_name", "MIXED", "environment", "Prod", "reviewed", shown.get("review_id"),
                "rows", shown.get("rows"), "group", "SAP audit"));
        assertThat(scoped).doesNotContainKey("warning");
        final String sapPipeline = builtGroup(LINES_SAP_BUILD, "SAP audit", streams, SAP_MAPPING);
        final Processed sap = processedGroup(sapPipeline, streams);
        assertThat(sap.events()).isEqualTo(60);
        assertThat(sap.text()).contains("USER3", "AU3").doesNotContain("\"u3\"", "login");
        assertThat(passedOverInProcessing(sapPipeline)).isEqualTo(total - 60);
        promote(LINES_SAP_BUILD, Map.of("Pipeline", LINES_FOLDER, "XSLT", LINES_FOLDER, "Documentation",
                LINES_FOLDER));

        // --- The second build: the JSON lines group. ---
        json("start_build", args("build", LINES_APP_BUILD, "feeds", List.of(LINES_FEED)));
        client.answeringWith(TestE2eSourceTypeGroups.scopeOf(List.of(rowName(shown, APP)), null));
        json("survey_feed", args("feed", LINES_FEED, "build", LINES_APP_BUILD, "stream_ids", streams));
        final Map<String, Object> shownAgain = json("record_source_types", args("build", LINES_APP_BUILD, "feed",
                LINES_FEED));
        final Map<String, Object> appScoped = json("record_source_types", args("build", LINES_APP_BUILD, "feed",
                LINES_FEED, "reviewed", shownAgain.get("review_id"), "group", "App"));
        assertThat(appScoped).doesNotContainKey("warning");
        final String appPipeline = builtGroup(LINES_APP_BUILD, "App", streams, APP_MAPPING);
        final Processed app = processedGroup(appPipeline, streams);
        assertThat(app.events()).isEqualTo(40);
        assertThat(app.text()).contains("u3").doesNotContain("USER3", "AU3");
        assertThat(passedOverInProcessing(appPipeline)).isEqualTo(total - 40);
    }

    // A group's build from the survey on: its Data Splitter, catalogue, draft, translation and pipeline, stepped
    // clean.
    private String builtGroup(final String build,
                              final String group,
                              final List<Long> streams,
                              final String mapping) {
        // Inferred from the first part read, and not saved: the other envelope's lines match nothing. The spec the
        // tool gives keeps them whole, to be read in the XSLT as held JSON or passed over.
        final String saveAs = LINES_FEED + "-" + group.replace(' ', '-');
        final Map<String, Object> inferred = json("build_data_splitter", args("stream_ids", streams, "save_as",
                saveAs, "build", build));
        dump("build_data_splitter inferred " + build, inferred);
        assertThat(inferred).doesNotContainKey("saved");
        assertThat(map(inferred, "spec")).containsEntry("kind", "delimited");
        final Map<String, Object> wider = map(inferred, "with_catch_all");
        final Map<String, Object> splitter = json("build_data_splitter", args("stream_ids", streams, "save_as",
                saveAs, "build", build, "spec", wider));
        dump("build_data_splitter " + build, splitter);
        assertThat(splitter.get("saved")).as("saved: %s", splitter).isNotNull();
        final Object spec = splitter.get("spec");
        surveyAndCatalogue(build);
        final Map<String, Object> draft = agreed("draft_translation_mapping", args("stream_ids", streams, "build",
                build, "source_name", group, "system_name", "MIXED", "environment", "Prod", "splitter", spec));
        dump("draft_translation_mapping " + build, draft);
        final Map<String, Object> saved = agreed("build_translation_xslt", args("build", build, "feeds",
                List.of(LINES_FEED), "schema_version", VERSION, "stream_ids", streams, "splitter", spec, "mapping",
                mapping == null
                        ? timeChosen(map(draft, "mapping"))
                        : TestE2eSourceTypeGroups.jsonValue(mapping)));
        dump("build_translation_xslt " + build, saved);
        assertThat(saved).as("the group saved: %s", saved.get("problems")).containsEntry("ok", true);
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", build, "group", group,
                "template_uuid", templateUuid("translation", "Event Data (Text)"), "readers",
                splitter.get("readers"))));
        final Map<String, Object> stepped = stepSample(pipeline, streams);
        dump("step_sample " + build, stepped);
        assertThat(stepped).as("stepped clean: %s", stepped.get("groups")).containsEntry("verdict", "clean");
        return pipeline;
    }

    // A group's pipeline processing the streams: its Events, checked valid.
    private Processed processedGroup(final String pipeline, final List<Long> streams) {
        final Map<String, Object> done = process(pipeline, streams);
        dump("wait_for_processing", done);
        final List<Long> events = new ArrayList<>();
        list(done, "streams").forEach(stream -> ids(stream, "events").forEach(events::add));
        assertThat(events).as("Events streams: %s", done).hasSize(streams.size());
        final Map<String, Object> checked = json("check_events", args("stream_ids", events));
        dump("check_events", checked);
        assertThat(checked).as("check_events: %s", checked).containsEntry("ok", true);
        final String text = events.stream().map(this::storedText).collect(Collectors.joining("\n"));
        return new Processed(TestE2eSourceTypeGroups.count(text, "<Event>"), text);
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

    // NUL-separated lines with no header, as an SAP-like security audit export writes them: its log type first,
    // its kinds in the seventh field, its message's parts separated by US.
    private static String nulLines(final int from, final int count) {
        return IntStream.range(from, from + count)
                .mapToObj(i -> String.join("\u0000", SM20, "20261201", "10%02d00".formatted(i % 60), "100",
                        "USER" + i, "SU01", "AU" + (i % 8), "Logon\u001fterminal T" + i + "\u001fok"))
                .collect(Collectors.joining("\n", "", "\n"));
    }

    // An application's logins and logouts, a JSON object a line.
    private static String jsonLines(final int from, final int count) {
        return IntStream.range(from, from + count)
                .mapToObj(i -> "{\"time\": \"2026-12-01T11:%02d:00Z\", \"sourcetype\": \"%s\", ".formatted(i % 60,
                        APP)
                               + "\"action\": \"" + (i % 2 == 0
                        ? "login"
                        : "logout") + "\", \"user\": \"u" + i + "\"}")
                .collect(Collectors.joining("\n", "", "\n"));
    }

    // Delimited lines with a header, as an SAP-like security audit export writes them, its kinds in Event.
    private static String delimited(final int from, final int count) {
        return IntStream.range(from, from + count)
                .mapToObj(i -> "sap:audit;20261201;10%02d00;100;USER%d;SU01;AU%d".formatted(i % 60, i, i % 8))
                .collect(Collectors.joining("\n", "LogType;Date;Time;Client;User;TCode;Event\n", "\n"));
    }

    private record Processed(long events, String text) {

    }
}
