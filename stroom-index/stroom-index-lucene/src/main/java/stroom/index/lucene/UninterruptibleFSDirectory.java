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
import stroom.index.impl.FileCalls.InFlight;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;

import org.apache.lucene.store.BufferedIndexInput;
import org.apache.lucene.store.FSDirectory;
import org.apache.lucene.store.IOContext;
import org.apache.lucene.store.IndexInput;
import org.apache.lucene.store.IndexOutput;
import org.apache.lucene.store.LockFactory;
import org.apache.lucene.store.OutputStreamIndexOutput;
import org.apache.lucene.util.Constants;
import org.apache.lucene.util.IOUtils;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedByInterruptException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.AtomicLong;

/// A file system directory whose files an interrupt can't break.
///
/// Lucene's own directories read, write and sync through NIO channels, and Java closes a channel when the
/// thread using it is interrupted. Stroom interrupts a task's thread to stop the task, so an interrupt during
/// an add that writes a segment, or during a commit, would close Lucene's writer and lose every document not
/// yet committed, from every task writing to the shard. A search that is stopped would likewise close a file
/// that the writer and other searches share.
///
/// This directory avoids that:
/// - **Writes** go through a [FileOutputStream], which an interrupt doesn't affect.
/// - **Files are synced** through their [java.io.FileDescriptor], which an interrupt doesn't affect.
/// - **The directory is synced** through a channel, as Java offers no other way. The sync is retried if an
///   interrupt stops it, and the interrupt is kept for the caller.
/// - **Reads** use a positional channel, as Lucene's [org.apache.lucene.store.NIOFSDirectory] does, so that
///   many threads can read one file at once. If an interrupt closes the channel it is opened again, and every
///   read that it stopped is retried. A file that has been deleted since it was first opened can't be opened
///   again, so a read of one fails as it would have before.
///
/// Renames and deletes are already safe, as they don't use channels.
///
/// Every call to the shard's files is recorded in the slot's [FileCalls] while it is in flight, so that a call
/// that hangs, e.g. on a volume that can no longer be reached, is seen (D2).
class UninterruptibleFSDirectory extends FSDirectory {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(UninterruptibleFSDirectory.class);

    private static final int OUTPUT_BUFFER_SIZE = 8192;

    private final AtomicLong nextTempFileCounter = new AtomicLong();
    private final FileCalls fileCalls;

    private UninterruptibleFSDirectory(final Path path,
                                       final LockFactory lockFactory,
                                       final FileCalls fileCalls) throws IOException {
        super(path, lockFactory);
        this.fileCalls = fileCalls;
    }

    /// Opens a directory, recording the calls that resolve its path while they are in flight, as with every
    /// later call to its files.
    ///
    /// @param path        The directory's path.
    /// @param lockFactory Makes the directory's locks.
    /// @param fileCalls   Where the calls to the directory's files are recorded while in flight.
    /// @return The directory.
    /// @throws IOException If the path can't be resolved.
    static UninterruptibleFSDirectory open(final Path path,
                                           final LockFactory lockFactory,
                                           final FileCalls fileCalls) throws IOException {
        try (final InFlight ignored = fileCalls.begin(false)) {
            return new UninterruptibleFSDirectory(path, lockFactory, fileCalls);
        }
    }

    @Override
    public String[] listAll() throws IOException {
        try (final InFlight ignored = fileCalls.begin(false)) {
            return super.listAll();
        }
    }

    @Override
    public long fileLength(final String name) throws IOException {
        try (final InFlight ignored = fileCalls.begin(false)) {
            return super.fileLength(name);
        }
    }

    @Override
    public void deleteFile(final String name) throws IOException {
        try (final InFlight ignored = fileCalls.begin(false)) {
            super.deleteFile(name);
        }
    }

    @Override
    public void rename(final String source, final String dest) throws IOException {
        try (final InFlight ignored = fileCalls.begin(false)) {
            super.rename(source, dest);
        }
    }

    @Override
    public IndexInput openInput(final String name, final IOContext context) throws IOException {
        ensureOpen();
        ensureCanRead(name);
        final Path path = getDirectory().resolve(name);
        final ReopeningChannel channel = new ReopeningChannel(path, fileCalls);
        boolean success = false;
        try {
            final IndexInput indexInput = new ChannelIndexInput(
                    "ChannelIndexInput(path=\"" + path + "\")", channel, context);
            success = true;
            return indexInput;
        } finally {
            if (!success) {
                IOUtils.closeWhileHandlingException(channel);
            }
        }
    }

    @Override
    public IndexOutput createOutput(final String name, final IOContext context) throws IOException {
        ensureOpen();
        deletePendingFilesIfAny();
        if (getPendingDeletions().contains(name)) {
            // A later attempt to delete the old file would delete the new one. Lucene never writes a name
            // again, so this is not expected.
            throw new IOException("Unable to create " + name + " in " + getDirectory()
                                  + " as an earlier file of that name could not be deleted");
        }
        return newOutput(name);
    }

    @Override
    public IndexOutput createTempOutput(final String prefix,
                                        final String suffix,
                                        final IOContext context) throws IOException {
        ensureOpen();
        deletePendingFilesIfAny();
        while (true) {
            final String name = getTempFileName(prefix, suffix, nextTempFileCounter.getAndIncrement());
            if (!getPendingDeletions().contains(name)) {
                try {
                    return newOutput(name);
                } catch (final FileAlreadyExistsException e) {
                    // Try the next name, as Lucene's own directories do.
                }
            }
        }
    }

    @Override
    protected void fsync(final String name) throws IOException {
        final File file = getDirectory().resolve(name).toFile();
        try (final InFlight ignored = fileCalls.begin(true)) {
            if (!file.exists()) {
                // Opening the file to sync it would make it.
                throw new NoSuchFileException(file.toString());
            }
            // Read only, so that a file deleted since the check is not made again. Windows can only sync a
            // file opened for writing.
            try (final RandomAccessFile randomAccessFile = new RandomAccessFile(file, Constants.WINDOWS
                    ? "rw"
                    : "r")) {
                randomAccessFile.getFD().sync();
            } catch (final FileNotFoundException e) {
                throw new NoSuchFileException(file.toString());
            }
        }
    }

    @Override
    public void syncMetaData() throws IOException {
        ensureOpen();
        if (!Constants.WINDOWS) {
            // Windows can't open a directory to sync it, and Lucene's own directories skip it there too.
            try (final InFlight ignored = fileCalls.begin(true)) {
                syncDirectory(getDirectory());
            }
        }
        deletePendingFilesIfAny();
    }

    // Makes the file, failing if it exists, and returns an output that writes to it.
    private IndexOutput newOutput(final String name) throws IOException {
        final File file = getDirectory().resolve(name).toFile();
        final OutputStream outputStream;
        try (final InFlight ignored = fileCalls.begin(false)) {
            // File.createNewFile() makes the file atomically, as Lucene's CREATE_NEW does, without a channel.
            if (!file.createNewFile()) {
                throw new FileAlreadyExistsException(file.toString());
            }
            outputStream = new TimedOutputStream(new FileOutputStream(file), fileCalls);
        }
        return new OutputStreamIndexOutput(
                "OutputStreamIndexOutput(path=\"" + file + "\")", name, outputStream, OUTPUT_BUFFER_SIZE);
    }

    private void deletePendingFilesIfAny() throws IOException {
        // Files are left pending when they can't be deleted, e.g. on Windows while they are open.
        if (!getPendingDeletions().isEmpty()) {
            try (final InFlight ignored = fileCalls.begin(false)) {
                deletePendingFiles();
            }
        }
    }

    /// Syncs a directory, trying again for as long as interrupts stop it. As in Lucene's own directories, a
    /// failure to sync is ignored, as some file systems, e.g. some network mounts, can't sync a directory.
    ///
    /// @param path The directory.
    /// @throws IOException If the directory can't be opened.
    static void syncDirectory(final Path path) throws IOException {
        // A pending interrupt would stop the sync at once, so it is cleared and given back afterwards.
        boolean interrupted = Thread.interrupted();
        try {
            while (true) {
                try (final FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
                    try {
                        channel.force(true);
                    } catch (final ClosedByInterruptException e) {
                        throw e;
                    } catch (final IOException e) {
                        LOGGER.debug(() -> "Unable to sync directory " + path + ": " + e.getMessage(), e);
                    }
                    return;
                } catch (final ClosedByInterruptException e) {
                    // The channel is closed, and the interrupt is still set, so clear it and try again.
                    interrupted |= Thread.interrupted();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /// A stream that records each write, flush and close in the slot's [FileCalls] while it is in flight.
    static final class TimedOutputStream extends FilterOutputStream {

        private final FileCalls fileCalls;

        /// @param out       The stream to write to.
        /// @param fileCalls Where the calls are recorded while in flight.
        TimedOutputStream(final OutputStream out, final FileCalls fileCalls) {
            super(out);
            this.fileCalls = fileCalls;
        }

        @Override
        public void write(final int b) throws IOException {
            try (final InFlight ignored = fileCalls.begin(false)) {
                out.write(b);
            }
        }

        @Override
        public void write(final byte[] b, final int off, final int len) throws IOException {
            // Not FilterOutputStream's, which writes a byte at a time.
            try (final InFlight ignored = fileCalls.begin(false)) {
                out.write(b, off, len);
            }
        }

        @Override
        public void flush() throws IOException {
            try (final InFlight ignored = fileCalls.begin(false)) {
                out.flush();
            }
        }

        @Override
        public void close() throws IOException {
            try (final InFlight ignored = fileCalls.begin(false)) {
                out.close();
            }
        }
    }

    /// A read-only channel that opens itself again if an interrupt closes it.
    static final class ReopeningChannel implements Closeable {

        private final Path path;
        private final FileCalls fileCalls;
        private volatile FileChannel channel;
        private volatile boolean closed;

        /// @param path      The file to read.
        /// @param fileCalls Where the reads are recorded while in flight.
        /// @throws IOException If the file can't be opened.
        ReopeningChannel(final Path path, final FileCalls fileCalls) throws IOException {
            this.path = path;
            this.fileCalls = fileCalls;
            try (final InFlight ignored = fileCalls.begin(false)) {
                this.channel = FileChannel.open(path, StandardOpenOption.READ);
            }
        }

        /// @return The size of the file.
        /// @throws IOException If the size can't be read.
        long size() throws IOException {
            return run(FileChannel::size);
        }

        /// Reads from the file into the buffer, as [FileChannel#read(ByteBuffer, long)] does.
        ///
        /// @param buffer   Where to read to.
        /// @param position Where in the file to read from.
        /// @return The number of bytes read, or -1 at the end of the file.
        /// @throws IOException If the file can't be read, or was deleted after an interrupt closed it.
        int read(final ByteBuffer buffer, final long position) throws IOException {
            final int start = buffer.position();
            return run(fileChannel -> {
                // A read stopped by an interrupt can have filled part of the buffer before it was stopped.
                buffer.position(start);
                return fileChannel.read(buffer, position);
            });
        }

        // Runs the operation, opening the channel again and retrying if another thread's interrupt, or this
        // thread's, closed it. This thread's interrupt is given back once the operation is done.
        private <T> T run(final ChannelOperation<T> operation) throws IOException {
            // A pending interrupt would close the channel at once, failing every other reader of the file too,
            // so it is cleared first and given back afterwards.
            boolean interrupted = Thread.interrupted();
            try (final InFlight ignored = fileCalls.begin(false)) {
                while (true) {
                    final FileChannel current = channel;
                    try {
                        return operation.apply(current);
                    } catch (final ClosedChannelException e) {
                        if (closed) {
                            throw e;
                        }
                        // An interrupt of this thread leaves it set, which would stop the next try too.
                        interrupted |= Thread.interrupted();
                        reopen(current);
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        private synchronized void reopen(final FileChannel failed) throws IOException {
            if (closed) {
                throw new ClosedChannelException();
            }
            // Another reader may have opened it again already.
            if (channel == failed) {
                if (!Files.exists(path)) {
                    throw new NoSuchFileException(path + " was deleted after an interrupt closed it");
                }
                channel = FileChannel.open(path, StandardOpenOption.READ);
            }
        }

        @Override
        public synchronized void close() throws IOException {
            closed = true;
            try (final InFlight ignored = fileCalls.begin(false)) {
                channel.close();
            }
        }
    }

    /// An input that reads a file, or a slice of one, through a [ReopeningChannel].
    static final class ChannelIndexInput extends BufferedIndexInput {

        // The most read in one go, as with Lucene's own inputs, so that the JDK doesn't use a big temporary
        // direct buffer.
        private static final int CHUNK_SIZE = 16384;

        private final ReopeningChannel channel;
        private final long off;
        private final long end;
        private boolean isClone;

        /// Reads a whole file through the given channel.
        ///
        /// @param resourceDesc Describes the file, for messages.
        /// @param channel      The file's channel, opened again if it is closed by an interrupt.
        /// @param context      How the file is to be read.
        /// @throws IOException If the size of the file cannot be read.
        ChannelIndexInput(final String resourceDesc,
                          final ReopeningChannel channel,
                          final IOContext context) throws IOException {
            super(resourceDesc, context);
            this.channel = channel;
            this.off = 0L;
            this.end = channel.size();
        }

        // Makes a slice of the file, sharing its channel.
        private ChannelIndexInput(final String resourceDesc,
                                  final ReopeningChannel channel,
                                  final long off,
                                  final long length,
                                  final int bufferSize) {
            super(resourceDesc, bufferSize);
            this.channel = channel;
            this.off = off;
            this.end = off + length;
            this.isClone = true;
        }

        @Override
        public void close() throws IOException {
            if (!isClone) {
                channel.close();
            }
        }

        @Override
        public ChannelIndexInput clone() {
            final ChannelIndexInput clone = (ChannelIndexInput) super.clone();
            clone.isClone = true;
            return clone;
        }

        @Override
        public IndexInput slice(final String sliceDescription, final long offset, final long length) {
            if (offset < 0 || length < 0 || offset + length > this.length()) {
                throw new IllegalArgumentException("slice() " + sliceDescription + " out of bounds: offset="
                                                   + offset + ",length=" + length + ",fileLength="
                                                   + this.length() + ": " + this);
            }
            return new ChannelIndexInput(
                    getFullSliceDescription(sliceDescription), channel, off + offset, length, getBufferSize());
        }

        @Override
        public long length() {
            return end - off;
        }

        @Override
        protected void readInternal(final ByteBuffer buffer) throws IOException {
            long position = getFilePointer() + off;
            if (position + buffer.remaining() > end) {
                throw new EOFException("read past EOF: " + this);
            }
            try {
                int remaining = buffer.remaining();
                while (remaining > 0) {
                    final int toRead = Math.min(CHUNK_SIZE, remaining);
                    buffer.limit(buffer.position() + toRead);
                    final int read = channel.read(buffer, position);
                    if (read < 0) {
                        throw new EOFException("read past EOF: " + this + " buffer: " + buffer + " chunkLen: "
                                               + toRead + " end: " + end);
                    }
                    position += read;
                    remaining -= read;
                }
            } catch (final IOException e) {
                throw new IOException(e.getMessage() + ": " + this, e);
            }
        }

        @Override
        protected void seekInternal(final long position) throws IOException {
            if (position > length()) {
                throw new EOFException("read past EOF: pos=" + position + " vs length=" + length() + ": " + this);
            }
        }
    }

    @FunctionalInterface
    private interface ChannelOperation<T> {

        T apply(FileChannel channel) throws IOException;
    }
}
