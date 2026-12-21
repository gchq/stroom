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
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSourceTypeProductNames {

    @Test
    void eachSourceTypeTheAgentNamedNoneForIsNamedByTheSideCall() {
        // Otherwise no name is offered for ExchangeOnline and MicrosoftTeams, and the user must type them.
        final Recording sideCalls = new Recording("names-1", question -> "Here: {\"names\": ["
                + "{\"source_type\": \"ExchangeOnline\", \"name\": \"Exchange Online\"}, {\"source_type\": "
                + "\"MicrosoftTeams\", \"name\": \"Microsoft Teams\"}]}");

        assertThat(SourceTypeProductNames.missing(sideCalls, "build-1", Set.of("MicrosoftTeams", "ExchangeOnline"),
                Map.of())).isEqualTo(Map.of("ExchangeOnline", "Exchange Online", "MicrosoftTeams", "Microsoft Teams"));
        assertThat(sideCalls.asked).singleElement().satisfies(question -> {
            assertThat(question.system()).isEqualTo(SourceTypeProductNames.SYSTEM);
            assertThat(question.user()).isEqualTo("Source types: ExchangeOnline, MicrosoftTeams");
            assertThat(question.schema()).isEqualTo(SourceTypeProductNames.SCHEMA);
        });
        TestSideCallJson.assertStrict(SourceTypeProductNames.SCHEMA);
    }

    @Test
    void theAgentsOwnNamesAreKeptAndNotAskedAgain() {
        final Recording sideCalls = new Recording("names-2", question -> "{\"names\": [{\"source_type\": "
                + "\"MicrosoftTeams\", \"name\": \"Teams\"}]}");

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
        assertThat(SourceTypeProductNames.read("{\"names\": [" + row("A", "\" Product A \"") + ", " + row("B", "\"\"")
                + ", " + row("C", "\"" + "x".repeat(61) + "\"") + ", " + row("D", "\"two\\nlines\"") + ", "
                + row("E", "null") + ", " + row("Z", "\"not asked\"") + "]}", types))
                .isEqualTo(Map.of("A", "Product A"));
        assertThat(SourceTypeProductNames.read("{}", types)).isEmpty();
    }

    @Test
    void anUnreadableAnswerIsNoneAskedAgainAndNeverKeptAsNamingNone() {
        // Kept as naming none, the source types would never be named in the build.
        final Set<String> types = Set.of("A");
        assertThat(SourceTypeProductNames.read("no JSON", types)).isNull();
        assertThat(SourceTypeProductNames.read("{broken", types)).isNull();
        assertThat(SourceTypeProductNames.read("{\"A\": \"Product A\"}", types)).as("not its list").isNull();
        assertThat(SourceTypeProductNames.read(null, types)).isNull();

        final Recording sideCalls = new Recording("names-unreadable", question -> "I don't know these.");
        assertThat(SourceTypeProductNames.missing(sideCalls, "build-unreadable", Set.of("A"), Map.of())).isEmpty();
        assertThat(SourceTypeProductNames.missing(sideCalls, "build-unreadable", Set.of("A"), Map.of())).isEmpty();
        assertThat(sideCalls.asked).as("asked twice each time").hasSize(4);
    }

    @Test
    void namesThatCouldntBeHadAreSaidInTheRunAndNotKept() {
        final Recording down = new Recording("names-down", question -> {
            throw new ModelSideCalls.SideCallException("the model is down");
        });
        final SideCallRun run = new SideCallRun();

        assertThat(SourceTypeProductNames.missing(down, "build-down", Set.of("B", "A"), Map.of(), run)).isEmpty();
        assertThat(run.said()).containsExactly("The product names of A, B couldn't be had (the model is down): none is "
                                               + "suggested in the System/Name form; the next draft asks again.");

        final Recording unreadable = new Recording("names-down", question -> "I don't know these.");
        final SideCallRun again = new SideCallRun();
        assertThat(SourceTypeProductNames.missing(unreadable, "build-down", Set.of("A"), Map.of(), again)).isEmpty();
        assertThat(again.said()).containsExactly("The product names of A couldn't be had (the model's answer "
                                                 + "couldn't be read, twice): none is suggested in the System/Name "
                                                 + "form; the next draft asks again.");
    }

    @Test
    void aStoppedRunStops() {
        final Recording stopped = new Recording("names-stopped", question -> {
            throw new TaskTerminatedException();
        });
        assertThatThrownBy(() -> SourceTypeProductNames.missing(stopped, "build-stopped", Set.of("A"), Map.of()))
                .isInstanceOf(TaskTerminatedException.class);
    }

    private static String row(final String type, final String name) {
        return "{\"source_type\": \"" + type + "\", \"name\": " + name + "}";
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
