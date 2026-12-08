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

package stroom.ai.impl.tools.sample;

import stroom.ai.impl.tools.draft.SplitterXml;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/// Decided by the user on 2026-12-08: the key_value dry run reads what Stroom's Data Splitter reads running the
/// converter the tools write. Data Splitter trims every data element's name and value (`DS3Parser.normaliseBuffer`:
/// characters up to the space off both ends), so white space round the separator (`Logon Type   = 3`), or inside a
/// value's quotes, is not part of the key or the value it writes; the dry run read them untrimmed.
class TestSplitterDryRunKeyValueTrim {

    private static final DataSplitterSchema SCHEMA = DataSplitterSchemas.held();

    static Stream<Arguments> theDryRunReadsKeysAndValuesAsStroomDoes() {
        return Stream.of(
                Arguments.of("a single-character delimiter", kv("|", "=", null),
                        "Logon Type = 3|User Name =alice| Result= ok\n"),
                Arguments.of("a single-character delimiter, quoted values", kv(";", "=", "\""),
                        "a = 1;b=\" two words \";c =\"x\"\n"),
                Arguments.of("a tab", kv("\t", "=", null),
                        "Logon Type   = 3\tUser = alice smith \tResult=ok\n"),
                Arguments.of("white space, quoted values", kv(" ", "=", "\""),
                        "a=\" padded \" b=\"\" c=\"x y\"\n"),
                Arguments.of("a colon separator, quoted values", kv(" ", ":", "\""),
                        "action:\" Accept \" ifdir:\"inbound\" rule:\"1\"\n"),
                Arguments.of("a spaced delimiter", kv(", ", "=", null),
                        "User=alice, Logon Type   = 3, Result = ok ,\n"),
                Arguments.of("a spaced delimiter, quoted values and words",
                        kv(", ", "=", "\"").toBuilder().words(true).build(),
                        "CISE_Passed 0001 3 2 Device IP Address=10.0.0.1, Logon Type   = 3, "
                        + "msg=\"  said hi, there  \", User Name =alice\n"),
                Arguments.of("a spaced delimiter, single-quoted values",
                        kv(", ", "=", "\"").toBuilder().words(true).singleQuotes(true).build(),
                        "msg=' op=login res=success ', user=' bob smith ', Logon Type   = 3\n"),
                // White space before a single quote: the quotes are the value's (as the converter reads it).
                Arguments.of("a spaced delimiter, white space before a single quote",
                        kv(", ", "=", "\"").toBuilder().words(true).singleQuotes(true).build(),
                        "user=alice, msg = 'said hi'\n"),
                Arguments.of("a several-character delimiter", kv(" :: ", "=", null).toBuilder().words(true).build(),
                        "start words :: a = 1 ::  b =x y :: Logon Type   = 3 ::\n"),
                Arguments.of("values holding the delimiter", kv(" ", "=", null).toBuilder().spacedValues(true)
                        .build(), "zones=Zone 1, Zone 2 user= An end user  \n"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    void theDryRunReadsKeysAndValuesAsStroomDoes(final String name, final SplitterSpec spec, final String sample) {
        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(spec),
                List.of(sample)).getFirst();

        assertThat(stroom.errors()).isEmpty();
        assertThat(SplitterDryRun.dryRun(spec, sample).records()).as("the dry run's records")
                .isEqualTo(stroom.records());
    }

    // White space between the separator and an opening double quote, or round the separator after a line's first
    // key, isn't read by the converter (left as it is): both report the line unmatched.
    @ParameterizedTest
    @MethodSource("unreadSpacings")
    void neitherReadsWhatTheConverterDoesNotMatch(final String sample) {
        final SplitterSpec spec = kv(", ", "=", "\"").toBuilder().words(true).singleQuotes(true).build();

        final StroomSplitterRun.Result stroom = StroomSplitterRun.run(SCHEMA, SplitterXml.converter(spec),
                List.of(sample)).getFirst();
        final SplitterDryRun.DryRun dryRun = SplitterDryRun.dryRun(spec, sample);

        assertThat(stroom.errors()).isNotEmpty();
        assertThat(dryRun.records()).isEmpty();
        assertThat(dryRun.unmatchedLines()).isNotEmpty();
    }

    static Stream<String> unreadSpacings() {
        return Stream.of("user=alice, msg = \"said hi\"\n",
                "Device IP Address = 10.0.0.1, user=alice\n");
    }

    @Test
    void aSpacedKeyAndValueAreReadTrimmed() {
        final SplitterSpec spec = kv(", ", "=", "\"").toBuilder().words(true).build();

        assertThat(SplitterDryRun.dryRun(spec, "User=alice, Logon Type   = 3\n").records())
                .containsExactly(Map.of("User", "alice", "Logon Type", "3"));
    }

    private static SplitterSpec kv(final String delimiter, final String separator, final String quote) {
        return SplitterSpec.builder("key_value").delimiter(delimiter).pairSeparator(separator).quote(quote).build();
    }
}
