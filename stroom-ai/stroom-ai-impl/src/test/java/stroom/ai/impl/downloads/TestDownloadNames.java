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


package stroom.ai.impl.downloads;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TestDownloadNames {

    @Test
    void aDescriptiveNameIsKept() {
        assertThat(DownloadNames.withExtension("Windows event counts by hostname", "csv"))
                .isEqualTo("Windows event counts by hostname.csv");
    }

    @Test
    void pathSeparatorsControlCharactersAndUnsafeCharactersAreRemoved() {
        assertThat(DownloadNames.sanitise("../../etc/passwd")).isEqualTo("etc passwd");
        assertThat(DownloadNames.sanitise("a\\b:c*d?e\"f<g>h|i")).isEqualTo("a b c d e f g h i");
        assertThat(DownloadNames.sanitise("line\nbreak\ttab\u0000nul‮right-to-left")).isEqualTo(
                "line break tab nul right-to-left");
        assertThat(DownloadNames.sanitise("  .hidden name.  ")).isEqualTo("hidden name");
    }

    @Test
    void aNameWithNothingLeftHasTheFallback() {
        assertThat(DownloadNames.sanitise(null)).isEqualTo(DownloadNames.FALLBACK_NAME);
        assertThat(DownloadNames.sanitise("/// ...")).isEqualTo(DownloadNames.FALLBACK_NAME);
        assertThat(DownloadNames.withExtension("", "md")).isEqualTo("download.md");
    }

    @Test
    void aLongNameIsCut() {
        final String name = DownloadNames.sanitise("x".repeat(300));
        assertThat(name).hasSize(DownloadNames.MAX_NAME_LENGTH);
        assertThat(DownloadNames.withExtension("y".repeat(300), "csv")).hasSize(DownloadNames.MAX_NAME_LENGTH + 4);
    }

    @Test
    void theToolOwnsTheExtension() {
        // The agent's own extension isn't repeated, and another is kept as part of the name.
        assertThat(DownloadNames.withExtension("counts.csv", "csv")).isEqualTo("counts.csv");
        assertThat(DownloadNames.withExtension("counts.CSV", "csv")).isEqualTo("counts.csv");
        assertThat(DownloadNames.withExtension("counts.exe", "csv")).isEqualTo("counts.exe.csv");
        assertThat(DownloadNames.withExtension("findings.md", "csv")).isEqualTo("findings.md.csv");
    }

    @Test
    void aNameTakenInTheOfferIsNumbered() {
        final Set<String> taken = DownloadNames.newTaken();
        assertThat(DownloadNames.unique("Counts.csv", taken)).isEqualTo("Counts.csv");
        assertThat(DownloadNames.unique("counts.csv", taken)).isEqualTo("counts (2).csv");
        assertThat(DownloadNames.unique("Counts.csv", taken)).isEqualTo("Counts (3).csv");
        assertThat(DownloadNames.unique("Counts.md", taken)).isEqualTo("Counts.md");
    }

    @Test
    void anExtensionIsReadFromAPath() {
        assertThat(DownloadNames.extensionOf("/outputs/a/b.JSONL")).isEqualTo("jsonl");
        assertThat(DownloadNames.extensionOf("/outputs/a.b/c")).isEmpty();
        assertThat(DownloadNames.extensionOf("/outputs/x")).isEmpty();
    }
}
