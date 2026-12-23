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
import stroom.mcp.impl.tools.manual.ExtractionEntry;
import stroom.mcp.impl.tools.manual.ManualOutline;
import stroom.mcp.impl.tools.manual.ManualSection;
import stroom.mcp.impl.tools.manual.SectionKind;
import stroom.task.api.TaskTerminatedException;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestSectionExtraction {

    private static final String MANUAL = """
            # Guide

            ## 1. Fields

            | Field | Meaning |
            | --- | --- |
            | action | What was done |

            ## 2. Sessions

            | Event | Description |
            | --- | --- |
            | login | A user logged on |
            | logout | A user logged off |

            Example:

                action=login user=u1
            """;

    private final ManualOutline outline = ManualOutline.of(MANUAL);

    @Test
    void eachEntryIsCheckedAsTheAgentsProposalsAreAndWhatFailsIsLeftOutAndSaid() {
        final ManualSection sessions = section("2. Sessions");
        final String text = outline.text(sessions);
        final int exampleLine = text.lines().toList().indexOf("    action=login user=u1") + 1;

        final SectionExtraction.Extracted read = SectionExtraction.read("""
                {"types": [
                  {"value": "login", "title": "Logon", "description": "A user logged on", "field": "action",
                   "labels": ["user: who logged on"], "examples": [{"line": %d}]},
                  {"value": "Log Out", "title": "Logoff", "field": "event", "examples": [{"line": 999}]},
                  {"value": "reboot", "title": "Reboot"},
                  {"value": "login", "title": "Logon again", "shared_value": true,
                   "documentation_error": "two rows for one value"}
                ]}""".formatted(exampleLine), sessions, text, Set.of("action", "user"), "the side-call model");

        assertThat(read.by()).isEqualTo("the side-call model");
        assertThat(read.entries()).hasSize(3);
        final ExtractionEntry logon = read.entries().getFirst();
        assertThat(logon.section()).isEqualTo(sessions.id());
        // A field the build recorded: its condition tests the value.
        assertThat(logon.recognisedBy()).containsExactly(Map.of("when", List.of(Map.of("field", "action", "equals",
                "login")), "names", List.of()));
        assertThat(logon.labels()).containsExactly("user: who logged on");
        assertThat(logon.examples()).singleElement().satisfies(pointer -> assertThat(pointer.line())
                .isEqualTo(exampleLine));
        // Any spelling of a value in the text is kept; a field not recorded and a pointer off the text are not.
        final ExtractionEntry logoff = read.entries().get(1);
        assertThat(logoff.value()).isEqualTo("Log Out");
        assertThat(logoff.recognisedBy()).isEmpty();
        assertThat(logoff.examples()).isEmpty();
        assertThat(read.entries().get(2).unverified()).isTrue();
        assertThat(read.leftOut()).containsExactly(
                "'Log Out' field 'event': not a field the build recorded, so left for you",
                "'Log Out' example at line 999: not on text in the section",
                "'reboot': not in the section's text");
        // The agent is given the example's text, copied from the manual.
        assertThat(SectionExtraction.said(logon, text)).containsEntry("example_texts",
                List.of("    action=login user=u1")).doesNotContainKey("section");
    }

    @Test
    void anAnswerThatCantBeReadIsAskedAgainAndThenSaidNeverKeptAsNone() {
        final Recording unreadable = new Recording("unreadable", question -> "I found two events.");
        final Optional<SectionExtraction.Extracted> got = SectionExtraction.of(unreadable, section("2. Sessions"),
                outline.text(section("2. Sessions")), "", List.of());

        assertThat(got).get().satisfies(failed -> {
            assertThat(failed.entries()).isEmpty();
            assertThat(failed.failed()).isEqualTo("the model's answer couldn't be read, twice");
        });
        assertThat(unreadable.asked).hasSize(2);
        // Not kept: asked again.
        SectionExtraction.of(unreadable, section("2. Sessions"), outline.text(section("2. Sessions")), "",
                List.of());
        assertThat(unreadable.asked).hasSize(4);
    }

    @Test
    void anAnswerIsKeptByTheModelTheSectionsHashAndWhatWasGivenAboveIt() {
        final Recording model = new Recording("kept", question -> "{\"types\": [{\"value\": \"logout\", "
                                                                  + "\"title\": \"Logoff\"}]}");
        final ManualSection sessions = section("2. Sessions");
        final String text = outline.text(sessions);

        assertThat(SectionExtraction.of(model, sessions, text, "Times are UTC.", List.of("action"))).get()
                .satisfies(got -> assertThat(got.entries()).extracting(ExtractionEntry::value)
                        .containsExactly("logout"));
        SectionExtraction.of(model, sessions, text, "Times are UTC.", List.of("action"));
        assertThat(model.asked).hasSize(1);
        assertThat(model.asked.getFirst().user()).contains("Recorded fields and conventions:\nTimes are UTC.",
                "Record fields: action", "1: ## 2. Sessions");
        assertThat(model.asked.getFirst().system()).contains("never map to any schema");
        // Other fields recorded since: asked again.
        SectionExtraction.of(model, sessions, text, "Times are UTC.", List.of("action", "user"));
        assertThat(model.asked).hasSize(2);
    }

    @Test
    void noSideCallWithoutAModelForANonEventSectionOrOneTooLong() {
        final Recording model = new Recording("none", question -> "{\"types\": []}");
        final ManualSection fields = section("1. Fields");
        assertThat(fields.kind()).isNotEqualTo(SectionKind.EVENT_REFERENCE);

        assertThat(SectionExtraction.of(ModelSideCalls.NONE, section("2. Sessions"), "x", "", List.of())).isEmpty();
        assertThat(SectionExtraction.of(null, section("2. Sessions"), "x", "", List.of())).isEmpty();
        assertThat(SectionExtraction.of(model, fields, outline.text(fields), "", List.of())).isEmpty();
        assertThat(SectionExtraction.of(model, section("2. Sessions"), "x".repeat(
                SectionExtraction.MOST_SECTION_CHARS + 1), "", List.of())).isEmpty();
        assertThat(model.asked).isEmpty();
    }

    @Test
    void aSideCallAnsweringAfterTheWaitIsSaidAsFailedAndItsLateAnswerLandsOnlyInTheCache() throws Exception {
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(1);
        final Recording slow = new Recording("slow", question -> {
            try {
                release.await();
            } catch (final InterruptedException e) {
                // Given up on: answers all the same, late.
            }
            answered.countDown();
            return "{\"types\": [{\"value\": \"login\", \"title\": \"Logon\"}]}";
        });
        final ManualSection sessions = section("2. Sessions");

        final Optional<SectionExtraction.Extracted> got = SectionExtraction.of(slow, sessions, outline.text(
                sessions), "", List.of(), java.time.Duration.ofMillis(200));

        assertThat(got).get().satisfies(failed -> assertThat(failed.failed()).startsWith("no answer within"));
        release.countDown();
        assertThat(answered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        // The extraction returns only: nothing it was given can write.
        assertThat(slow.asked).hasSize(1);
    }

    @Test
    void aStoppedRunStops() {
        final Recording stopped = new Recording("stopped", question -> {
            throw new TaskTerminatedException();
        });
        assertThatThrownBy(() -> SectionExtraction.of(stopped, section("2. Sessions"), outline.text(section(
                "2. Sessions")), "", List.of())).isInstanceOf(TaskTerminatedException.class);
    }

    private ManualSection section(final String heading) {
        return outline.sections().stream()
                .filter(section -> section.headingPath().getLast().equals(heading))
                .findFirst()
                .orElseThrow();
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
            return "test model " + name;
        }

        @Override
        public Answer ask(final Question question) {
            asked.add(question);
            return new Answer(answer.apply(question), 0, 0);
        }
    }
}
