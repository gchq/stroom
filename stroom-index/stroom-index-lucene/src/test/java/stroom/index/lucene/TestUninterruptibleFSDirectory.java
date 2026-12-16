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

package stroom.index.lucene;

import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field.Store;
import org.apache.lucene.document.StringField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.IOContext;
import org.apache.lucene.store.IndexInput;
import org.apache.lucene.store.IndexOutput;
import org.apache.lucene.store.NIOFSDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestUninterruptibleFSDirectory {

    @AfterEach
    void clearInterrupt() {
        // A failed test must not leave the next one interrupted.
        Thread.interrupted();
    }

    @Test
    void testNioDirectoryWriterIsKilledByInterruptDuringCommit(@TempDir final Path dir) throws IOException {
        // Shows what the directory guards against: Lucene's own directory loses the writer.
        try (final Directory directory = new NIOFSDirectory(dir, LuceneLockFactory.get());
                final IndexWriter writer = newWriter(directory, 1000)) {
            addDocs(writer, 0, 10);

            Thread.currentThread().interrupt();
            assertThatThrownBy(writer::commit).isInstanceOf(IOException.class);
            Thread.interrupted();

            assertThat(writer.isOpen()).isFalse();
        }
    }

    @Test
    void testInterruptDuringCommit(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir);
                final IndexWriter writer = newWriter(directory, 1000)) {
            addDocs(writer, 0, 10);

            Thread.currentThread().interrupt();
            writer.commit();

            assertThat(Thread.interrupted()).isTrue();
            assertThat(writer.isOpen()).isTrue();
            assertThat(committedDocs(directory)).isEqualTo(10);
        }
    }

    @Test
    void testInterruptDuringAddThatFlushesSegments(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir);
                final IndexWriter writer = newWriter(directory, 2)) {
            addDocs(writer, 0, 1);

            // Every second document makes Lucene write a segment.
            Thread.currentThread().interrupt();
            addDocs(writer, 1, 5);

            assertThat(Thread.interrupted()).isTrue();
            assertThat(writer.isOpen()).isTrue();
            writer.commit();
            assertThat(committedDocs(directory)).isEqualTo(5);
        }
    }

    @Test
    void testReadByInterruptedThread(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir)) {
            writeBytes(directory, "file", 100_000);

            try (final IndexInput input = directory.openInput("file", IOContext.DEFAULT)) {
                Thread.currentThread().interrupt();
                final byte[] bytes = new byte[100_000];
                input.readBytes(bytes, 0, bytes.length);

                assertThat(Thread.interrupted()).isTrue();
                assertThat(bytes[99_999]).isEqualTo(expectedByte(99_999));
            }
        }
    }

    @Test
    void testInterruptedReaderLeavesDeletedFileReadable(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir)) {
            writeBytes(directory, "file", 1000);

            try (final IndexInput input = directory.openInput("file", IOContext.DEFAULT)) {
                // A merge deletes a segment file that a search still has open.
                directory.deleteFile("file");

                // The interrupt must not close the file, as it could not be opened again.
                Thread.currentThread().interrupt();
                input.seek(500);
                assertThat(input.readByte()).isEqualTo(expectedByte(500));
                assertThat(Thread.interrupted()).isTrue();

                input.seek(900);
                assertThat(input.readByte()).isEqualTo(expectedByte(900));
            }
        }
    }

    @Test
    void testInterruptOfOneReaderDoesNotStopAnother(@TempDir final Path dir) throws Exception {
        try (final Directory directory = newDirectory(dir)) {
            writeBytes(directory, "file", 100_000);

            try (final IndexInput input = directory.openInput("file", IOContext.DEFAULT)) {
                // A clone shares the file with the input, as a search shares it with the writer.
                final IndexInput clone = input.clone();
                final CompletableFuture<Byte> interruptedRead = CompletableFuture.supplyAsync(() -> {
                    Thread.currentThread().interrupt();
                    try {
                        clone.seek(50_000);
                        return clone.readByte();
                    } catch (final IOException e) {
                        throw new RuntimeException(e);
                    } finally {
                        // The pool's thread is used again.
                        Thread.interrupted();
                    }
                });
                assertThat(interruptedRead.get(10, TimeUnit.SECONDS)).isEqualTo(expectedByte(50_000));

                input.seek(70_000);
                assertThat(input.readByte()).isEqualTo(expectedByte(70_000));
            }
        }
    }

    @Test
    void testSliceReadsItsPart(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir)) {
            writeBytes(directory, "file", 1000);

            try (final IndexInput input = directory.openInput("file", IOContext.DEFAULT)) {
                final IndexInput slice = input.slice("part", 100, 50);

                assertThat(slice.length()).isEqualTo(50);
                assertThat(slice.readByte()).isEqualTo(expectedByte(100));
                assertThatThrownBy(() -> input.slice("too far", 990, 20))
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
    }

    @Test
    void testCreateOutputRefusesExistingFile(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir)) {
            writeBytes(directory, "file", 10);

            assertThatThrownBy(() -> directory.createOutput("file", IOContext.DEFAULT))
                    .isInstanceOf(IOException.class);
        }
    }

    @Test
    void testTempOutputsHaveTheirOwnNames(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir);
                final IndexOutput first = directory.createTempOutput("a", "b", IOContext.DEFAULT);
                final IndexOutput second = directory.createTempOutput("a", "b", IOContext.DEFAULT)) {
            assertThat(first.getName()).isNotEqualTo(second.getName());
        }
    }

    @Test
    void testSyncOfMissingFileFails(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir)) {
            assertThatThrownBy(() -> directory.sync(List.of("missing")))
                    .isInstanceOf(NoSuchFileException.class);
            // Syncing a missing file must not make it.
            assertThat(directory.listAll()).isEmpty();
        }
    }

    @Test
    void testSyncByInterruptedThread(@TempDir final Path dir) throws IOException {
        try (final Directory directory = newDirectory(dir)) {
            writeBytes(directory, "file", 10);

            Thread.currentThread().interrupt();
            directory.sync(List.of("file"));
            directory.syncMetaData();

            assertThat(Thread.interrupted()).isTrue();
        }
    }

    private static Directory newDirectory(final Path dir) throws IOException {
        return new UninterruptibleFSDirectory(dir, LuceneLockFactory.get());
    }

    private static IndexWriter newWriter(final Directory directory, final int maxBufferedDocs) throws IOException {
        final IndexWriterConfig config = new IndexWriterConfig(new StandardAnalyzer());
        config.setMaxBufferedDocs(maxBufferedDocs);
        config.setUseCompoundFile(false);
        return new IndexWriter(directory, config);
    }

    private static void addDocs(final IndexWriter writer, final int from, final int to) throws IOException {
        for (int i = from; i < to; i++) {
            final Document document = new Document();
            document.add(new StringField("id", Integer.toString(i), Store.YES));
            writer.addDocument(document);
        }
    }

    private static int committedDocs(final Directory directory) throws IOException {
        try (final DirectoryReader reader = DirectoryReader.open(directory)) {
            return reader.numDocs();
        }
    }

    private static void writeBytes(final Directory directory, final String name, final int length)
            throws IOException {
        try (final IndexOutput output = directory.createOutput(name, IOContext.DEFAULT)) {
            for (int i = 0; i < length; i++) {
                output.writeByte(expectedByte(i));
            }
        }
    }

    private static byte expectedByte(final int position) {
        return (byte) (position % 127);
    }
}
