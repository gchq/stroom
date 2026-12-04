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

import stroom.ai.impl.downloads.DownloadConversion.Converted;
import stroom.ai.impl.downloads.DownloadConversion.DocumentLinks;
import stroom.ai.impl.workspace.WorkspaceException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestDownloadConversion {

    private static final DocumentLinks NO_LINKS = new DocumentLinks(null, null, Map.of());

    @TempDir
    Path tempDir;

    @Test
    void aFileThatIsOnlyOneMarkdownTableIsATable() throws IOException {
        final Path table = write("q.md", "| a | b |\n| --- | --- |\n| 1 | 2 |\n\n");
        assertThat(DownloadConversion.kind(null, "/outputs/q.md", table)).isEqualTo(DownloadKind.TABLE);
        // Any other text makes it a document.
        final Path withText = write("f.md", "# Findings\n\n| a | b |\n| --- | --- |\n| 1 | 2 |\n");
        assertThat(DownloadConversion.kind(null, "/outputs/f.md", withText)).isEqualTo(DownloadKind.DOCUMENT);
        // A header with no separator isn't a table.
        final Path noSeparator = write("n.md", "| a | b |\n| 1 | 2 |\n");
        assertThat(DownloadConversion.kind(null, "/outputs/n.md", noSeparator)).isEqualTo(DownloadKind.DOCUMENT);
        assertThat(DownloadConversion.kind(null, "/outputs/e.md", write("e.md", ""))).isEqualTo(
                DownloadKind.DOCUMENT);
    }

    @Test
    void theKindIsInferredFromTheExtension() throws IOException {
        final Path text = write("x", "anything\n");
        assertThat(DownloadConversion.kind(null, "/outputs/a.csv", text)).isEqualTo(DownloadKind.TABLE);
        assertThat(DownloadConversion.kind(null, "/outputs/a.TSV", text)).isEqualTo(DownloadKind.TABLE);
        assertThat(DownloadConversion.kind(null, "/outputs/a.json", text)).isEqualTo(DownloadKind.FILE);
        assertThat(DownloadConversion.kind(null, "/outputs/a.jsonl", text)).isEqualTo(DownloadKind.FILE);
        assertThat(DownloadConversion.kind(null, "/outputs/a.xml", text)).isEqualTo(DownloadKind.FILE);
        assertThat(DownloadConversion.kind(null, "/outputs/a.txt", text)).isEqualTo(DownloadKind.FILE);
        assertThat(DownloadConversion.kind(null, "/outputs/a.md", text)).isEqualTo(DownloadKind.DOCUMENT);
        assertThat(DownloadConversion.kind(null, "/outputs/a.log", text)).isEqualTo(DownloadKind.DOCUMENT);
        assertThat(DownloadConversion.kind(null, "/outputs/a", text)).isEqualTo(DownloadKind.DOCUMENT);
    }

    @Test
    void asIsHonouredOrRefused() throws IOException {
        final Path text = write("x.json", "{}\n");
        assertThat(DownloadConversion.kind("document", "/outputs/x.json", text)).isEqualTo(DownloadKind.DOCUMENT);
        assertThat(DownloadConversion.kind(" Table ", "/outputs/x.csv", text)).isEqualTo(DownloadKind.TABLE);
        assertThatThrownBy(() -> DownloadConversion.kind("table", "/outputs/x.json", text))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("/outputs/x.json is not a table");
        assertThatThrownBy(() -> DownloadConversion.kind("zip", "/outputs/x.json", text))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("not 'zip'");
    }

    @Test
    void aMarkdownTableBecomesCsvWithQuotingAndItsEscapesUndone() throws IOException {
        final Path table = write("q.md", """
                | host | message | count |
                | --- | --- | --- |
                | fw1 | a, b | 42 |
                | fw2 | said "hi" | 7 |
                | fw3 | pipe \\| inside |  |
                """);
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final Converted converted = DownloadConversion.convert(DownloadKind.TABLE, "/outputs/q.md", table,
                NO_LINKS, out);

        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("host,message,count\r\n"
                                                                    + "fw1,\"a, b\",42\r\n"
                                                                    + "fw2,\"said \"\"hi\"\"\",7\r\n"
                                                                    + "fw3,pipe | inside,\r\n");
        assertThat(converted.rows()).isEqualTo(3);
        assertThat(converted.bytes()).isEqualTo(out.size());
        assertThat(converted.sections()).isNull();
    }

    @Test
    void aCsvOrTsvFileIsWrittenAsRfc4180Csv() throws IOException {
        final Path csv = write("a.csv", "a,b\n\"x\ny\",2\n");
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(DownloadConversion.convert(DownloadKind.TABLE, "/outputs/a.csv", csv, NO_LINKS, out).rows())
                .isEqualTo(1);
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("a,b\r\n\"x\ny\",2\r\n");

        final Path tsv = write("a.tsv", "a\tb\nc, d\te\n");
        final ByteArrayOutputStream tsvOut = new ByteArrayOutputStream();
        DownloadConversion.convert(DownloadKind.TABLE, "/outputs/a.tsv", tsv, NO_LINKS, tsvOut);
        assertThat(tsvOut.toString(StandardCharsets.UTF_8)).isEqualTo("a,b\r\n\"c, d\",e\r\n");
    }

    @Test
    void aCsvThatCantBeReadIsRefused() throws IOException {
        final Path csv = write("bad.csv", "a,b\n\"open,2\nx,\"y\"z\n");
        assertThatThrownBy(() -> DownloadConversion.measure(DownloadKind.TABLE, "/outputs/bad.csv", csv, NO_LINKS))
                .isInstanceOf(WorkspaceException.class)
                .hasMessageContaining("/outputs/bad.csv can't be read as CSV");
    }

    @Test
    void aMillionRowTableIsStreamedNotHeld() throws IOException {
        final Path table = tempDir.resolve("big.md");
        final int rows = 1_000_000;
        try (final BufferedWriter writer = Files.newBufferedWriter(table, StandardCharsets.UTF_8)) {
            writer.write("| id | host | message |\n| --- | --- | --- |\n");
            for (int i = 0; i < rows; i++) {
                writer.write("| " + i + " | host-" + (i % 97) + " | event, number " + i + " |\n");
            }
        }
        final WriteWatcher watcher = new WriteWatcher();
        final Converted converted = DownloadConversion.convert(DownloadKind.TABLE, "/outputs/big.md", table,
                NO_LINKS, watcher);

        assertThat(converted.rows()).isEqualTo(rows);
        assertThat(converted.bytes()).isEqualTo(watcher.total);
        // Written as it is read, a little at a time, never gathered up and written at the end.
        assertThat(watcher.writes).isGreaterThan(1_000);
        assertThat(watcher.largest).isLessThanOrEqualTo(64 * 1024);
        assertThat(DownloadConversion.measure(DownloadKind.TABLE, "/outputs/big.md", table, NO_LINKS).bytes())
                .isEqualTo(watcher.total);
    }

    @Test
    void aDocumentsChartsLinksAndOfferedFilesWorkOutsideTheChat() throws IOException {
        final Path doc = write("findings.md", """
                # Findings

                The counts are in /outputs/queries/q1.md and `/outputs/queries/q1.md`.
                See [the raw table](/outputs/queries/q1.md) and /outputs/other.csv, not offered.
                The feed is [ACME](?action=open-doc&docType=Feed&docUuid=u1), its \
                [stream 12](?action=open-stream&id=12).

                [chart:abc]

                [downloads:ffee00]

                ## Detail

                ```
                # not a heading /outputs/other.csv [chart:abc]
                ```
                Seen at https://host/outputs/x.csv too.
                """);
        final DocumentLinks links = new DocumentLinks(id -> "abc".equals(id)
                ? "gantt\n    title T\n"
                : null, "https://stroom.example.com/", Map.of(
                "/outputs/queries/q1.md", "Event counts (2).csv",
                "/outputs/findings.md", "Findings.md"));
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final Converted converted = DownloadConversion.convert(DownloadKind.DOCUMENT, "/outputs/findings.md", doc,
                links, out);

        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("""
                # Findings

                The counts are in [Event counts (2).csv](Event%20counts%20%282%29.csv) and \
                [Event counts (2).csv](Event%20counts%20%282%29.csv).
                See [the raw table](Event%20counts%20%282%29.csv) and /outputs/other.csv, not offered.
                The feed is [ACME](https://stroom.example.com/?action=open-doc&docType=Feed&docUuid=u1), its \
                [stream 12](https://stroom.example.com/?action=open-stream&id=12).



                ```mermaid
                gantt
                    title T
                ```




                ## Detail

                ```
                # not a heading /outputs/other.csv [chart:abc]
                ```
                Seen at https://host/outputs/x.csv too.

                ---

                _Not included in this download: `/outputs/other.csv`_
                """);
        assertThat(converted.sections()).isEqualTo(2);
        assertThat(converted.rows()).isNull();
        assertThat(converted.bytes()).isEqualTo(out.size());
    }

    @Test
    void anUnknownChartIsANoteAndAPathEndingASentenceIsLinked() throws IOException {
        final Path doc = write("d.md", "Read /outputs/a.csv. Then [chart:zz]\n");
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        DownloadConversion.convert(DownloadKind.DOCUMENT, "/outputs/d.md", doc,
                new DocumentLinks(null, null, Map.of("/outputs/a.csv", "A.csv")), out);
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("Read [A.csv](A.csv). Then _(Chart not "
                                                                    + "available.)_\n");
    }

    @Test
    void aFileIsServedAsItIsLineByLine() throws IOException {
        final Path json = write("a.json", "{\"a\": 1}\r\n{\"b\": 2}");
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        DownloadConversion.convert(DownloadKind.FILE, "/outputs/a.json", json, NO_LINKS, out);
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("{\"a\": 1}\n{\"b\": 2}\n");
    }

    @Test
    void theHashIsOfTheLinesAsStored() throws IOException {
        // The same lines hash the same whatever their line ends (a node's local copy is rebuilt from the
        // stored lines), and any change to them changes it.
        assertThat(DownloadConversion.hash(write("a", "x\ny")))
                .isEqualTo(DownloadConversion.hash(write("b", "x\r\ny\n")))
                .isNotEqualTo(DownloadConversion.hash(write("c", "x\ny2\n")))
                .hasSize(64);
    }

    private Path write(final String name, final String content) throws IOException {
        final Path file = tempDir.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    // Counts what is written to it, and how.
    private static final class WriteWatcher extends OutputStream {

        private long total;
        private long writes;
        private int largest;

        @Override
        public void write(final int b) {
            total++;
            writes++;
            largest = Math.max(largest, 1);
        }

        @Override
        public void write(final byte[] b, final int off, final int len) {
            total += len;
            writes++;
            largest = Math.max(largest, len);
        }
    }
}
