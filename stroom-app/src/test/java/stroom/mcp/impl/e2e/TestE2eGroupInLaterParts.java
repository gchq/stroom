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

import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.OutputStreamProvider;
import stroom.data.store.api.Store;
import stroom.data.store.api.Target;
import stroom.meta.api.MetaProperties;
import stroom.security.api.SecurityContext;

import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// An aggregated feed's source type group whose records are in its streams' later parts, through the REAL tools on a
/// real Stroom: each stream a part a source type (as a Log Analytics export's blobs arrive, a table a part), the
/// group's table the last part. Seen in eval cases 134 to 136 (2026-12-01): step_sample stepped each stream's first
/// 50 records, every one another table's, blocked with "No record of the group's source types was stepped", and the
/// processor filter was refused; the documentation's counts were of 232 records, 4 of them the group's.
///
/// The group's pipeline steps clean from its own records, those passed over on the way counted, and is documented
/// from its own records alone.
@SuppressWarnings("unchecked")
class TestE2eGroupInLaterParts extends AbstractE2eTest {

    private static final String FEED = "E2E-GROUP-LATER-PARTS";
    private static final String FOLDER = "E2E Feeds/GroupLaterParts";
    private static final String BUILD = "group-later-parts";
    // Each stream's first part: more of another table's records than step_sample's head of a stream (50).
    private static final int OTHERS = 60;
    private static final int OWN = 10;
    private static final List<String> OPERATIONS = List.of("Add user", "Delete user", "Update user");

    @Inject
    private Store streamStore;
    @Inject
    private SecurityContext securityContext;

    @Test
    void aGroupInTheStreamsLaterPartsIsSteppedAndDocumentedFromItsOwnRecords() {
        createFeed("group-later-parts-src", FEED);
        final List<Long> streams = new ArrayList<>();
        for (int stream = 0; stream < 2; stream++) {
            streams.add(sendParts(List.of(securityEvents(stream), auditLogs(stream))));
        }
        json("promote_build", args("build", "group-later-parts-src", "destinations", Map.of("Feed", FOLDER),
                "reviewed", json("promote_build", args("build", "group-later-parts-src", "destinations",
                        Map.of("Feed", FOLDER))).get("review_id")));

        json("start_build", args("build", BUILD, "feeds", List.of(FEED)));
        client.answeringWith(TestE2eSourceTypeGroups.scopeOf(List.of("AuditLogs"), null));
        dump("survey_feed", json("survey_feed", args("feed", FEED, "build", BUILD, "stream_ids", streams,
                "source_type_field", "Type")));
        final Map<String, Object> shown = json("record_source_types", args("build", BUILD, "feed", FEED));
        final Map<String, Object> scoped = json("record_source_types", args("build", BUILD, "feed", FEED, "reviewed",
                shown.get("review_id"), "group", "Identity"));
        assertThat(scoped).as("scoped: %s", scoped).containsEntry("group", "Identity");
        surveyAndCatalogue(BUILD);
        final Map<String, Object> built = agreed("build_translation_xslt", args("build", BUILD, "feeds",
                List.of(FEED), "schema_version", VERSION, "stream_ids", streams, "mapping", mapping()));
        dump("build_translation_xslt", built);
        assertThat(built).as("saved: %s", built.get("problems")).containsEntry("ok", true);
        final String pipeline = uuidOf(agreed("create_pipeline", args("build", BUILD, "group", "Identity",
                "template_uuid", templateUuid("translation", "Event Data (JSON)"))));

        // Stepped from the group's own records: each stream's first part, another table's, stepped past.
        final Map<String, Object> stepped = stepSample(pipeline, streams);
        dump("step_sample", stepped);
        assertThat(stepped).as("stepped clean: %s", stepped.get("groups")).containsEntry("verdict", "clean");
        assertThat(stepped.get("records_passed_over")).isEqualTo(2 * OTHERS);
        assertThat(stepped.get("records_stepped")).isEqualTo(2 * (OTHERS + OWN));

        // Documented from the records the build's survey chooses (decided by the user, 2026-12-03 and 2026-12-07): its
        // scope's examples, up to three a kind, then those streams' first records up to 300, those passed over
        // said. The three operations are one kind to the survey (OperationName isn't named like a kind field, and
        // no kind field is chosen within source types); its examples (three since 2026-12-15) and the fill step
        // each.
        final Map<String, Object> documented = agreed("write_documentation", args("build", BUILD, "pipeline_uuid",
                pipeline, "stream_ids", streams, "markdown", "# " + FEED + " Identity\n\n## Purpose and data\n\n"
                                                             + "Directory audit records.\n\n## Field mapping\n\n"
                                                             + "Generated.\n", "change", "Created"));
        dump("write_documentation", documented);
        final String docText = documentation(uuidOf(documented));
        assertThat(docText).contains("Stepped records chosen from the build's survey: 3 records, up to three of "
                                     + "each of the 1 kinds of record (by the values naming them, else by their "
                                     + "fields)")
                .contains("then those streams' first records, up to " + 300 + " in all")
                .contains("records of other source types, which it passes over, were stepped past and left out");
        for (final String operation : OPERATIONS) {
            assertThat(docText).as("%s documented from the group's records", operation).contains(operation);
        }

        // The clean step lets the group's records be processed: an Event for each.
        final Map<String, Object> done = process(pipeline, streams);
        dump("wait_for_processing", done);
        final List<Long> events = new ArrayList<>();
        list(done, "streams").forEach(stream -> ids(stream, "events").forEach(events::add));
        assertThat(events).as("Events streams: %s", done).hasSize(2);
        final Map<String, Object> checked = json("check_events", args("stream_ids", events));
        assertThat(map(checked, "schema")).as("Events valid: %s", checked).containsEntry("valid", true);
    }

    private static Map<String, Object> mapping() {
        return TestE2eSourceTypeGroups.jsonValue("""
                {"input": "json", "json_layout": "lines",
                 "common": [{"path": "EventTime/TimeCreated", "field": "TimeGenerated"},
                            {"path": "EventSource/System/Name", "value": "Entra ID"},
                            {"path": "EventSource/System/Environment", "value": "Prod"},
                            {"path": "EventSource/Generator", "value": "Entra ID"},
                            {"path": "EventSource/Device/Name", "value": "Entra ID"},
                            {"path": "EventSource/User/Id", "field": "InitiatedBy"}],
                 "events": [{"name": "audit",
                             "fields": [{"path": "EventDetail/TypeId", "field": "OperationName"},
                                        {"path": "EventDetail/Description", "field": "OperationName"},
                                        {"path": "EventDetail/Update/After/User/Id", "field": "Target"}]}]}""");
    }

    // A stream's first part: another table's records.
    private static List<String> securityEvents(final int stream) {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < OTHERS; i++) {
            lines.add("{\"Type\": \"SecurityEvent\", \"TimeGenerated\": \"2026-11-20T08:%02d:%02d.000Z\", "
                              .formatted(stream * 10 + i / 60, i % 60)
                      + "\"EventID\": " + (4624 + i % 3) + ", \"Computer\": \"fs0" + (i % 4) + "\", "
                      + "\"Account\": \"user" + i + "\"}");
        }
        return lines;
    }

    // A stream's last part: the group's table's records.
    private static List<String> auditLogs(final int stream) {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < OWN; i++) {
            lines.add("{\"Type\": \"AuditLogs\", \"TimeGenerated\": \"2026-11-20T09:%02d:%02d.000Z\", "
                              .formatted(stream * 10 + i / 60, i % 60)
                      + "\"OperationName\": \"" + OPERATIONS.get(i % OPERATIONS.size()) + "\", "
                      + "\"InitiatedBy\": \"admin" + (i % 2) + "@example.org\", "
                      + "\"Target\": \"user" + i + "@example.org\"}");
        }
        return lines;
    }

    // A raw stream of the feed, a part a list of lines, in order.
    private long sendParts(final List<List<String>> parts) {
        return securityContext.asProcessingUserResult(() -> {
            final MetaProperties properties = MetaProperties.builder()
                    .feedName(FEED)
                    .typeName(StreamTypeNames.RAW_EVENTS)
                    .createMs(System.currentTimeMillis())
                    .build();
            try (final Target target = streamStore.openTarget(properties)) {
                for (final List<String> part : parts) {
                    try (final OutputStreamProvider provider = target.next()) {
                        try (final OutputStream data = provider.get()) {
                            data.write((String.join("\n", part) + "\n").getBytes(StandardCharsets.UTF_8));
                        }
                    }
                }
                return target.getMeta().getId();
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }
}
