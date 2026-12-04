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

package stroom.ai.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestAiSpanEventColumnChoice {

    private static final List<String> SIX = List.of("TIME", "EVENT", "TYPE", "HOST", "ACCOUNT", "OBJECT");

    @Test
    void nothingSavedIsTheDefaultsInTheirOrder() {
        final AiSpanEventColumnChoice choice = new AiSpanEventColumnChoice(new TestAiSpanEventsGrid.FakeStore());

        assertThat(AiSpanEventColumnChoice.defaults()).isEqualTo(SIX);
        assertThat(choice.shown(with("source", "process"))).isEqualTo(SIX);
        assertThat(choice.widths()).isEmpty();
    }

    @Test
    void aSavedColumnATimelineDoesntHaveIsSkippedAndKeptForOthers() {
        final TestAiSpanEventsGrid.FakeStore store = new TestAiSpanEventsGrid.FakeStore();
        final AiSpanEventColumnChoice choice = new AiSpanEventColumnChoice(store);
        // Chosen in a timeline with a process column.
        choice.save(List.of("TIME", "process", "EVENT", "HOST"), with("process"), Map.of("process", 80));

        // Another timeline has none: skipped.
        assertThat(choice.shown(with("source"))).containsExactly("TIME", "EVENT", "HOST");
        // Its choice saved there keeps process, after the column it followed.
        choice.save(List.of("HOST", "TIME", "source", "EVENT"), with("source"), Map.of("source", 70));
        assertThat(choice.shown(with("process", "source"))).containsExactly("HOST", "TIME", "process", "source",
                "EVENT");
        assertThat(choice.widths()).containsEntry("process", 80).containsEntry("source", 70);
        // A column never seen before is hidden; a default one hidden by the user stays hidden.
        assertThat(choice.shown(with("process", "source", "role"))).doesNotContain("role", "TYPE");
    }

    @Test
    void aSavedFirstColumnATimelineDoesntHaveStaysFirst() {
        final AiSpanEventColumnChoice choice = new AiSpanEventColumnChoice(new TestAiSpanEventsGrid.FakeStore());
        choice.save(List.of("process", "TIME"), with("process"), Map.of());

        choice.save(List.of("EVENT", "TIME"), with(), Map.of());

        assertThat(choice.shown(with("process"))).containsExactly("process", "EVENT", "TIME");
    }

    @Test
    void savedColumnsNoneOfWhichATimelineHasLeaveTheDefaults() {
        final AiSpanEventColumnChoice choice = new AiSpanEventColumnChoice(new TestAiSpanEventsGrid.FakeStore());
        choice.save(List.of("process"), with("process"), Map.of());

        assertThat(choice.shown(with())).isEqualTo(SIX);
        // Not even a default one: the first it has.
        assertThat(choice.shown(List.of("other", "more"))).containsExactly("other");
        assertThat(choice.shown(List.of())).isEmpty();
    }

    @Test
    void whatCantBeReadOrStoredIsTheDefaultsSilently() {
        final TestAiSpanEventsGrid.FakeStore store = new TestAiSpanEventsGrid.FakeStore();
        final AiSpanEventColumnChoice choice = new AiSpanEventColumnChoice(store);
        for (final String value : List.of("", "v2\nS\t\tTIME", "v1", "v1\nX\t\tTIME", "v1\nS\tten\tTIME",
                "v1\nS\t\t", "v1\nW\t\tTIME", "garbage")) {
            store.values.put(AiSpanEventColumnChoice.KEY, value);
            assertThat(choice.shown(with())).as(value).isEqualTo(SIX);
        }
        final AiSpanEventColumnChoice blocked = new AiSpanEventColumnChoice(new TestAiSpanEventsGrid.BlockedStore());
        blocked.save(List.of("EVENT"), with(), Map.of());
        blocked.reset();
        assertThat(blocked.shown(with())).isEqualTo(SIX);
        assertThat(blocked.widths()).isEmpty();
    }

    @Test
    void theChoiceIsStoredALineAColumnAndReadBack() {
        final String stored = AiSpanEventColumnChoice.encode(List.of("EVENT", "TIME", "bad\tid"),
                Map.of("TIME", 200, "source", 90));

        assertThat(stored).isEqualTo("v1\nS\t\tEVENT\nS\t200\tTIME\nW\t90\tsource");
        final AiSpanEventColumnChoice.Saved saved = AiSpanEventColumnChoice.decode(stored);
        assertThat(saved.shown()).containsExactly("EVENT", "TIME");
        assertThat(saved.widths()).containsExactly(Map.entry("TIME", 200), Map.entry("source", 90));
        assertThat(AiSpanEventColumnChoice.decode(null)).isNull();
    }

    private static List<String> with(final String... others) {
        final List<String> ids = new ArrayList<>(SIX);
        ids.addAll(List.of(others));
        return ids;
    }
}
