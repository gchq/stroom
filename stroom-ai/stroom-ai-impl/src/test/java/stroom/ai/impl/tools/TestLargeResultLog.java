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

import stroom.util.json.JsonUtil;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestLargeResultLog {

    @Test
    void aResultWithinTheLimitIsNotLogged() {
        final String text = "x".repeat(LargeResultLog.LOGGED_PAST_CHARS);

        assertThat(LargeResultLog.describe("read_document", ToolCaller.Kind.EXTERNAL_CLIENT, text, 0)).isEmpty();
        assertThat(LargeResultLog.describe("read_document", ToolCaller.Kind.EXTERNAL_CLIENT, null, 0)).isEmpty();
    }

    @Test
    void aLargeResultGivenWholeIsLoggedWithItsTenLargestPartsLargestFirst() {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "needs_showing");
        for (int i = 1; i <= 11; i++) {
            result.put("part" + i, "y".repeat(i * 1_000));
        }
        result.put("next", Map.of("arguments", "z".repeat(150_000)));
        final String text = JsonUtil.writeValueAsString(result, false);

        final String said = LargeResultLog.describe("build_translation_xslt", ToolCaller.Kind.EXTERNAL_CLIENT, text,
                text.length()).orElseThrow();

        assertThat(said).startsWith("Large tool result: build_translation_xslt for EXTERNAL_CLIENT, " + text.length()
                                    + " characters (and " + text.length() + " of structured content), not "
                                    + "outlined or saved; largest parts: next=150016, part11=11002, part10=10002, ")
                .endsWith(", part3=3002")
                .doesNotContain("part2=", "status=");
    }

    @Test
    void aLargeResultSavesItsOutlineOrThatItWasGivenWholeThoughSaved() {
        final Map<String, Object> outlined = new LinkedHashMap<>();
        outlined.put(LargeResults.WHOLE_RESULT, Map.of("saved", "/outputs/write_documentation/acme.json",
                "outlined", List.of("sections"), "cut", List.of("fields")));
        outlined.put("sections", "s".repeat(LargeResultLog.LOGGED_PAST_CHARS));
        assertThat(LargeResultLog.describe("write_documentation", null, JsonUtil.writeValueAsString(outlined,
                false), 0).orElseThrow())
                .contains("write_documentation for an unknown caller, ")
                .contains("characters, outlined (sections, fields), saved whole to "
                          + "/outputs/write_documentation/acme.json; largest parts: sections=100002, whole_result=");

        final Map<String, Object> whole = new LinkedHashMap<>();
        whole.put(LargeResults.WHOLE_RESULT, Map.of("saved", "/outputs/build_translation_xslt/acme-v1.json"));
        whole.put("problems", List.of("p".repeat(LargeResultLog.LOGGED_PAST_CHARS)));
        assertThat(LargeResultLog.describe("build_translation_xslt", ToolCaller.Kind.EXTERNAL_CLIENT,
                JsonUtil.writeValueAsString(whole, false), 0).orElseThrow())
                .contains("saved to /outputs/build_translation_xslt/acme-v1.json but given whole (nothing could be "
                          + "shortened); largest parts: problems=100004, whole_result=");
    }

    @Test
    void aLargeResultThatIsNoJsonObjectIsLoggedByItsSizeAlone() {
        final String text = "# Acme\n" + "line\n".repeat(30_000);

        assertThat(LargeResultLog.describe("read_document", ToolCaller.Kind.STROOM_AI_CHAT, text, 0).orElseThrow())
                .isEqualTo("Large tool result: read_document for STROOM_AI_CHAT, " + text.length() + " characters, "
                           + "not outlined or saved; not a JSON object");
    }

    @Test
    void thePartsAreGivenLargestFirstInTheResultsOrderWhereAlike() {
        final Map<String, Object> result = new LinkedHashMap<>();
        result.put("a", "xx");
        result.put("b", "xxxx");
        result.put("c", "yy");

        assertThat(LargeResultLog.largestParts(result, 2)).containsExactly(new LargeResultLog.Part("b", 6),
                new LargeResultLog.Part("a", 4));
        assertThat(LargeResultLog.largestParts(Map.of(), 10)).isEmpty();
    }
}
