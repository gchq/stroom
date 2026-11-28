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

package stroom.ai.shared;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/// A task's name less the count of events it ends in: its series, which the chat colours it by.
class TestMermaidGantt {

    @Test
    void aNameEndingInACountOfEventsHasItsSeriesWithoutIt() {
        assertThat(MermaidGantt.withoutCount("Network invoices.corp.example (2 events)"))
                .isEqualTo("Network invoices.corp.example")
                .isEqualTo(MermaidGantt.withoutCount("Network invoices.corp.example (4 events)"));
        assertThat(MermaidGantt.withoutCount("View CUST-00739 (1 event)")).isEqualTo("View CUST-00739");
        assertThat(MermaidGantt.countSuffixStart("View report (12 events)")).isEqualTo(11);
    }

    @Test
    void aNameNotEndingInACountOfEventsIsItsOwnSeries() {
        assertThat(MermaidGantt.withoutCount(null)).isNull();
        assertThat(MermaidGantt.withoutCount("")).isEmpty();
        assertThat(MermaidGantt.withoutCount("Word")).isEqualTo("Word");
        // Not a count: no number, no space before it, other words in it, or nothing before it.
        assertThat(MermaidGantt.withoutCount("Search ( events)")).isEqualTo("Search ( events)");
        assertThat(MermaidGantt.withoutCount("Search(2 events)")).isEqualTo("Search(2 events)");
        assertThat(MermaidGantt.withoutCount("Search (2 big events)")).isEqualTo("Search (2 big events)");
        assertThat(MermaidGantt.withoutCount("Search (x2 events)")).isEqualTo("Search (x2 events)");
        assertThat(MermaidGantt.withoutCount(" (2 events)")).isEqualTo(" (2 events)");
        assertThat(MermaidGantt.withoutCount("(2 events)")).isEqualTo("(2 events)");
        assertThat(MermaidGantt.countSuffixStart("Word")).isEqualTo(-1);
    }
}
