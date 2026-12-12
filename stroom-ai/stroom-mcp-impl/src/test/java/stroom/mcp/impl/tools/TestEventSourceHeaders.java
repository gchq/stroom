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

import stroom.ai.impl.AiConfig;
import stroom.ai.impl.tools.documents.DocumentAccess;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.api.StandardHeaderArguments;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The sample parts' stream meta headers collected as candidates for EventSource values.
class TestEventSourceHeaders {

    @Test
    void stroomsOwnReceiptHeadersAreSkippedAndTheSendersKept() {
        final Map<String, String> part = new LinkedHashMap<>();
        part.put(StandardHeaderArguments.FEED, "WEB");
        part.put(StandardHeaderArguments.GUID, "abc");
        part.put(StandardHeaderArguments.RECEIVED_TIME, "2026-12-11T00:00:00.000Z");
        part.put(StandardHeaderArguments.REMOTE_HOST, "relay01");
        part.put(StandardHeaderArguments.REMOTE_ADDRESS, "10.0.0.9");
        part.put("remotefile", "a.log");
        part.put("Compression", "ZIP");
        part.put("UploadUsername", "admin");
        // The sender's own: Stroom names Environment and Classification, but their values are the sender's.
        part.put(StandardHeaderArguments.ENVIRONMENT, "Production");
        part.put(StandardHeaderArguments.CLASSIFICATION, "OFFICIAL");
        part.put("Generator", "logstash");

        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(List.of(part));

        assertThat(headers.headers()).extracting(EventSourceHeaders.Header::name)
                .containsExactly("Environment", "Classification", "Generator");
        assertThat(headers.parts()).isEqualTo(1);
    }

    @Test
    void theUploadersHeaderStroomSetsOnUploadIsSkipped() {
        // Seen in a Haiku eval (2026-12-12): offered as "Header 'UploadedBy': admin (1 part)" for the Environment
        // and the Generator. Stroom sets it on upload, spelt as a literal with no StandardHeaderArguments constant.
        final Map<String, String> part = new LinkedHashMap<>();
        part.put(FeedUploads.UPLOADED_BY, "admin");
        part.put("Generator", "logstash");

        assertThat(EventSourceHeaders.of(List.of(part)).headers()).extracting(EventSourceHeaders.Header::name)
                .containsExactly("Generator");
        assertThat(EventSourceHeaders.isOwn("uploadedby")).isTrue();
    }

    @Test
    void headersKeptWithTheBuildLeaveStroomsOwnOut() {
        // The save's form reads the headers its draft kept: one kept before it was known as Stroom's is left out.
        final List<Map<String, Object>> kept = List.of(
                Map.of("name", "UploadedBy", "values", List.of(Map.of("value", "admin", "parts", 1)), "parts", 1),
                Map.of("name", "Generator", "values", List.of(Map.of("value", "logstash", "parts", 1)), "parts", 1));

        assertThat(EventSourceHeaders.Headers.fromJson(kept, 1).headers()).extracting(EventSourceHeaders.Header::name)
                .containsExactly("Generator");
    }

    @Test
    void partsDisagreeingKeepEachValueWithItsPartCountMostFirst() {
        final List<Map<String, String>> parts = List.of(
                Map.of("Environment", "Test"),
                Map.of("environment", "Production"),
                Map.of("Environment", "Production", "Hostname", "web01"),
                Map.of());

        final EventSourceHeaders.Headers headers = EventSourceHeaders.of(parts);

        final EventSourceHeaders.Header environment = headers.named("ENVIRONMENT").orElseThrow();
        // Spelt as the first part carrying it spells it; told apart in any case.
        assertThat(environment.name()).isEqualTo("Environment");
        assertThat(environment.values()).containsExactly(Map.entry("Production", 2), Map.entry("Test", 1));
        assertThat(environment.parts()).isEqualTo(3);
        assertThat(headers.named("Hostname").orElseThrow().parts()).isEqualTo(1);
        assertThat(headers.parts()).isEqualTo(4);
        assertThat(headers.named("Missing")).isEmpty();
        assertThat(headers.toJson().getFirst()).containsEntry("name", "Environment").containsEntry("parts", 3)
                .containsEntry("of", 4)
                .containsEntry("values", List.of(Map.of("value", "Production", "parts", 2),
                        Map.of("value", "Test", "parts", 1)));
    }

    @Test
    void blankValuesAndNoPartsGiveNoHeaders() {
        assertThat(EventSourceHeaders.of(List.of(Map.of("Generator", "  ")))
                .headers()).isEmpty();
        assertThat(EventSourceHeaders.of(List.of()).parts()).isZero();
        assertThat(EventSourceHeaders.of(null).headers()).isEmpty();
        assertThat(EventSourceHeaders.isOwn(null)).isTrue();
        assertThat(EventSourceHeaders.isOwn(" receivedtime ")).isTrue();
        assertThat(EventSourceHeaders.isOwn("MyHostName")).isFalse();
    }

    @Test
    void eachPartOfEachStreamIsReadAndOneThatCantBeCountsAsCarryingNone() {
        final StreamReader reader = Mockito.mock(StreamReader.class);
        Mockito.when(reader.partCount(1L)).thenReturn(2);
        Mockito.when(reader.partCount(2L)).thenThrow(new IllegalStateException("gone"));
        Mockito.when(reader.partAttributes(1L, 0)).thenReturn(Map.of("Environment", "Test"));
        Mockito.when(reader.partAttributes(1L, 1)).thenThrow(new IllegalStateException("unreadable"));
        Mockito.when(reader.partAttributes(2L, 0)).thenReturn(Map.of("Environment", "Production"));
        final SampleStreamTexts texts = new SampleStreamTexts(reader, Mockito.mock(DocumentAccess.class),
                AiConfig::new);

        final List<Map<String, String>> parts = texts.partHeaders(List.of(1L, 2L));

        assertThat(parts).containsExactly(Map.of("Environment", "Test"), Map.of(),
                Map.of("Environment", "Production"));
    }
}
