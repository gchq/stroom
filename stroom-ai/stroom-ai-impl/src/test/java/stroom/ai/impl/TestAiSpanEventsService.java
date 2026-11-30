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
import stroom.ai.impl.tools.time.ChatBrowserZones;
import stroom.ai.impl.tools.time.PreferredTimeZones;
import stroom.ai.impl.tools.timeline.SpanEventZone;
import stroom.ai.impl.workspace.ChatWorkspace;
import stroom.ai.impl.workspace.WorkspacePath;
import stroom.ai.shared.AiSpanEvent;
import stroom.ai.shared.AiSpanEventColumn;
import stroom.ai.shared.AiSpanEvents;
import stroom.ai.shared.GetAiSpanEventValuesRequest;
import stroom.ai.shared.GetAiSpanEventsRequest;
import stroom.dashboard.shared.ColumnValue;
import stroom.query.api.UserTimeZone;
import stroom.util.shared.PageRequest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class TestAiSpanEventsService {

    private static final int CHAT = 7;
    private static final WorkspacePath TABLE = WorkspacePath.parse("/outputs/timelines/pat/spans.csv");
    private static final WorkspacePath EVENTS = WorkspacePath.parse("/outputs/timelines/pat/events.csv");

    @TempDir
    Path tempDir;

    private final AiService aiService = Mockito.mock(AiService.class);
    private final ChatWorkspace workspace = Mockito.mock(ChatWorkspace.class);
    private final PreferredTimeZones preferredTimeZones = Mockito.mock(PreferredTimeZones.class);
    private final ChatBrowserZones browserZones = new ChatBrowserZones();
    private final AiSpanEventsService service = new AiSpanEventsService(aiService, workspace, preferredTimeZones,
            browserZones);

    @BeforeEach
    void setUp() {
        Mockito.when(preferredTimeZones.forCurrentUser()).thenReturn(UserTimeZone::utc);
    }

    @Test
    void theChatsOwnerGetsABarsEventsFromTheEventsTableBesideTheChartsTable() throws IOException {
        file(TABLE, "span,start,end\ns1,,\n");
        file(EVENTS, "time,label,StreamId,EventId,span\n2026-10-23T01:00:00.000Z,View mail,5,9,s1\n");

        final AiSpanEvents events = service.getSpanEvents(new GetAiSpanEventsRequest(CHAT, TABLE.path(), "s1"));

        Mockito.verify(aiService).verifyOwnership(CHAT);
        assertThat(events.getEvents()).singleElement().satisfies(event -> assertThat(
                event.get(AiSpanEventColumn.EVENT)).isEqualTo("View mail"));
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

    @Test
    void theEventsArePagedPastTheOldCapOfFiveHundred() throws IOException {
        // Chat 197 (2026-11-29): the dialog listed the first 500 events only; the grid pages through them all.
        final StringBuilder events = new StringBuilder("time,label,StreamId,EventId,span\n");
        for (int i = 0; i < 620; i++) {
            events.append("2026-10-23T01:00:00.000Z,Event ").append(i).append(",5,").append(i + 1).append(",s1\n");
        }
        file(TABLE, "span,start,end\ns1,,\n");
        file(EVENTS, events.toString());

        final AiSpanEvents page = service.getSpanEvents(new GetAiSpanEventsRequest(CHAT, TABLE.path(), "s1", "UTC",
                new PageRequest(600, 100), null, null, null));

        assertThat(page.getEvents()).hasSize(20);
        assertThat(page.getEvents().getFirst().get(AiSpanEventColumn.EVENT)).isEqualTo("Event 600");
        assertThat(page.getTotal()).isEqualTo(620);
        assertThat(page.getFiltered()).isEqualTo(620);
        assertThat(page.getOffset()).isEqualTo(600);
    }

    @Test
    void theTimesAreInTheUsersZoneWhereItFitsTheChartsOffsetsElseUtcSayingSo() throws IOException {
        file(TABLE, "span,start,end\ns1,,\n");
        file(EVENTS, "time,label,StreamId,EventId,span\n2026-11-02T01:00:00.000Z,View mail,5,9,s1\n");
        Mockito.when(preferredTimeZones.forCurrentUser())
                .thenReturn(() -> UserTimeZone.fromId("Australia/Canberra"));

        final AiSpanEvents inZone = service.getSpanEvents(request("GMT +10:00 / +11:00"));
        assertThat(inZone.getEvents()).extracting(AiSpanEvent::getTime).containsExactly("2026-11-02 12:00:00");
        assertThat(inZone.getZone()).isEqualTo("GMT +10:00 / +11:00");
        assertThat(inZone.getZoneNote()).isNull();

        final AiSpanEvents noZone = service.getSpanEvents(request(null));
        assertThat(noZone.getEvents()).extracting(AiSpanEvent::getTime).containsExactly("2026-11-02 01:00:00");
        assertThat(noZone.getZone()).isEqualTo("UTC");
        assertThat(noZone.getZoneNote()).isEqualTo(SpanEventZone.NO_ZONE);

        // A Local preference: the chat's browser's zone.
        Mockito.when(preferredTimeZones.forCurrentUser()).thenReturn(UserTimeZone::local);
        browserZones.record(CHAT, "Australia/Canberra");
        assertThat(service.getSpanEvents(request("GMT +10:00 / +11:00")).getZoneNote()).isNull();
        // Unread preferences: a single offset is still the chart's.
        Mockito.when(preferredTimeZones.forCurrentUser()).thenReturn(() -> null);
        assertThat(service.getSpanEvents(request("GMT +11:00")).getEvents()).extracting(AiSpanEvent::getTime)
                .containsExactly("2026-11-02 12:00:00");
    }

    @Test
    void theChatsOwnerGetsAColumnsValuesAndAnotherUserIsRefused() throws IOException {
        file(TABLE, "span,start,end\ns1,,\n");
        file(EVENTS, "time,label,host,StreamId,EventId,span\n2026-10-23T01:00:00.000Z,View mail,ws-1,5,9,s1\n"
                     + "2026-10-23T02:00:00.000Z,Edit,ws-1,5,10,s1\n");
        final GetAiSpanEventValuesRequest values = new GetAiSpanEventValuesRequest(request("UTC"),
                AiSpanEventColumn.HOST.getId(), null, null);

        assertThat(service.getSpanEventValues(values).getValues()).extracting(ColumnValue::getValue,
                ColumnValue::getCount).containsExactly(tuple("ws-1", 2L));

        Mockito.doThrow(new SecurityException("not yours")).when(aiService).verifyOwnership(CHAT);
        Mockito.clearInvocations(workspace);
        assertThatThrownBy(() -> service.getSpanEventValues(values)).isInstanceOf(SecurityException.class);
        Mockito.verifyNoInteractions(workspace);
    }

    private static GetAiSpanEventsRequest request(final String zone) {
        return new GetAiSpanEventsRequest(CHAT, TABLE.path(), "s1", zone, null, null, null, List.of());
    }

    private void file(final WorkspacePath path, final String content) throws IOException {
        final Path local = tempDir.resolve(path.path().substring(path.path().lastIndexOf('/') + 1));
        Files.writeString(local, content);
        Mockito.when(workspace.find(CHAT, path)).thenReturn(Optional.of(1));
        Mockito.when(workspace.localFile(CHAT, path)).thenReturn(local);
    }
}
