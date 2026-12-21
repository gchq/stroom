/*
 * Copyright 2023 Crown Copyright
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

package stroom.pipeline.refdata.store;

import stroom.lmdb.segment.Segments;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.NullSafe;

import jakarta.inject.Inject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;

/**
 * <pre>{@code
 * <type ID byte><hash code long><value bytes................>
 * }</pre>
 * <p>
 * Builds a value from a stream of data and at the end inserts the type information and a hash of
 * the value. The bytes are held in a heap array that grows as needed and is reused after
 * {@link #clear()}, so the segments this returns are only valid until then.
 */
public class StagingValueOutputStream
        extends OutputStream
        implements StagingValue, RefDataValue, AutoCloseable {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(StagingValueOutputStream.class);

    private static final int INITIAL_CAPACITY = 2_000;

    private final ValueStoreHashAlgorithm valueStoreHashAlgorithm;
    private final Bytes bytes = new Bytes(INITIAL_CAPACITY);

    private Byte typeId = null;
    private MemorySegment fullBytes = null;
    private MemorySegment valueBytes = null;

    @Inject
    public StagingValueOutputStream(final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        this.valueStoreHashAlgorithm = Objects.requireNonNull(valueStoreHashAlgorithm);
        writeMetaDataPadding();
    }

    private void writeMetaDataPadding() {
        // Pad out the stream with zero bytes, so we can write the typeId and hash
        // in later when they are known
        bytes.resetTo(META_LENGTH);
    }

    public void setTypeId(final byte typeId) {
        this.typeId = typeId;
    }

    @Override
    public void write(final byte[] b, final int off, final int len) {
        checkNotFinished();
        bytes.write(b, off, len);
    }

    @Override
    public void write(final byte[] b) {
        write(b, 0, b.length);
    }

    @Override
    public void write(final int b) {
        checkNotFinished();
        bytes.write(b);
    }

    /// @param segment Bytes to append.
    public void write(final MemorySegment segment) {
        write(Segments.toBytes(segment));
    }

    public void write(final String value) throws IOException {
        if (!NullSafe.isBlankString(value)) {
            write(value.getBytes(StandardCharsets.UTF_8));
        }
    }

    public void clear() {
        writeMetaDataPadding();
        typeId = null;
        fullBytes = null;
        valueBytes = null;
    }

    /**
     * Only call this after you have finished writing to the output stream.
     */
    @Override
    public long getValueHashCode(final ValueStoreHashAlgorithm valueStoreHashAlgorithm) {
        if (valueStoreHashAlgorithm != null
            && !Objects.equals(this.valueStoreHashAlgorithm, valueStoreHashAlgorithm)) {
            return valueStoreHashAlgorithm.hash(getValueBytes());
        } else {
            return getValueHashCode();
        }
    }

    public ValueStoreHashAlgorithm getValueStoreHashAlgorithm() {
        return valueStoreHashAlgorithm;
    }

    /**
     * Only call this after you have finished writing to the output stream.
     */
    @Override
    public long getValueHashCode() {
        return getFullBytes().get(Segments.BE_LONG, VALUE_HASH_OFFSET);
    }

    @Override
    public byte getTypeId() {
        checkTypeIdSet();
        return typeId;
    }

    /**
     * Only call this after you have finished writing to the output stream.
     */
    @Override
    public boolean isNullValue() {
        return NullValue.TYPE_ID == getTypeId()
               || getValueBytes().byteSize() == 0;
    }

    @Override
    public void close() {
        // Nothing to free: the bytes are on the heap.
    }

    /**
     * Only call this after you have finished writing to the output stream.
     */
    @Override
    public MemorySegment getValueBytes() {
        getFullBytes();
        return valueBytes;
    }

    private void checkTypeIdSet() {
        if (typeId == null) {
            throw new RuntimeException("typeId has not been set so we don't know what the bytes are");
        }
    }

    private void checkNotFinished() {
        if (fullBytes != null) {
            throw new IllegalStateException("The value has been read, so clear() it before writing again");
        }
    }

    /**
     * Only call this after you have finished writing to the output stream.
     */
    @Override
    public MemorySegment getFullBytes() {
        if (fullBytes == null) {
            checkTypeIdSet();
            fullBytes = bytes.segment();
            // Hash just the value part
            valueBytes = fullBytes.asSlice(VALUE_OFFSET);
            final long valueHash = valueStoreHashAlgorithm.hash(valueBytes);

            // Now add the type and hash in front of the value
            fullBytes.set(ValueLayout.JAVA_BYTE, TYPE_ID_OFFSET, typeId);
            fullBytes.set(Segments.BE_LONG, VALUE_HASH_OFFSET, valueHash);

            LOGGER.trace(() -> LogUtil.message("bytes: {}", Segments.info(fullBytes)));
        }
        return fullBytes;
    }

    /**
     * Only call this after you have finished writing to the output stream.
     *
     * @return The size in bytes
     */
    @Override
    public int size() {
        return Math.toIntExact(getFullBytes().byteSize());
    }

    /**
     * Copies the contents of this into a new {@link StagingValue} on the heap.
     * Only call this after you have finished writing to the output stream.
     */
    @Override
    public StagingValue copy() {
        return new StagingValueImpl(MemorySegment.ofArray(Segments.toBytes(getFullBytes())));
    }

    /// A [ByteArrayOutputStream] whose bytes can be read in place.
    private static final class Bytes extends ByteArrayOutputStream {

        private Bytes(final int initialCapacity) {
            super(initialCapacity);
        }

        /// Empties the stream and then fills it with zero bytes.
        ///
        /// @param length How many zero bytes to leave in it, no more than its initial capacity.
        private void resetTo(final int length) {
            Arrays.fill(buf, 0, length, (byte) 0);
            count = length;
        }

        private MemorySegment segment() {
            return MemorySegment.ofArray(buf).asSlice(0, count);
        }
    }
}
