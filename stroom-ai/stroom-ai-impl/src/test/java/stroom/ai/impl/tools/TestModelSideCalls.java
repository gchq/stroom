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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// A side call's answer read by the caller ([ModelSideCalls#askReadable]): one that can't be read is asked once
/// more, then is a [ModelSideCalls.SideCallException] rather than an empty answer.
class TestModelSideCalls {

    private static final ModelSideCalls.Question QUESTION = new ModelSideCalls.Question("s", "u", 100);

    @Test
    void aReadableAnswerIsReadOnce() {
        final Answering model = new Answering("{\"a\": 1}");

        assertThat(model.askReadable(QUESTION, TestModelSideCalls::read)).isEqualTo("1");
        assertThat(model.asked()).isEqualTo(1);
    }

    @Test
    void anUnreadableAnswerIsAskedOnceMore() {
        final Answering model = new Answering("Here are the placements.", "{\"a\": 2}");

        assertThat(model.askReadable(QUESTION, TestModelSideCalls::read)).isEqualTo("2");
        assertThat(model.asked()).isEqualTo(2);
    }

    @Test
    void aReaderThatThrowsIsTakenAsUnreadable() {
        final Answering model = new Answering("{broken", "{\"a\": 3}");

        final Function<String, String> throwing = text -> {
            if (text.startsWith("{broken")) {
                throw new IllegalArgumentException("bad JSON");
            }
            return read(text);
        };

        assertThat(model.askReadable(QUESTION, throwing)).isEqualTo("3");
    }

    @Test
    void anAnswerUnreadableTwiceIsASideCallException() {
        final Answering model = new Answering("prose", "more prose");

        assertThatThrownBy(() -> model.askReadable(QUESTION, TestModelSideCalls::read))
                .isInstanceOf(ModelSideCalls.SideCallException.class)
                .hasMessage("the model's answer couldn't be read, twice");
        assertThat(model.asked()).isEqualTo(2);
    }

    @Test
    void aFailedCallIsNotAskedAgainByTheReader() {
        final ModelSideCalls failing = new Answering() {
            @Override
            public Answer ask(final Question question) {
                super.ask(question);
                throw new SideCallException("rate limited");
            }
        };

        assertThatThrownBy(() -> failing.askReadable(QUESTION, TestModelSideCalls::read))
                .isInstanceOf(ModelSideCalls.SideCallException.class)
                .hasMessage("rate limited");
        assertThat(((Answering) failing).asked()).isEqualTo(1);
    }

    // The value of "a" in a {"a": n} answer; null for anything else.
    private static String read(final String text) {
        return text.matches("\\{\"a\": \\d+}")
                ? text.replaceAll("\\D", "")
                : null;
    }


    // --------------------------------------------------------------------------------


    // A model answering with the texts given, in turn.
    private static class Answering implements ModelSideCalls {

        private final Deque<String> answers;
        private final AtomicInteger asked = new AtomicInteger();

        private Answering(final String... answers) {
            this.answers = new ArrayDeque<>(List.of(answers));
        }

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String via() {
            return "the test model";
        }

        @Override
        public Answer ask(final Question question) {
            asked.incrementAndGet();
            return new Answer(answers.isEmpty()
                    ? ""
                    : answers.pop(), 0, 0);
        }

        int asked() {
            return asked.get();
        }
    }
}
