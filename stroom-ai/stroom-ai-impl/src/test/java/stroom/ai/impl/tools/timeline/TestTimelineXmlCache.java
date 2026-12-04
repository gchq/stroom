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

import stroom.ai.impl.FakeTabWorkspace;
import stroom.ai.impl.workspace.SessionWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestTimelineXmlCache {

    private static final int CHAT = 1;
    private static final WorkspacePath PATH = WorkspacePath.parse("/outputs/timelines/pat/"
                                                                  + TimelineXmlCache.FILE);
    private static final List<String> HOST = List.of("EventSource/Device/HostName");
    private static final List<String> SUBJECT = List.of("EventDetail/*/*/Subject", "EventDetail/*/Subject");
    private static final String LOCK = "<Event><EventSource><Device><HostName>WS-09</HostName></Device>"
                                       + "</EventSource><EventDetail><Authenticate><Action>ScreenLock</Action>"
                                       + "<Device><IPAddress>10.0.0.9</IPAddress></Device></Authenticate>"
                                       + "</EventDetail></Event>";
    private static final String SEND = "<Event><EventDetail><TypeId>mail</TypeId><Send><Email><Subject>Q3 &amp; Q4"
                                       + "</Subject></Email></Send></EventDetail></Event>";
    private static final String NOT_EVENT = "<Event><EventTime/></Event>";

    @TempDir
    Path tempDir;

    private FakeTabWorkspace files;
    private SessionWorkspace workspace;

    @BeforeEach
    void setUp() {
        files = new FakeTabWorkspace(tempDir);
        Mockito.when(files.workspace().readLines(Mockito.anyInt(), Mockito.any(WorkspacePath.class),
                Mockito.anyLong(), Mockito.anyInt())).thenAnswer(invocation -> files.content(
                invocation.<WorkspacePath>getArgument(1).path()).orElse("").lines().toList());
        workspace = new SessionWorkspace(files.workspace(), CHAT);
    }

    @Test
    void factsKeptByOneRunAreTheNextRunsAsTheXmlGaveThem() {
        final TimelineXmlCache first = TimelineXmlCache.load(workspace, PATH, "v1");
        final TimelineXmlCache.Lookup lookup = first.lookup(Map.of(9L, List.of(1L, 2L, 3L)), List.of(HOST,
                SUBJECT));
        assertThat(lookup.toRead()).isEqualTo(3);
        assertThat(lookup.reused()).isZero();
        final EventXmlFacts read = first.complete(lookup, Map.of("9:1", LOCK, "9:2", SEND, "9:3", NOT_EVENT),
                List.of(HOST, SUBJECT));
        first.write(workspace, PATH, "v1", TimelineXmlCache.MAX_BYTES);

        final TimelineXmlCache second = TimelineXmlCache.load(workspace, PATH, "v1");
        final TimelineXmlCache.Lookup again = second.lookup(Map.of(9L, List.of(1L, 2L, 3L, 4L)), List.of(HOST,
                SUBJECT));

        // Only the event not seen before is read.
        assertThat(again.unread()).isEqualTo(Map.of(9L, List.of(4L)));
        assertThat(again.reused()).isEqualTo(3);
        final EventXmlFacts kept = again.known();
        for (final String key : List.of("9:1", "9:2", "9:3")) {
            assertThat(kept.has(key)).isTrue();
            assertThat(kept.classified(key)).isEqualTo(read.classified(key));
            assertThat(kept.value(key, HOST)).isEqualTo(read.value(key, HOST));
            assertThat(kept.value(key, SUBJECT)).isEqualTo(read.value(key, SUBJECT));
        }
        assertThat(kept.classified("9:1")).hasValueSatisfying(classified -> {
            assertThat(classified.element()).isEqualTo("Authenticate");
            assertThat(classified.action()).isEqualTo("ScreenLock");
            assertThat(classified.keys()).isNotEmpty();
        });
        assertThat(kept.value("9:1", HOST)).contains("WS-09");
        assertThat(kept.value("9:2", SUBJECT)).contains("Q3 & Q4");
        // An event with no EventDetail read, so not read again, with nothing to give.
        assertThat(kept.classified("9:3")).isEmpty();
        assertThat(kept.value("9:3", HOST)).isEmpty();
    }

    @Test
    void factsWorkedOutByOtherCodeAreReadAgain() {
        final TimelineXmlCache first = TimelineXmlCache.load(workspace, PATH, "v1");
        first.complete(first.lookup(Map.of(9L, List.of(1L)), List.of()), Map.of("9:1", LOCK), List.of());
        first.write(workspace, PATH, "v1", TimelineXmlCache.MAX_BYTES);

        final TimelineXmlCache.Lookup other = TimelineXmlCache.load(workspace, PATH, "v2").lookup(Map.of(9L,
                List.of(1L)), List.of());

        assertThat(other.unread()).isEqualTo(Map.of(9L, List.of(1L)));
        assertThat(other.reused()).isZero();
        assertThat(TimelineXmlCache.VERSION).isNotBlank().doesNotStartWith("unknown");
    }

    @Test
    void anEventKeptWithoutThePathsAStepWantsIsReadAgainAndKeptWithThem() {
        final TimelineXmlCache first = TimelineXmlCache.load(workspace, PATH, "v1");
        first.complete(first.lookup(Map.of(9L, List.of(1L)), List.of()), Map.of("9:1", LOCK), List.of());
        first.write(workspace, PATH, "v1", TimelineXmlCache.MAX_BYTES);

        final TimelineXmlCache second = TimelineXmlCache.load(workspace, PATH, "v1");
        final TimelineXmlCache.Lookup lanes = second.lookup(Map.of(9L, List.of(1L)), List.of(HOST));
        assertThat(lanes.unread()).isEqualTo(Map.of(9L, List.of(1L)));
        second.complete(lanes, Map.of("9:1", LOCK), List.of(HOST));
        // Within the run, its XML held: another step wanting other paths doesn't read it again.
        assertThat(second.lookup(Map.of(9L, List.of(1L)), List.of(SUBJECT)).toRead()).isZero();
        second.write(workspace, PATH, "v1", TimelineXmlCache.MAX_BYTES);

        final TimelineXmlCache.Lookup third = TimelineXmlCache.load(workspace, PATH, "v1").lookup(Map.of(9L,
                List.of(1L)), List.of(HOST, SUBJECT));
        assertThat(third.toRead()).isZero();
        assertThat(third.known().value("9:1", HOST)).contains("WS-09");
    }

    @Test
    void pastItsBoundsTheEventsUsedLeastRecentlyAreDropped() {
        final TimelineXmlCache cache = TimelineXmlCache.load(workspace, PATH, "v1");
        final Map<String, String> xml = new LinkedHashMap<>();
        for (long id = 1; id <= 10; id++) {
            xml.put("9:" + id, SEND);
        }
        cache.complete(cache.lookup(Map.of(9L, List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L)), List.of()), xml,
                List.of());
        // Event 1 used again, so it is the most recent.
        cache.lookup(Map.of(9L, List.of(1L)), List.of());
        cache.write(workspace, PATH, "v1", Long.MAX_VALUE);
        final List<String> lines = files.content(PATH.path()).orElseThrow().lines().toList();
        assertThat(lines).hasSize(11);
        final long eventBytes = lines.get(1).length() + 1L;

        // Room for the first line and four events.
        cache.complete(cache.lookup(Map.of(9L, List.of(11L)), List.of()), Map.of("9:11", SEND), List.of());
        cache.write(workspace, PATH, "v1", lines.getFirst().length() + 1L + eventBytes * 4 + 4);

        final TimelineXmlCache.Lookup after = TimelineXmlCache.load(workspace, PATH, "v1").lookup(Map.of(9L,
                List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L, 11L)), List.of());
        assertThat(after.known().keys()).containsExactlyInAnyOrder("9:9", "9:10", "9:1", "9:11");
    }

    @Test
    void aCacheForThisRunAloneIsNeverWritten() {
        final TimelineXmlCache cache = TimelineXmlCache.forThisRun();
        cache.complete(cache.lookup(Map.of(9L, List.of(1L)), List.of()), Map.of("9:1", LOCK), List.of());
        cache.write(workspace, PATH, "v1", TimelineXmlCache.MAX_BYTES);

        assertThat(files.content(PATH.path())).isEmpty();
        // Within the run its XML is held all the same.
        assertThat(cache.lookup(Map.of(9L, List.of(1L)), List.of(HOST)).toRead()).isZero();
    }

    @Test
    void aFileThatIsNotACacheIsReadAsEmpty() {
        workspace.write(PATH, "not json\n{\"k\":1}\n", null);

        final TimelineXmlCache.Lookup lookup = TimelineXmlCache.load(workspace, PATH, "v1").lookup(Map.of(9L,
                List.of(1L)), List.of());

        assertThat(lookup.toRead()).isEqualTo(1);
    }
}
