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

import stroom.ai.api.ElasticDocumentPages;
import stroom.ai.api.ElasticDocumentPages.Hit;
import stroom.ai.api.ElasticDocumentPages.Page;
import stroom.ai.api.ElasticDocumentPages.PageRequest;
import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.timeline.TimelineReader.RoleRead;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;
import stroom.task.api.TaskTerminatedException;
import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Tests [TimelineWholeFields]: the objects kept whole read by the events' document ids and written a line an
/// event, capped in bytes an event and in events.
class TestTimelineWholeFields {

    private static final TimelineKeptFields.Kept KEPT = new TimelineKeptFields.Kept(List.of(List.of()), List.of(),
            List.of(List.of("Recipients")));

    @TempDir
    Path tempDir;

    private final ElasticDocumentPages documents = Mockito.mock(ElasticDocumentPages.class);

    @Test
    void eachEventsObjectsAreReadByItsDocumentsIdAndWrittenALineKeyedByItsStreamAndEvent() throws IOException {
        Mockito.when(documents.page(Mockito.any())).thenAnswer(invocation -> {
            final PageRequest request = invocation.getArgument(0);
            return new Page(request.ids().stream()
                    .filter(id -> !id.equals("gone"))
                    .map(id -> new Hit(id, Map.of("Recipients", List.of(Map.of("Name", "bob-" + id),
                            Map.of("Name", "ann-" + id))), "mail-2026"))
                    .toList(), null, "{}", 1);
        });
        final List<Event> events = List.of(event("mail-2026/d2/a", 2_000L, "7", "2"),
                event("mail-2026/d1/a", 1_000L, "7", "1"),
                // The same document in a second role: one line.
                event("mail-2026/d1/b", 1_000L, "7", "1"),
                event("mail-2026/gone/a", 3_000L, "7", "3"),
                event("mail-2026/d4/a", 4_000L, null, null));

        final TimelineWholeFields.Written written = TimelineWholeFields.read(documents, List.of(source()), KEPT,
                events, 100, null, () -> false, tempDir.resolve("lines"));

        assertThat(Files.readAllLines(written.temp())).containsExactly(
                "{\"StreamId\":\"7\",\"EventId\":\"1\",\"Recipients\":[{\"Name\":\"bob-d1\"},{\"Name\":\"ann-d1\"}]}",
                "{\"StreamId\":\"7\",\"EventId\":\"2\",\"Recipients\":[{\"Name\":\"bob-d2\"},{\"Name\":\"ann-d2\"}]}");
        assertThat(written.lines()).isEqualTo(2);
        assertThat(written.fields()).containsExactly("Recipients");
        assertThat(written.notes()).anySatisfy(note -> assertThat(note).startsWith("1 event(s) have no StreamId"))
                .anySatisfy(note -> assertThat(note).startsWith("1 event(s) weren't found again"));
        final ArgumentCaptor<PageRequest> asked = ArgumentCaptor.forClass(PageRequest.class);
        Mockito.verify(documents).page(asked.capture());
        assertThat(asked.getValue().ids()).containsExactly("d1", "d2", "gone");
        assertThat(asked.getValue().fields()).containsExactly("Recipients");
    }

    @Test
    void theEventsPastTheCapAreLeftOutAndSaidAndIdsAreReadAThousandAtATime() throws IOException {
        Mockito.when(documents.page(Mockito.any())).thenAnswer(invocation -> new Page(
                invocation.<PageRequest>getArgument(0).ids().stream()
                        .map(id -> new Hit(id, Map.of("Recipients", List.of()), null))
                        .toList(), null, "{}", 1));
        final List<Event> events = IntStream.range(0, 1_500)
                .mapToObj(i -> event("mail/d" + i + "/a", i, "7", String.valueOf(i)))
                .toList();

        final TimelineWholeFields.Written written = TimelineWholeFields.read(documents, List.of(source()), KEPT,
                events, 1_200, null, () -> false, tempDir.resolve("lines"));

        assertThat(written.lines()).isEqualTo(1_200);
        assertThat(written.notes()).contains("300 event(s) past the first 1200 aren't in events.jsonl.");
        Mockito.verify(documents, Mockito.times(2)).page(Mockito.any());
    }

    @Test
    void aSourceThatRefusesIsSaidAndAStopEndsTheRead() {
        Mockito.when(documents.page(Mockito.any())).thenThrow(new ElasticDocumentPages.Refusal(
                ElasticDocumentPages.Reason.TIMEOUT, "too slow"));
        final List<Event> events = List.of(event("mail/d1/a", 1L, "7", "1"));

        assertThat(TimelineWholeFields.read(documents, List.of(source()), KEPT, events, 10, null, () -> false,
                tempDir.resolve("a")).notes()).singleElement().asString().contains("couldn't be read (too slow)");

        Mockito.reset(documents);
        Mockito.when(documents.page(Mockito.any())).thenThrow(new ElasticDocumentPages.Refusal(
                ElasticDocumentPages.Reason.STOPPED, "stopped"));
        assertThatThrownBy(() -> TimelineWholeFields.read(documents, List.of(source()), KEPT, events, 10, null,
                () -> true, tempDir.resolve("b"))).isInstanceOf(TaskTerminatedException.class);
    }

    @Test
    void aLineOverTheCapLeavesOutTheEndOfItsArrayCountingWhatWasLeftOut() {
        final List<Object> recipients = new ArrayList<>();
        for (int i = 0; i < 2_000; i++) {
            recipients.add(Map.of("Name", "recipient-" + i + "-" + "x".repeat(40)));
        }

        final TimelineWholeFields.Line line = TimelineWholeFields.line(event("m/d/a", 1L, "7", "1"),
                List.of("Recipients"), Map.of("Recipients", recipients));

        assertThat(line.cut()).isTrue();
        assertThat(line.text().length()).isLessThanOrEqualTo(TimelineWholeFields.MAX_EVENT_BYTES);
        final Map<String, Object> parsed = JsonUtil.readValue(line.text(), Map.class);
        final int kept = ((List<?>) parsed.get("Recipients")).size();
        assertThat(kept).isPositive();
        assertThat(((Number) parsed.get("Recipients_left_out")).intValue()).isEqualTo(2_000 - kept);
        // The first objects kept, in order.
        assertThat(String.valueOf(((List<?>) parsed.get("Recipients")).getFirst())).contains("recipient-0-");

        // One object too large on its own: none kept, said.
        final TimelineWholeFields.Line huge = TimelineWholeFields.line(event("m/d/a", 1L, "7", "1"),
                List.of("Body"), Map.of("Body", Map.of("text", "y".repeat(TimelineWholeFields.MAX_EVENT_BYTES))));
        assertThat(huge.cut()).isTrue();
        assertThat(huge.text()).isEqualTo("{\"StreamId\":\"7\",\"EventId\":\"1\",\"left_out\":\"the objects are "
                                          + "larger than 64 KiB\"}");
    }

    @Test
    void aFieldsValueIsFoundThroughObjectsDottedKeysAndArrays() {
        final Map<String, Object> source = Map.of("Email", Map.of("Recipients", List.of(Map.of("Name", "bob"))),
                "a.b", List.of(Map.of("c", 1)), "Resources", List.of(Map.of("grants", List.of(Map.of("role", "r1"))),
                        Map.of("grants", List.of(Map.of("role", "r2")))));

        assertThat(TimelineWholeFields.at(source, "Email.Recipients")).isEqualTo(List.of(Map.of("Name", "bob")));
        assertThat(TimelineWholeFields.at(source, "a.b")).isEqualTo(List.of(Map.of("c", 1)));
        // Through an array: each of its objects' values, gathered.
        assertThat(TimelineWholeFields.at(source, "Resources.grants")).isEqualTo(List.of(Map.of("role", "r1"),
                Map.of("role", "r2")));
        assertThat(TimelineWholeFields.at(source, "Nope")).isNull();
        assertThat(TimelineWholeFields.docKey("idx/some/id/tag")).isEqualTo("idx/some/id");
    }

    private static Event event(final String id, final long time, final String streamId, final String eventId) {
        return new Event(time, 0, id, Role.ACTION, "send", null, null, null, null, null, null, streamId, eventId);
    }

    private static Source source() {
        return new Source("Mail", new DocRef(ElasticIndexDoc.TYPE, "mail-uuid", "Mail"), "UserId",
                JoinKeys.Kind.TEXT, List.<Transform>of(), null, null, null, null, null, null, true,
                List.of(new RoleRead(Role.ACTION, null, null)), true, List.of(), List.of("pat"),
                PersonScope.By.LOGON, List.of(), Map.of());
    }
}
