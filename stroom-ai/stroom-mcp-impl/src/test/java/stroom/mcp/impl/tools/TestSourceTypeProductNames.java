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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.ModelSideCalls;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class TestSourceTypeProductNames {

    @Test
    void eachSourceTypeTheAgentNamedNoneForIsNamedByTheSideCall() {
        // Seen in chat 246 (2026-12-20): no name offered for ExchangeOnline and MicrosoftTeams, the user typed them.
        final Recording sideCalls = new Recording("names-1", question -> "Here: {\"ExchangeOnline\": "
                + "\"Exchange Online\", \"MicrosoftTeams\": \"Microsoft Teams\"}");

        assertThat(SourceTypeProductNames.missing(sideCalls, "build-1", Set.of("MicrosoftTeams", "ExchangeOnline"),
                Map.of())).isEqualTo(Map.of("ExchangeOnline", "Exchange Online", "MicrosoftTeams", "Microsoft Teams"));
        assertThat(sideCalls.asked).singleElement().satisfies(question -> {
            assertThat(question.system()).isEqualTo(SourceTypeProductNames.SYSTEM);
            assertThat(question.user()).isEqualTo("Source types: ExchangeOnline, MicrosoftTeams");
        });
    }

    @Test
    void theAgentsOwnNamesAreKeptAndNotAskedAgain() {
        final Recording sideCalls = new Recording("names-2", question -> "{\"MicrosoftTeams\": \"Teams\"}");

        assertThat(SourceTypeProductNames.missing(sideCalls, "build-2", Set.of("ExchangeOnline", "MicrosoftTeams"),
                Map.of("ExchangeOnline", "Exchange Online"))).isEqualTo(Map.of("MicrosoftTeams", "Teams"));
        assertThat(sideCalls.asked).singleElement().extracting(ModelSideCalls.Question::user)
                .isEqualTo("Source types: MicrosoftTeams");

        final Recording none = new Recording("names-3", question -> "{}");
        assertThat(SourceTypeProductNames.missing(none, "build-3", Set.of("ExchangeOnline"),
                Map.of("ExchangeOnline", "Exchange Online"))).isEmpty();
        assertThat(none.asked).isEmpty();
    }

    @Test
    void noSideCallsOrNoSourceTypesAskNothing() {
        assertThat(SourceTypeProductNames.missing(ModelSideCalls.NONE, "build-4", Set.of("A"), Map.of())).isEmpty();
        assertThat(SourceTypeProductNames.missing(null, "build-4", Set.of("A"), Map.of())).isEmpty();
        assertThat(SourceTypeProductNames.missing(new Recording("names-4", question -> "{}"), "build-4", null,
                Map.of())).isEmpty();
    }

    @Test
    void anAnswerNotAProductNameIsDropped() {
        final Set<String> types = Set.of("A", "B", "C", "D", "E");
        assertThat(SourceTypeProductNames.read("{\"A\": \" Product A \", \"B\": \"\", \"C\": \"" + "x".repeat(61)
                + "\", \"D\": \"two\\nlines\", \"E\": 5, \"Z\": \"not asked\"}", types))
                .isEqualTo(Map.of("A", "Product A"));
        assertThat(SourceTypeProductNames.read("no JSON", types)).isEmpty();
        assertThat(SourceTypeProductNames.read("{broken", types)).isEmpty();
        assertThat(SourceTypeProductNames.read(null, types)).isEmpty();
    }

    private static final class Recording implements ModelSideCalls {

        private final String name;
        private final Function<Question, String> answer;
        private final List<Question> asked = new ArrayList<>();

        private Recording(final String name, final Function<Question, String> answer) {
            this.name = name;
            this.answer = answer;
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String via() {
            return name;
        }

        @Override
        public Answer ask(final Question question) {
            asked.add(question);
            return new Answer(answer.apply(question), 0, 0);
        }
    }
}
