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

package stroom.ai.impl;

import stroom.ai.api.AiService;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventsRequest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestAiSpanEventsService {

    private static final int CHAT = 7;
    private static final WorkspacePath TABLE = WorkspacePath.parse("/outputs/timelines/pat/spans.csv");
    private static final WorkspacePath EVENTS = WorkspacePath.parse("/outputs/timelines/pat/events.csv");

    @TempDir
    Path tempDir;

    private final AiService aiService = Mockito.mock(AiService.class);
    private final ChatWorkspace workspace = Mockito.mock(ChatWorkspace.class);
    private final AiSpanEventsService service = new AiSpanEventsService(aiService, workspace);

    @Test
    void theChatsOwnerGetsABarsEventsFromTheEventsTableBesideTheChartsTable() throws IOException {
        file(TABLE, "span,start,end\ns1,,\n");
        file(EVENTS, "time,label,StreamId,EventId,span\n2026-10-23T01:00:00.000Z,View mail,5,9,s1\n");

        final AiSpanEvents events = service.getSpanEvents(new GetAiSpanEventsRequest(CHAT, TABLE.path(), "s1"));

        Mockito.verify(aiService).verifyOwnership(CHAT);
        assertThat(events.getEvents()).singleElement().satisfies(event -> assertThat(event.getLabel())
                .isEqualTo("View mail"));
    }

    @Test
    void anotherUsersChatIsRefusedBeforeAnyFileIsRead() {
        Mockito.doThrow(new SecurityException("not yours")).when(aiService).verifyOwnership(CHAT);

        assertThatThrownBy(() -> service.getSpanEvents(new GetAiSpanEventsRequest(CHAT, TABLE.path(), "s1")))
                .isInstanceOf(SecurityException.class);
        Mockito.verifyNoInteractions(workspace);
    }

    @Test
    void noTableOrNoEventsTableBesideItSaysSo() throws IOException {
        Mockito.when(workspace.find(Mockito.eq(CHAT), Mockito.any())).thenReturn(Optional.empty());
        assertThat(service.getSpanEvents(new GetAiSpanEventsRequest(CHAT, TABLE.path(), "s1")).getMessage())
                .contains("is no longer in the chat's workspace");

        file(TABLE, "span\ns1\n");
        assertThat(service.getSpanEvents(new GetAiSpanEventsRequest(CHAT, TABLE.path(), "s1")).getMessage())
                .isEqualTo("There is no events table beside " + TABLE.path() + ", so the bar's events can't be "
                           + "listed.");
        assertThat(service.getSpanEvents(new GetAiSpanEventsRequest(CHAT, "not a path", "s1")).getMessage())
                .startsWith("The chart's table isn't a workspace file");
    }

    private void file(final WorkspacePath path, final String content) throws IOException {
        final Path local = tempDir.resolve(path.path().substring(path.path().lastIndexOf('/') + 1));
        Files.writeString(local, content);
        Mockito.when(workspace.find(CHAT, path)).thenReturn(Optional.of(1));
        Mockito.when(workspace.localFile(CHAT, path)).thenReturn(local);
    }
}
