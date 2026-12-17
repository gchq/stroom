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
                .containsEntry("x-stroom-placeholder", "Your own interval");
    }
}
