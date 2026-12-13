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

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/// The sample's fill, read once and only when the EventSource form asks of a field: the draft's form and the save's
/// read it alike.
class TestSampleFills {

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
