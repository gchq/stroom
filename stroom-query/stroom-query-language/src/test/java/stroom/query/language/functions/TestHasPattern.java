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

import stroom.query.language.functions.HasPattern.Part;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestHasPattern {

    // An index splits each part with its field's analyser, so the parts keep their text as it was written.
    @Test
    void partsAreTheTextBetweenPhrasesAndThePhrases() {
        assertThat(HasPattern.of("error \"failed login\" for bob").getParts()).containsExactly(
                new Part("error ", false),
                new Part("failed login", true),
                new Part(" for bob", false));
    }

    @Test
    void blankPartsAreLeftOut() {
        assertThat(HasPattern.of("\"\" b \" \"").getParts()).containsExactly(new Part(" b ", false));
    }

    @Test
    void testIgnoresCaseOrNot() {
        final HasPattern pattern = HasPattern.of("Failed \"user Login\"");
        assertThat(pattern.test(true).test("FAILED user login")).isTrue();
        assertThat(pattern.test(false).test("FAILED user login")).isFalse();
        assertThat(pattern.test(false).test("Failed: user Login")).isTrue();
    }

    @Test
    void patternWithNoWordOrAnUnclosedQuoteIsRefused() {
        assertThatThrownBy(() -> HasPattern.of(" - "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has no word");
        assertThatThrownBy(() -> HasPattern.of("a \"b"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no other to end its phrase");
    }
}
