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

import stroom.ai.api.ElasticKeyStreams.Transform;
import stroom.ai.impl.tools.sequence.JoinKeys;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Classified;
import stroom.ai.impl.tools.timeline.EventXmlClassifier.Route;
import stroom.ai.impl.tools.timeline.TimelineReader.RoleRead;
import stroom.ai.impl.tools.timeline.TimelineReader.Source;
import stroom.ai.impl.tools.timeline.TimelineSessions.Event;
import stroom.ai.impl.tools.timeline.TimelineSessions.Role;
import stroom.docref.DocRef;
import stroom.search.elastic.shared.ElasticIndexDoc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestFocusApplications {

    private static final List<Source> SOURCES = List.of(source("Endpoint"), source("Proxy"));

    private final List<Event> events = new ArrayList<>();
    private final Map<String, Classified> classified = new LinkedHashMap<>();

    @Test
    void aCatalogueBuiltSourcesFocusEventsWithNoApplicationSayWhereTheSchemaPutsIt() {
        // Otherwise the window's title is placed in Object/Name and its handle in Object/Id, its application nowhere.
        for (int i = 0; i < 4; i++) {
            window(0, Role.FOCUS, null, "View", "Focus-Window", Map.of("Object/Name", "Report " + i,
                    "Object/Id", "0x" + i));
        }
        window(1, Role.ACTION, null, "View", "Page", Map.of());

        final Map<Integer, String> notes = FocusApplications.notes(SOURCES, events, classified);

        assertThat(notes).containsOnlyKeys(0);
        assertThat(notes.get(0)).isEqualTo("4 of its 4 window focus, open or close event(s) have no application, "
                                           + "so its focus sessions are keyed on window titles meanwhile, with no "
                                           + "application to group them by. To add it, place the application in "
                                           + "the source's catalogue on Focus-Window: a Data of the View's object "
                                           + "(`EventDetail/View/Object/Data`), as the schema has no element for "
                                           + "an application there, or map it to a field in the index plan, and "
                                           + "name that field as the application (`- application: <field>` under "
                                           + "`## Fields`)");
    }

    @Test
    void aProcessesOpenAndCloseWithNoApplicationPointAtItsCommand() {
        window(0, Role.OPEN, null, "Process", "Start", Map.of("ProcessId", "12"));
        window(0, Role.CLOSE, " ", "Process", "Stop", Map.of("ProcessId", "12"));

        assertThat(FocusApplications.notes(SOURCES, events, classified).get(0))
                .contains("on Start, Stop: `EventDetail/Process/Command`, or map it");
    }

    @Test
    void nearlyAllWithNoneIsSaidAndFewerIsNot() {
        for (int i = 0; i < 9; i++) {
            window(0, Role.FOCUS, null, null, null, null);
        }
        window(0, Role.FOCUS, "editor", null, null, null);
        // Role-given (no Events XML): no event type or element to name.
        assertThat(FocusApplications.notes(SOURCES, events, classified).get(0))
                .startsWith("9 of its 10 window focus")
                .contains("place the application in the source's catalogue, or map it");

        window(0, Role.FOCUS, "editor", null, null, null);
        assertThat(FocusApplications.notes(SOURCES, events, classified)).isEmpty();
    }

    @Test
    void focusEventsWithTheirApplicationOrNoFocusEventsSayNothing() {
        window(0, Role.FOCUS, "editor", "View", "Focus-Window", Map.of("Object/Name", "Report"));
        window(0, Role.OPEN, "editor", null, null, null);
        window(1, Role.ACTION, null, null, null, null);
        window(1, Role.IDLE_START, null, null, null, null);

        assertThat(FocusApplications.notes(SOURCES, events, classified)).isEmpty();
        assertThat(FocusApplications.notes(SOURCES, List.of(), Map.of())).isEmpty();
    }

    @Test
    void aSourceNamingItsApplicationFieldSaysItIsEmpty() {
        final Source named = new Source("Endpoint", new DocRef(ElasticIndexDoc.TYPE, "e-uuid", "Endpoint"),
                "UserId", JoinKeys.Kind.TEXT, List.<Transform>of(), "Computer", "Process", null, null, null, null,
                true, List.of(new RoleRead(Role.FOCUS, null, null)), false, List.of(), List.of("jsmith"),
                PersonScope.By.LOGON, List.of(), Map.of());
        window(0, Role.FOCUS, null, null, null, null);

        assertThat(FocusApplications.notes(List.of(named), events, classified).get(0))
                .startsWith("1 of its 1 window focus, open or close event(s) have no application (its "
                            + "application field Process empty), so");
    }

    // ------------------------------------------------------------------------------------------------

    private void window(final int source,
                        final Role role,
                        final String process,
                        final String element,
                        final String typeId,
                        final Map<String, String> keys) {
        final String id = "e" + (events.size() + 1);
        events.add(new Event(events.size() * 1_000L, source, id, role, null, "ws-1", process, null, null, null,
                null, null, null));
        if (element != null) {
            classified.put(id, new Classified(element, null, typeId, role, null, process, null, null, keys,
                    Route.XML));
        }
    }

    private static Source source(final String name) {
        return new Source(name, new DocRef(ElasticIndexDoc.TYPE, name + "-uuid", name), "UserId",
                JoinKeys.Kind.TEXT, List.<Transform>of(), "Computer", null, null, null, null, null, true,
                List.of(new RoleRead(Role.ACTION, null, null)), true, List.of(), List.of("jsmith"),
                PersonScope.By.LOGON, List.of(), Map.of());
    }
}
