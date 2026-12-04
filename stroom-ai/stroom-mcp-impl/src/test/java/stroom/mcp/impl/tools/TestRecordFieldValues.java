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

import stroom.ai.impl.tools.NulDelimitedFixtures;
import stroom.ai.impl.tools.draft.SplitterXml;
import stroom.ai.impl.tools.sample.SplitterSpec;
import stroom.ai.impl.tools.streams.StreamReader;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaRow;
import stroom.meta.shared.Status;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

/// The field values of the raw records Events streams were translated from, as check_events judges a value that
/// looks to run on into the next field by them.
class TestRecordFieldValues {

    private static final String PIPELINE = "pipeline-uuid";

    private final StreamReader streamReader = Mockito.mock(StreamReader.class);
    private final SampleStreamTexts sampleStreamTexts = Mockito.mock(SampleStreamTexts.class);
    private final KeptMappings keptMappings = Mockito.mock(KeptMappings.class);
    private final RecordFieldValues values = new RecordFieldValues(streamReader, sampleStreamTexts, keptMappings);

    @Test
    void theRawRecordsAreReadByThePipelinesOwnDataSplitterItsSeparatorsAsItsReaderWritesThem() {
        // 2026-12-04: NUL-separated audit lines, the first part of one record; its message holds " - " and quotes.
        events(20L, 10L);
        events(21L, 11L);
        final Map<String, String> texts = new LinkedHashMap<>();
        texts.put("stream 10 part 0", NulDelimitedFixtures.part(0, 1, true));
        texts.put("stream 10 part 1", NulDelimitedFixtures.part(1, 200, false));
        texts.put("stream 11", NulDelimitedFixtures.part(1, 200, false));
        Mockito.when(sampleStreamTexts.read(List.of(10L, 11L))).thenReturn(new SampleStreamTexts.Texts(texts,
                List.of()));
        final List<String> columns = IntStream.rangeClosed(1, 15).mapToObj(i -> "col" + i).toList();
        Mockito.when(keptMappings.dataSplitter(PIPELINE)).thenReturn(Optional.of(SplitterXml.converter(
                SplitterSpec.builder("delimited").delimiter("␀").header(columns).build())));

        final Set<String> read = values.of(List.of(20L, 21L));

        assertThat(read).contains(NulDelimitedFixtures.ODD_MESSAGE, "20261201", "Logon",
                "Report RS_SE38 started - variant \"DEFAULT\", 3 lines");
        assertThat(read).noneMatch(value -> value.startsWith("20261201000000"));
    }

    @Test
    void streamsThatCantBeReadGiveNoValues() {
        events(20L, 10L);
        Mockito.when(sampleStreamTexts.read(any())).thenThrow(new IllegalStateException("gone"));
        // A stream with no raw stream behind it is passed over.
        Mockito.when(streamReader.metaRow(22L)).thenReturn(Optional.of(new MetaRow(Meta.builder().id(22L)
                .feedName("ERP").typeName("Events").status(Status.UNLOCKED).createMs(1L).build(), null, Map.of())));

        assertThat(values.of(List.of(20L, 22L))).isEmpty();
    }

    // An Events stream translated from a raw stream by the pipeline.
    private void events(final long id, final long raw) {
        Mockito.when(streamReader.metaRow(id)).thenReturn(Optional.of(new MetaRow(Meta.builder().id(id)
                .feedName("ERP").typeName("Events").status(Status.UNLOCKED).createMs(1L).parentDataId(raw)
                .pipelineUuid(PIPELINE).build(), null, Map.of())));
    }
}
