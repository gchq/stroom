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

import static org.assertj.core.api.Assertions.assertThat;

/// A side call's answer whose JSON was given escaped is read as the JSON it holds; any other answer as it is.
class TestSideCallAnswers {

    @Test
    void jsonGivenAsAJsonStringsContentHasItsEscapesUndone() {
        assertThat(SideCallAnswers.json("{\\\"answers\\\": [[\\\"r1\\\", \\\"a \\\\\\\"quoted\\\\\\\" word\\\"]]}"))
                .isEqualTo("{\"answers\": [[\"r1\", \"a \\\"quoted\\\" word\"]]}");
        assertThat(SideCallAnswers.json("[\\\"a\\\",\\n \\\"b\\u00e9\\\"]")).isEqualTo("[\"a\",\n \"bé\"]");
        // Past brackets and white space opening it, and with words or a fence around it.
        assertThat(SideCallAnswers.json("```json\n[[ {\\\"id\\\": 1}]]\n```"))
                .isEqualTo("```json\n[[ {\"id\": 1}]]\n```");
    }

    @Test
    void aWholeAnswerThatIsAJsonStringHoldingJsonIsReadAsWhatItHolds() {
        assertThat(SideCallAnswers.json("\"{\\\"a\\\": [1, 2]}\"")).isEqualTo("{\"a\": [1, 2]}");
        // Escaped twice: undone twice.
        assertThat(SideCallAnswers.json("\"{\\\\\\\"a\\\\\\\": 1}\"")).isEqualTo("{\"a\": 1}");
        assertThat(SideCallAnswers.json("{\\\\\\\"a\\\\\\\": 1}")).isEqualTo("{\"a\": 1}");
        // A JSON string holding no object or array isn't JSON to read.
        assertThat(SideCallAnswers.json("\"just words\"")).isEqualTo("\"just words\"");
    }

    @Test
    void anEscapedAnswerCutOffByItsTokensIsStillUnescapedAsFarAsItGoes() {
        assertThat(SideCallAnswers.json("{\\\"answers\\\": [[\\\"r1\\\", \\\"Arr"))
                .isEqualTo("{\"answers\": [[\"r1\", \"Arr");
    }

    @Test
    void jsonAndOtherTextAreGivenAsTheyAre() {
        // Escapes inside a JSON string are its own, kept.
        final String json = "{\"a\": \"say \\\"hi\\\"\\n\", \"b\": [\"\\\\x\"]}";
        assertThat(SideCallAnswers.json(json)).isEqualTo(json);
        assertThat(SideCallAnswers.json("  [[\"r1\", \"\"]]  ")).isEqualTo("[[\"r1\", \"\"]]");
        assertThat(SideCallAnswers.json("no JSON here \\\" at all")).isEqualTo("no JSON here \\\" at all");
        assertThat(SideCallAnswers.json("{broken")).isEqualTo("{broken");
        assertThat(SideCallAnswers.json(null)).isEmpty();
        assertThat(SideCallAnswers.json("")).isEmpty();
    }
}
