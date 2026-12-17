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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.generation.TranslationMapping;
import stroom.ai.impl.tools.sample.SplitterDryRun;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.validation.EventSchema;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/// The sample's fill, read once and only when the EventSource form asks of a field: the draft's form and the save's
/// read it alike.
class TestSampleFills {

    private static final EventSchema SCHEMA = EventSchema.parse(TranslationWorld.resource("event-logging-v4.1.0.xsd"));
    // Keys holding spaces: inside, nested, and at a key's ends (asked by the user 2026-12-13).
    private static final String SPACED_JSON = """
            {"time": "2026-10-01T10:00:00Z", "Host Name": "web01", "device info": {"host name": "dev01"}, \
            " Pad Name ": "pad01", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "Host Name": "", "device info": {"host name": ""}, " Pad Name ": "", \
            "action": "logout"}
            """;
    // Headings holding spaces: inside, and at a heading's ends (which Data Splitter trims).
    private static final String SPACED_CSV = """
            time,Host Name, Pad Name ,action
            2026-10-01T10:00:00Z,web01,pad01,login
            2026-10-01T10:01:00Z,,,logout
            """;
    private static final String RECORDS = """
            {"time": "2026-10-01T10:00:00Z", "host": "web01", "action": "login"}
            {"time": "2026-10-01T10:01:00Z", "host": "", "action": "logout"}
            """;

    @Test
    void theRecordsAreReadOnlyWhenAFieldIsAskedAndOnlyOnce() {
        final AtomicInteger reads = new AtomicInteger();
        final TranslationMapping mapping = mapping();

        final EventSourceForm.SampleFill fill = SampleFills.readOnce(() -> {
            reads.incrementAndGet();
            return SampleFills.records(mapping, List.of(RECORDS), null);
        });

        assertThat(reads).hasValue(0);
        assertThat(fill.values("host")).hasValue(Arrays.asList("web01", null));
        assertThat(fill.values("action")).hasValue(List.of("login", "logout"));
        assertThat(reads).hasValue(1);
    }

    @Test
    void recordsThatCantBeReadTellNothingAndAreNotReadAgain() {
        final AtomicInteger reads = new AtomicInteger();
        final EventSourceForm.SampleFill failing = SampleFills.readOnce(() -> {
            reads.incrementAndGet();
            throw new IllegalStateException("unreadable");
        });
        final EventSourceForm.SampleFill none = SampleFills.readOnce(() -> null);

        assertThat(failing.values("host")).isEmpty();
        assertThat(failing.values("host")).isEmpty();
        assertThat(reads).hasValue(1);
        assertThat(none.values("host")).isEmpty();
    }

    @Test
    void aFieldWhoseNameHoldsSpacesIsAskedItsFallbackFromTheRecordsAsReadInItsOwnRow() {
        final SplitterSpec spec = SplitterDryRun.inferSpec(SPACED_CSV).spec();
        // A JSON key's white space is normalised as it is read (decided by the user 2026-12-13): ' Pad Name ' is
        // 'Pad Name', as a CSV heading is.
        Map.of("Host Name", "web01", "device info.host name", "dev01", "Pad Name", "pad01")
                .forEach((field, value) -> assertAskedInItsRow(true, SPACED_JSON, null, field, value));
        Map.of("Host Name", "web01", "Pad Name", "pad01")
                .forEach((field, value) -> assertAskedInItsRow(false, SPACED_CSV, spec, field, value));
    }

    // A mapping reading Device/HostName from the field, its records read from the text as the form reads them: the
    // field's fill, and its row asking its fallback, named as it is spelt.
    private static void assertAskedInItsRow(final boolean json,
                                            final String text,
                                            final SplitterSpec spec,
                                            final String field,
                                            final String value) {
        final Map<String, Object> mapping = spacedMapping(json, field);
        final TranslationMapping parsed = TranslationMapping.fromJson(mapping);
        final EventSourceForm.SampleFill fill = SampleFills.readOnce(() -> SampleFills.records(parsed,
                List.of(text), spec));
        assertThat(fill.values(field)).as(field).hasValue(Arrays.asList(value, null));

        final EventSourceForm.Row row = EventSourceForm.plan(mapping, EventSourceForm.candidates(SCHEMA),
                EventSourceHeaders.of(List.of()), Map.of(), Map.of("System/Environment", "Prod", "Generator", "app"),
                Map.of("System/Name", EventSourceForm.Answer.parse("App")), Set.of(), List.of(),
                EventSourceForm.required(SCHEMA), fill).rows().getFirst();

        assertThat(row.options()).extracting(EventSourceForm.Option::label)
                .startsWith("Device/HostName: Record field '" + field + "'");
        // The emptiness is shown in the chat's table above the form (decided by the user 2026-12-17), not in the row.
        assertThat(EventSourceForm.sourcesTable(List.of(row))).hasValueSatisfying(table -> assertThat(table)
                .contains("| Record field '" + field + "' | " + value + " (1 record); empty in 1 of 2 sampled "
                          + "records |"));
        assertThat(EventSourceForm.answered(row, "Device/HostName: Record field '" + field + "'", "unknown"))
                .isEqualTo(new EventSourceForm.Answer(field, null, "unknown"));
    }

    // A mapping reading Device/HostName from the field given.
    private static Map<String, Object> spacedMapping(final boolean json, final String field) {
        final Map<String, Object> mapping = new LinkedHashMap<>();
        mapping.put("input", json
                ? "json"
                : "data_splitter");
        mapping.put("common", List.of(
                Map.of("path", "EventTime/TimeCreated", "field", "time"),
                Map.of("path", "EventSource/Device/HostName", "field", field)));
        mapping.put("events", List.of(Map.of("name", "all", "allow_unknown", "a test", "fields", List.of(
                Map.of("path", "EventDetail/TypeId", "field", "action")))));
        return mapping;
    }

    private static TranslationMapping mapping() {
        return TranslationMapping.fromJson(Map.of(
                "input", "json",
                "common", List.of(
                        Map.of("path", "EventTime/TimeCreated", "field", "time"),
                        Map.of("path", "EventSource/Device/HostName", "field", "host")),
                "events", List.of(Map.of("name", "all", "allow_unknown", "a test", "fields", List.of(
                        Map.of("path", "EventDetail/TypeId", "field", "action"))))));
    }
}
