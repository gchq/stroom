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

import stroom.index.impl.FileCalls;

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
import org.mockito.Mockito;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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
    void testInterruptsDuringReads_fileOpenedAgainAndEveryReadRight(@TempDir final Path dir) throws Exception {
        try (final Directory directory = newDirectory(dir)) {
            final int length = 1_000_000;
            writeBytes(directory, "file", length);

            try (final IndexInput input = directory.openInput("file", IOContext.DEFAULT)) {
                final CountDownLatch reading = new CountDownLatch(1);
                final AtomicReference<Thread> reader = new AtomicReference<>();
                final CompletableFuture<Integer> reads = CompletableFuture.supplyAsync(() -> {
                    reading.countDown();
                    int count = 0;
                    try {
                        // Positions far apart, so that each read goes to the file rather than the buffer.
                        for (int i = 0; i < 20_000; i++) {
                            final int position = (int) ((i * 7_919L * 131L) % (length - 1));
                            input.seek(position);
                            assertThat(input.readByte()).isEqualTo(expectedByte(position));
                            count++;
                        }
                        return count;
                    } catch (final IOException e) {
                        throw new UncheckedIOException(e);
                    } finally {
                        // The pool's thread is used again.
                        Thread.interrupted();
                    }
                }, runnable -> {
                    final Thread thread = new Thread(runnable, "reader");
                    thread.setDaemon(true);
                    thread.start();
                    reader.set(thread);
                });
                assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();
                // Many land while a read is under way, which closes the channel that all of the file's readers
                // share.
                while (!reads.isDone()) {
                    reader.get().interrupt();
                }

                assertThat(reads.get(10, TimeUnit.SECONDS)).isEqualTo(20_000);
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

    @Test
    void testCalls_eachRecordedWhileInFlight_syncsAsSyncs(@TempDir final Path dir) throws IOException {
        final FileCalls fileCalls = Mockito.spy(new FileCalls());
        try (final Directory directory = UninterruptibleFSDirectory.open(dir, LuceneLockFactory.get(), fileCalls)) {
            writeBytes(directory, "file", 10);
            Mockito.verify(fileCalls, Mockito.atLeastOnce()).begin(false);
            Mockito.verify(fileCalls, Mockito.never()).begin(true);

            directory.sync(List.of("file"));
            Mockito.verify(fileCalls).begin(true);
            directory.syncMetaData();
            Mockito.verify(fileCalls, Mockito.times(2)).begin(true);

            Mockito.clearInvocations(fileCalls);
            try (final IndexInput input = directory.openInput("file", IOContext.DEFAULT)) {
                input.readByte();
            }
            Mockito.verify(fileCalls, Mockito.atLeast(2)).begin(false);

            Mockito.clearInvocations(fileCalls);
            directory.rename("file", "renamed");
            directory.fileLength("renamed");
            directory.listAll();
            directory.deleteFile("renamed");
            Mockito.verify(fileCalls, Mockito.times(4)).begin(false);
        }
        // Every call has returned.
        assertThat(fileCalls.getOldest()).isNull();
    }

    @Test
    void testWriterAndReader_leaveNoCallInFlight(@TempDir final Path dir) throws IOException {
        final FileCalls fileCalls = new FileCalls();
        try (final Directory directory = UninterruptibleFSDirectory.open(dir, LuceneLockFactory.get(), fileCalls)) {
            try (final IndexWriter writer = newWriter(directory, 3)) {
                addDocs(writer, 0, 10);
                writer.commit();
                try (final DirectoryReader reader = DirectoryReader.open(writer)) {
                    assertThat(reader.numDocs()).isEqualTo(10);
                }
            }
            assertThat(fileCalls.getOldest()).isNull();
        }
    }

    @Test
    void testWriteThatHangs_isInFlightUntilItReturns() throws Exception {
        final FileCalls fileCalls = new FileCalls();
        final CountDownLatch writing = new CountDownLatch(1);
        final CountDownLatch carryOn = new CountDownLatch(1);
        final OutputStream hanging = new OutputStream() {
            @Override
            public void write(final int b) {
                writing.countDown();
                await(carryOn);
            }

            @Override
            public void write(final byte[] b, final int off, final int len) {
                writing.countDown();
                await(carryOn);
            }
        };
        final OutputStream out = new UninterruptibleFSDirectory.TimedOutputStream(hanging, fileCalls);

        final CompletableFuture<Void> write = CompletableFuture.runAsync(() -> {
            try {
                out.write(new byte[10], 0, 10);
            } catch (final IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        assertThat(writing.await(10, TimeUnit.SECONDS)).isTrue();

        assertThat(fileCalls.getOldest()).isNotNull();
        assertThat(fileCalls.getOldest().sync()).isFalse();
        carryOn.countDown();
        write.get(10, TimeUnit.SECONDS);
        assertThat(fileCalls.getOldest()).isNull();
    }

    private static void await(final CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private static Directory newDirectory(final Path dir) throws IOException {
        return UninterruptibleFSDirectory.open(dir, LuceneLockFactory.get(), new FileCalls());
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
