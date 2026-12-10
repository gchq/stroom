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

package stroom.ai.impl.tools.draft;

import stroom.ai.impl.tools.sample.SplitterSpec;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TestSplitterBodies extends DraftFixtures {

    @Test
    void aSpecsRegexBodyIsReadWithItsNames() {
        final SplitterSpec spec = specOf("""
                {"kind": "syslog", "body": {"kind": "regex", "pattern": "^(\\\\S+) : TTY=(\\\\S+)$",
                 "names": ["user", "tty"]}}""");

        assertThat(SplitterBodies.of(spec)).isEqualTo(Map.of("message", List.of("user", "tty")));
    }

    @Test
    void aSpecWithNoRegexBodyHasNone() {
        // A key/value body names its parts from the text: not known from the spec.
        assertThat(SplitterBodies.of(specOf("""
                {"kind": "syslog", "body": {"kind": "key_value"}}"""))).isEmpty();
        assertThat(SplitterBodies.of(specOf("""
                {"kind": "delimited", "header": true}"""))).isEmpty();
        assertThat(SplitterBodies.of(null)).isEmpty();
    }

    @Test
    void aSavedDataSplittersGroupIsReadWithTheNamesItGives() {
        // Eval case 07 on Haiku (2026-12-06): build_data_splitter's converter for a syslog body regex.
        assertThat(SplitterBodies.of(SplitterSpec.ofConverter(resource("sudo-body-splitter.xml"))))
                .isEqualTo(Map.of("message", List.of("user", "tty", "pwd", "run_as", "command")));
    }

    @Test
    void aGroupNamingItsPartsFromTheTextOrReadingNoFieldGivesNone() {
        final String converter = """
                <dataSplitter xmlns="data-splitter:3" version="3.0">
                  <split delimiter="\\n">
                    <group>
                      <regex pattern="^(\\\\S+) (.*)$">
                        <data name="host" value="$1" />
                        <data name="message" value="$2" />
                        <group value="$2">
                          <regex pattern="(\\\\w+)=(\\\\S+)">
                            <data name="$1" value="$2" />
                          </regex>
                        </group>
                        <group value="$1">
                          <regex pattern="^(\\\\w+)\\\\.(.*)$">
                            <data name="short" value="$1" />
                          </regex>
                        </group>
                      </regex>
                    </group>
                  </split>
                </dataSplitter>""";

        // Pairs named by the text aren't listed; host's group names its part.
        assertThat(SplitterBodies.ofConverter(converter)).isEqualTo(Map.of("host", List.of("short")));
    }

    @Test
    void aDataSplitterThatDoesNotParseHasNone() {
        assertThat(SplitterBodies.ofConverter("<dataSplitter><group value=\"$1\">")).isEmpty();
        assertThat(SplitterBodies.ofConverter("")).isEmpty();
    }
}
