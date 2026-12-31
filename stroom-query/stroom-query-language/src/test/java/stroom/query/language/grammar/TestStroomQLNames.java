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

package stroom.query.language.grammar;

import stroom.query.api.StroomQLNames;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Token;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// The names that [StroomQLNames] writes, which the grammar of StroomQL must read back as the same name.
class TestStroomQLNames {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "EventTime      | EventTime",
            "_private1      | _private1",
            "Event Time     | ${Event Time}",
            "my.name        | ${my.name}",
            "annotation:Id  | ${annotation:Id}",
            "Group          | ${Group}",
            "STARTS         | ${STARTS}",
            "contains_cs    | ${contains_cs}",
            "1st            | ${1st}",
            "P1D            | ${P1D}",
            "p1d            | ${p1d}",
            "P1_000D        | ${P1_000D}",
            "PT1H           | ${PT1H}",
            "P1_D           | P1_D",
            "P              | P",
            "Starts1        | Starts1"})
    void format(final String name, final String expected) {
        assertThat(StroomQLNames.format(name)).isEqualTo(expected);
    }

    @Test
    void formatOfNoName() {
        assertThatThrownBy(() -> StroomQLNames.format(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "a}b", "a\nb", "a\rb"})
    void aNameThatCanNotBeWrittenIsRefused(final String name) {
        assertThat(StroomQLNames.canFormat(name)).isFalse();
        assertThatThrownBy(() -> StroomQLNames.format(name))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("can't be written in a query");
    }

    @Test
    void keywordsAreThoseOfTheGrammar() {
        // A token whose symbolic name, in lower case, lexes as that token alone is a keyword.
        final Set<String> keywords = new TreeSet<>();
        for (int type = 1; type <= StroomQLLexer.VOCABULARY.getMaxTokenType(); type++) {
            final String symbolic = StroomQLLexer.VOCABULARY.getSymbolicName(type);
            // NAME reads the word name, as it reads any other word.
            if (symbolic == null || type == StroomQLLexer.NAME) {
                continue;
            }
            final String word = symbolic.toLowerCase(Locale.ROOT);
            final List<? extends Token> tokens = new StroomQLLexer(CharStreams.fromString(word)).getAllTokens();
            if (tokens.size() == 1 && tokens.getFirst().getType() == type) {
                keywords.add(word);
            }
        }
        assertThat(new TreeSet<>(StroomQLNames.KEYWORDS)).isEqualTo(keywords);
    }
}
