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


package stroom.ai.shared;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TestAiDownloadMarkers {

    @Test
    void aMarkerIsReplacedWhereItIs() {
        assertThat(AiDownloadMarkers.marker("ab12")).isEqualTo("[downloads:ab12]");
        assertThat(AiDownloadMarkers.replace("Here:\n\n[downloads:ab12]\n\nDone.", id -> "<" + id + ">"))
                .isEqualTo("Here:\n\n<ab12>\n\nDone.");
    }

    @Test
    void aMarkerWrittenAsCodeIsReplacedBackticksAndAll() {
        assertThat(AiDownloadMarkers.replace("See `[downloads:ab12]`.", id -> "X")).isEqualTo("See X.");
    }

    @Test
    void anUnknownOfferIsANote() {
        assertThat(AiDownloadMarkers.replace("[downloads:zz]", id -> null))
                .isEqualTo(AiDownloadMarkers.NOT_AVAILABLE);
    }

    @Test
    void textThatIsntAMarkerIsLeftAlone() {
        assertThat(AiDownloadMarkers.replace("[downloads:] [downloads:a b] [chart:x] [downloads:ok", id -> "X"))
                .isEqualTo("[downloads:] [downloads:a b] [chart:x] [downloads:ok");
        assertThat(AiDownloadMarkers.replace(null, id -> "X")).isNull();
        assertThat(AiDownloadMarkers.hasMarker("no marker")).isFalse();
    }

    @Test
    void anOfferIsAPlainListOfItsNames() {
        assertThat(AiDownloadMarkers.asList(List.of("Counts.csv", "Findings.md")))
                .isEqualTo("\n\nFiles offered for download:\n\n- Counts.csv\n- Findings.md\n\n");
        assertThat(AiDownloadMarkers.asList(List.of())).isNull();
        assertThat(AiDownloadMarkers.asList(null)).isNull();
    }
}
