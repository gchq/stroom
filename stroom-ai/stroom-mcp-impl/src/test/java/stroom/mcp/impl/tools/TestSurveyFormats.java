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

import stroom.ai.impl.tools.sample.RecordSplitter;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/// The one decision of what formats a survey call reads its records as.
class TestSurveyFormats {

    @Test
    void theSurveysFormatIsTheFirstPartsWhoseRecordsItCountsAndEachFormatIsCounted() {
        final SurveyFormats formats = new SurveyFormats(null);
        formats.read(RecordSplitter.JSON_ARRAY, 0);
        assertThat(formats.format()).isNull();

        formats.read(RecordSplitter.DELIMITED, 15);
        formats.read(RecordSplitter.JSON_ARRAY, 12);
        formats.read(RecordSplitter.DELIMITED, 5);

        assertThat(formats.format()).isEqualTo(RecordSplitter.DELIMITED);
        assertThat(formats.formats()).containsExactly(Map.entry(RecordSplitter.DELIMITED, 20L),
                Map.entry(RecordSplitter.JSON_ARRAY, 12L));
        assertThat(formats.mixed()).isTrue();
    }

    @Test
    void aSeededFormatIsTheSurveysWhateverIsReadFirst() {
        final SurveyFormats formats = new SurveyFormats(RecordSplitter.DELIMITED);
        formats.read(RecordSplitter.JSON_ARRAY, 12);

        assertThat(formats.format()).isEqualTo(RecordSplitter.DELIMITED);
        assertThat(formats.mixed()).isFalse();
    }

    @Test
    void whatTheWorkersSplitByIsLearntOnceFromTheFirstStreamWithRecords() {
        final SurveyFormats formats = new SurveyFormats(null);
        final RecordSplitter.Detected lines = RecordSplitter.splitFor("a=1 b=2\na=3 b=4\n", 10, false, null)
                .detected();
        formats.learn(false, lines, false);
        assertThat(formats.told()).isFalse();

        formats.learn(true, null, true);
        formats.learn(true, lines, false);

        assertThat(formats.told()).isTrue();
        assertThat(formats.known()).isNull();
        assertThat(formats.arrays()).isTrue();
    }

    @Test
    void aWeakPartIsReadAsTheLineFormatDecidedAndAnyOtherInItsOwn() {
        final SurveyFormats formats = new SurveyFormats(null);
        final RecordSplitter.Split sure = RecordSplitter.splitFor("a - b - c\nd - e - f\ng - h - i\nj - k - l\n"
                                                                  + "m - n - o\np - q - r\ns - t - u\nv - w - x\n"
                                                                  + "y - z - 1\n2 - 3 - 4\n", 100, false, null);
        formats.settleBy(sure.chunk(), sure.detected());
        final RecordSplitter.Chunk array = RecordSplitter.split("[{\"a\": 1}]");

        assertThat(formats.asLines(array)).isSameAs(array);
        assertThat(formats.asLines(null)).isNull();
        assertThat(SurveyFormats.weak(array)).isFalse();
        assertThat(SurveyFormats.weak(null)).isFalse();
    }
}
