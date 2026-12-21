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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestHas {

    // Every word of the pattern must be a whole word of the text, in any order, and words in double quotes are a
    // phrase, in order, one after another.
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
            "the quick fox|fox|true",
            "Failed login|LOGIN failed|true",
            "login|log|false",
            "a failed login|\"failed login\"|true",
            "login failed|\"failed login\"|false",
            "failed to login|\"failed login\"|false",
            "error: failed login for bob|bob \"failed login\"|true",
            "user=bob;host=a1|host a1|true",
            "Crème brûlée|BRÛLÉE|true",
            "İstanbul|istanbul|true",
            "İstanbul|stanbul|false",
            "``|a|false",
            "a b|\"\" b|true"})
    void hasIgnoresCase(final String text, final String pattern, final boolean expected) {
        assertThat(new Has(Has.NAME).createTest(pattern, true).test(text)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Failed login|failed|false",
            "Failed login|Failed|true",
            "Crème|CRÈME|false"})
    void hasCsMatchesCase(final String text, final String pattern, final boolean expected) {
        assertThat(new Has(Has.CS).createTest(pattern, false).test(text)).isEqualTo(expected);
    }

    // A letter and its accent are one, however they are written, and an accent is part of its word.
    @Test
    void accentsAreTheirLetters() {
        final String decomposed = "crème";
        assertThat(HasPattern.words(decomposed, false)).containsExactly("crème");
        assertThat(new Has(Has.NAME).createTest(decomposed, true).test("Crème brûlée")).isTrue();
        assertThat(new Has(Has.NAME).createTest("cre me", true).test(decomposed)).isFalse();
    }

    // Vowel signs and viramas are marks, which are part of their word.
    @Test
    void marksOfOtherScriptsArePartOfTheirWord() {
        assertThat(HasPattern.words("नमस्ते दुनिया", false)).containsExactly("नमस्ते", "दुनिया");
    }

    @Test
    void wordsAreRunsOfLettersAndDigits() {
        assertThat(HasPattern.words("user=bob; id 42, x_y", false))
                .containsExactly("user", "bob", "id", "42", "x", "y");
        assertThat(HasPattern.words("", false)).isEmpty();
        assertThat(HasPattern.words("İI", true)).isEqualTo(List.of("ii"));
    }

    @Test
    void patternWithNoWordIsRefused() {
        assertThatThrownBy(() -> new Has(Has.NAME).createTest("!!", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has no word");
        assertThatThrownBy(() -> new Has(Has.NAME).createTest("\"\"", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("has no word");
    }

    @Test
    void quoteWithNoOtherIsRefused() {
        assertThatThrownBy(() -> new Has(Has.NAME).createTest("\"failed login", true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no other to end its phrase");
    }
}
