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

package stroom.ai.impl.tools.sequence;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestSequenceWindow {

    @Test
    @SuppressWarnings("unchecked")
    void theIntervalsBoxHasAPlaceholderForTheUsersOwn() {
        // Decided by the user 2026-12-18: a placeholder on every text box.
        final Map<String, Duration> options = new LinkedHashMap<>();
        options.put("5 minutes", Duration.ofMinutes(5));
        options.put(SequenceQueryTool.ANOTHER_INTERVAL, null);

        final Map<String, Object> form = SequenceWindow.maxspanForm(options);

        final Map<String, Object> field = (Map<String, Object>) ((Map<String, Object>) form.get("properties"))
                .get(SequenceQueryTool.MAXSPAN_FORM);
        assertThat(field).containsEntry("default", "5 minutes")
                .doesNotContainKey("examples")
                .doesNotContainKey("x-stroom-placeholder");
        // The user's own interval reached by the last option, which shows its box (decided by the user 2026-12-18:
        // never a box standing alone under the options).
        assertThat((List<Map<String, Object>>) field.get("oneOf")).extracting(option -> option.get("const"))
                .containsExactly("5 minutes", SequenceQueryTool.ANOTHER_INTERVAL);
        final Map<String, Object> typed = (Map<String, Object>) ((Map<String, Object>) form.get("properties"))
                .get(SequenceQueryTool.MAXSPAN_FORM + "_typed");
        assertThat(typed).containsEntry("x-stroom-placeholder", "10m (another interval)")
                .containsEntry("x-stroom-typed-for", Map.of("field", SequenceQueryTool.MAXSPAN_FORM, "options",
                        List.of(SequenceQueryTool.ANOTHER_INTERVAL)));
        assertThat(SequenceQueryTool.ANOTHER_INTERVAL).isEqualTo("Another interval");
    }

    @Test
    void theIntervalTypedIsReadOnlyWhenAnotherIntervalIsChosen() {
        final Map<String, Duration> options = new LinkedHashMap<>();
        options.put("5 minutes", Duration.ofMinutes(5));
        options.put(SequenceQueryTool.ANOTHER_INTERVAL, null);

        assertThat(SequenceWindow.chosenMaxspan(Map.of(SequenceQueryTool.MAXSPAN_FORM,
                SequenceQueryTool.ANOTHER_INTERVAL, SequenceQueryTool.MAXSPAN_FORM + "_typed", " 10m "), options))
                .isEqualTo(Duration.ofMinutes(10));
        assertThat(SequenceWindow.chosenMaxspan(Map.of(SequenceQueryTool.MAXSPAN_FORM, "5 minutes",
                SequenceQueryTool.MAXSPAN_FORM + "_typed", "10m"), options)).isEqualTo(Duration.ofMinutes(5));
        // A client sending the user's own words as the choice itself.
        assertThat(SequenceWindow.chosenMaxspan(Map.of(SequenceQueryTool.MAXSPAN_FORM, "2h"), options))
                .isEqualTo(Duration.ofHours(2));
    }
}
