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

package stroom.ai.impl.tools;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestFormPlaceholders {

    @Test
    void anExampleComesFirstThenWhatTheBoxIsForInBrackets() {
        // Decided by the user 2026-12-18: no "e.g.", the example first, the purpose in brackets after it.
        assertThat(FormPlaceholders.of("Office 365 Management Activity API v1.0",
                "written where the Version header is missing"))
                .isEqualTo("Office 365 Management Activity API v1.0 (written where the Version header is missing)");
        assertThat(FormPlaceholders.of("Messaging", "The source type group's name"))
                .isEqualTo("Messaging (the source type group's name)");
        // A name or code keeps its case.
        assertThat(FormPlaceholders.of("web01", "EventSource's host name"))
                .isEqualTo("web01 (EventSource's host name)");
    }

    @Test
    void withNoExampleThePurposeAloneInSentenceCase() {
        assertThat(FormPlaceholders.of(null, "your answer")).isEqualTo("Your answer");
        assertThat(FormPlaceholders.of("  ", "your answer")).isEqualTo("Your answer");
        assertThat(FormPlaceholders.of("x", "")).isEqualTo("x");
    }

    @Test
    void aLongExampleIsCutAndOnOneLine() {
        assertThat(FormPlaceholders.of("a\nb " + "c".repeat(60), "the value"))
                .startsWith("a b ccc").endsWith("... (the value)").doesNotContain("\n");
    }

    @Test
    void aTypedBoxsTitleGivesItsPurposeAndABlankPlaceholderIsNotPut() {
        assertThat(FormPlaceholders.purposeOf("Type another generator")).isEqualTo("another generator");
        assertThat(FormPlaceholders.purposeOf("The folder")).isEqualTo("the folder");
        final Map<String, Object> field = new LinkedHashMap<>();
        FormPlaceholders.put(field, " ");
        assertThat(field).isEmpty();
        FormPlaceholders.put(field, "Your answer");
        assertThat(field).containsEntry(FormPlaceholders.KEY, "Your answer");
    }
}
