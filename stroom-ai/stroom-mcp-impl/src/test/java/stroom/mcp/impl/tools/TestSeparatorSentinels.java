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

package stroom.mcp.impl.tools;

import stroom.ai.impl.tools.sample.StroomInput;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/// One sentinel per build for each field separator: read with the build's, the first chosen recorded.
class TestSeparatorSentinels {

    private static final String BUILD = "acme-v1";
    // Fields NUL-delimited, values holding spaces.
    private static final String NUL_FIELDS = String.join("\n",
            "2026-11-30 10:00:01\u0000alice smith\u0000LOGIN\u0000Head office, floor 2",
            "2026-11-30 10:05:12\u0000bob jones\u0000PAY RUN\u0000Batch #42 (approved)",
            "2026-11-30 10:07:40\u0000carol white\u0000LOGOUT\u0000Head office, floor 2") + "\n";

    private final BuildWorld world = new BuildWorld();

    @Test
    void theFirstChoiceIsMadeAcrossEveryTextGivenAndRecordedUnderEachFeed() {
        // The second text's values hold ␀: chosen across both, ␁, which the first is then read with too.
        final String holding = NUL_FIELDS.replace("floor 2", "floor ␀ 2");

        final String first = SeparatorSentinels.recording(world::records, BUILD, List.of("ACME-A", "ACME-B"),
                List.of(NUL_FIELDS, holding), () -> StroomInput.asParsed(NUL_FIELDS));

        assertThat(first).contains("10:00:01␁alice smith");
        assertThat(String.valueOf(world.records().load(BUILD).get(BuildRecords.SEPARATOR_SENTINELS)))
                .contains("ACME-A", "ACME-B");
        assertThat(SeparatorSentinels.reading(world::records, BUILD, () -> StroomInput.asParsed(NUL_FIELDS)))
                .contains("10:00:01␁alice smith");
    }

    @Test
    void sampleTextOfNoFeedIsRecordedAsSampleText() {
        SeparatorSentinels.recording(world::records, BUILD, List.of(), List.of(NUL_FIELDS), () -> null);

        assertThat(String.valueOf(world.records().load(BUILD).get(BuildRecords.SEPARATOR_SENTINELS)))
                .contains(BuildRecords.SAMPLE_TEXT);
        assertThat(world.records().separatorSentinels(BUILD)).containsExactly(Map.entry(0x00, 0x2400));
    }

    @Test
    void readingChoosesButRecordsNothing() {
        SeparatorSentinels.reading(world::records, BUILD, () -> StroomInput.asParsed(NUL_FIELDS));

        assertThat(world.records().separatorSentinels(BUILD)).isEmpty();
    }

    @Test
    void withoutABuildOrRecordsTheWorkIsDoneAsItIs() {
        final String holding = NUL_FIELDS.replace("floor 2", "floor ␀ 2");

        assertThat(SeparatorSentinels.recording(world::records, null, List.of(), List.of(holding),
                () -> StroomInput.asParsed(NUL_FIELDS))).contains("10:00:01␀alice smith");
        assertThat(SeparatorSentinels.reading(null, BUILD, () -> StroomInput.asParsed(NUL_FIELDS)))
                .contains("10:00:01␀alice smith");
        assertThat(world.guard().folderContents(BUILD, true)).isEmpty();
    }

    @Test
    void theBuildIsTheOneNamedElseTheSessions() {
        assertThat(SeparatorSentinels.buildOf("acme-v2", Optional.of(BUILD))).isEqualTo("acme-v2");
        assertThat(SeparatorSentinels.buildOf(" ", Optional.of(BUILD))).isEqualTo(BUILD);
        assertThat(SeparatorSentinels.buildOf(null, Optional.empty())).isNull();
    }
}
