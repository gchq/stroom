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

package stroom.query.language.functions;

import stroom.query.api.DateTimeSettings;
import stroom.query.language.functions.ref.CompileHints;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TestExpressionContext {

    @Test
    void everyContextHasHints() {
        assertThat(new ExpressionContext().getHints().isEmpty()).isTrue();
        assertThat(new ExpressionContext(100, DateTimeSettings.builder().build(), null, null).getHints().isEmpty())
                .isTrue();
        assertThat(ExpressionContext.builder().build().getHints().isEmpty()).isTrue();
        assertThat(ExpressionContext.builder().hints(null).build().getHints().isEmpty()).isTrue();
    }

    // A query is compiled with copies of its context, as one with its window, and a hint of any is a hint of the
    // query.
    @Test
    void copyOfAContextSharesItsHints() {
        final ExpressionContext context = ExpressionContext.builder().build();
        final ExpressionContext copy = context.copy().maxStringLength(5).build();
        copy.getHints().add("hint");
        assertThat(copy.getHints()).isSameAs(context.getHints());
        assertThat(context.getHints().list()).containsExactly("hint");
    }

    @Test
    void contextIsGivenWhatItsHintsGoTo() {
        final CompileHints hints = new CompileHints();
        final ExpressionContext base = new ExpressionContext();
        final ExpressionContext context = base.copy().hints(hints).build();
        context.getHints().add("hint");
        assertThat(context.getHints()).isSameAs(hints);
        assertThat(hints.list()).containsExactly("hint");
        // But for its hints it is the context that it is a copy of.
        assertThat(base.getHints().isEmpty()).isTrue();
        assertThat(context).isEqualTo(base);
        assertThat(context.getMaxStringLength()).isEqualTo(base.getMaxStringLength());
    }

    @Test
    void contextsOfTwoQueriesDoNotShareHints() {
        final ExpressionContext one = ExpressionContext.builder().build();
        final ExpressionContext two = ExpressionContext.builder().build();
        one.getHints().add("hint");
        assertThat(two.getHints().isEmpty()).isTrue();
    }

    // Hints are what was found, and not part of what a context is.
    @Test
    void hintsAreNotPartOfWhatMakesTwoContextsEqual() {
        final ExpressionContext one = ExpressionContext.builder().build();
        final ExpressionContext two = ExpressionContext.builder().build();
        one.getHints().add("hint");
        assertThat(one).isEqualTo(two).hasSameHashCodeAs(two);
        assertThat(one.toString()).doesNotContain("hint");
    }
}
