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

package stroom.query.language.functions.ref;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestCompileHints {

    @Test
    void noHintIsGivenAtFirst() {
        final CompileHints hints = new CompileHints();
        assertThat(hints.isEmpty()).isTrue();
        assertThat(hints.list()).isEmpty();
    }

    @Test
    void hintsAreKeptInTheOrderThatTheyAreGiven() {
        final CompileHints hints = new CompileHints();
        hints.add("b");
        hints.add("a");
        hints.add("c");
        assertThat(hints.isEmpty()).isFalse();
        assertThat(hints.list()).containsExactly("b", "a", "c");
        assertThat(hints).hasToString("[b, a, c]");
    }

    // An expression can be compiled more than once for one search.
    @Test
    void hintThatIsGivenTwiceIsKeptOnce() {
        final CompileHints hints = new CompileHints();
        hints.add("a");
        hints.add("b");
        hints.add("a");
        assertThat(hints.list()).containsExactly("a", "b");
    }

    @Test
    void listIsACopy() {
        final CompileHints hints = new CompileHints();
        hints.add("a");
        final List<String> list = hints.list();
        hints.add("b");
        assertThat(list).containsExactly("a");
        assertThatThrownBy(() -> list.add("c")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void nullIsNotAHint() {
        final CompileHints hints = new CompileHints();
        assertThatThrownBy(() -> hints.add(null)).isInstanceOf(NullPointerException.class);
        assertThat(hints.isEmpty()).isTrue();
    }

    @Test
    void hintsAreGivenByManyThreadsAtOnce() {
        final CompileHints hints = new CompileHints();
        final List<CompletableFuture<Void>> futures = IntStream.range(0, 8)
                .mapToObj(thread -> CompletableFuture.runAsync(() ->
                        IntStream.range(0, 1_000).forEach(i -> hints.add("hint " + i))))
                .toList();
        futures.forEach(CompletableFuture::join);
        assertThat(hints.list()).hasSize(1_000).doesNotHaveDuplicates();
    }
}
