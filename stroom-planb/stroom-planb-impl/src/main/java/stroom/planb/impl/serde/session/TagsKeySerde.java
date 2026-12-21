/*
 * Copyright 2025 Crown Copyright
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

package stroom.planb.impl.serde.session;

import stroom.lmdb.segment.SegmentReader;
import stroom.lmdb.segment.SegmentWriter;
import stroom.lmdb.segment.Segments;
import stroom.lmdb.serde.UnsignedBytes;
import stroom.lmdb.serde.UnsignedBytesInstances;
import stroom.planb.impl.dao.LmdbWriter;
import stroom.planb.impl.dao.PlanBEnv;
import stroom.planb.impl.dao.UidLookupDb;
import stroom.planb.impl.dao.UidLookupRecorder;
import stroom.planb.impl.dao.UsedLookupsRecorder;
import stroom.planb.impl.data.value.Session;
import stroom.planb.impl.serde.keyprefix.KeyPrefix;
import stroom.planb.impl.serde.keyprefix.Tag;
import stroom.planb.impl.serde.time.TimeSerde;
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class TagsKeySerde implements SessionSerde {

    private final UnsignedBytes uidUnsignedBytes = UnsignedBytesInstances.FOUR;

    private final UidLookupDb uidLookupDb;
    private final TimeSerde timeSerde;
    private final int timeLength;

    public TagsKeySerde(final UidLookupDb uidLookupDb,
                        final TimeSerde timeSerde) {
        this.uidLookupDb = uidLookupDb;
        this.timeSerde = timeSerde;
        this.timeLength = timeSerde.getSize() + timeSerde.getSize();
    }

    @Override
    public Session read(final Txn txn, final MemorySegment segment) {
        final SegmentReader timeReader = new SegmentReader(segment).offset(segment.byteSize() - timeLength);
        final Instant start = timeSerde.read(timeReader);
        final Instant end = timeSerde.read(timeReader);

        // Slice off the key prefix bytes.
        final SegmentReader prefixReader = new SegmentReader(getPrefix(segment));

        final List<Tag> tags = new ArrayList<>();
        // The first 4 bytes gives us a lookup to the tag combination uid.
        final long tagSetUid = getUid(prefixReader);
        final SegmentReader tagSetReader = new SegmentReader(uidLookupDb.getValue(txn, tagSetUid));

        // Decompose the tag combination down into tag names.
        final List<Long> tagNameUids = new ArrayList<>();
        while (tagSetReader.hasRemaining()) {
            final long tagNameUid = getUid(tagSetReader);
            tagNameUids.add(tagNameUid);
        }

        // Read all of the tag values.
        int i = 0;
        while (prefixReader.hasRemaining()) {
            final long tagNameUid = tagNameUids.get(i);
            final Val tagName = ValSerdeUtil.read(uidLookupDb.getValue(txn, tagNameUid));

            final long tagValueUid = getUid(prefixReader);
            final Val tagValue = ValSerdeUtil.read(uidLookupDb.getValue(txn, tagValueUid));
            final Tag tag = new Tag(tagName.toString(), tagValue);
            tags.add(tag);
            i++;
        }

        return new Session(KeyPrefix.create(tags), start, end);
    }

    private MemorySegment getPrefix(final MemorySegment segment) {
        // Slice off the key.
        return segment.asSlice(0, segment.byteSize() - timeLength);
    }

    private List<Tag> sortTags(final Session session) {
        return session
                .getPrefix()
                .getTags()
                .stream()
                .sorted(Comparator.comparing(Tag::getTagName))
                .toList();
    }

    @Override
    public void write(final Txn txn, final Session session, final Consumer<MemorySegment> consumer) {
        final List<Tag> tags = sortTags(session);

        // Get a UID for the combination of tag names.
        final SegmentWriter tagSetWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR, tags.size() * Integer.BYTES);
        for (final Tag tag : tags) {
            final Val tagName = ValString.create(tag.getTagName());
            putUid(tagSetWriter, ValSerdeUtil.write(tagName, value ->
                    uidLookupDb.put(txn, value, TagsKeySerde::toUid)));
        }

        // Get a UID for the tag combination.
        final long tagSetUid = uidLookupDb.put(txn, tagSetWriter.toSegment(), TagsKeySerde::toUid);

        final SegmentWriter keyWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                Integer.BYTES + (tags.size() * Integer.BYTES) + timeLength);
        putUid(keyWriter, tagSetUid);
        for (final Tag tag : tags) {
            putUid(keyWriter, ValSerdeUtil.write(tag.getTagValue(), value ->
                    uidLookupDb.put(txn, value, TagsKeySerde::toUid)));
        }

        timeSerde.write(keyWriter, session.getStart());
        timeSerde.write(keyWriter, session.getEnd());
        consumer.accept(keyWriter.toSegment());
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final Session session,
                             final Function<Optional<MemorySegment>, R> function) {
        try {
            final List<Tag> tags = sortTags(session);

            // Get a UID for the combination of tag names.
            final SegmentWriter tagSetWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                    tags.size() * Integer.BYTES);
            for (final Tag tag : tags) {
                final Val tagName = ValString.create(tag.getTagName());
                putUid(tagSetWriter, ValSerdeUtil.write(tagName, value -> getUid(txn, value)));
            }

            // Get a UID for the tag combination.
            final long tagSetUid = getUid(txn, tagSetWriter.toSegment());

            final SegmentWriter keyWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                    Integer.BYTES + (tags.size() * Integer.BYTES) + timeLength);
            putUid(keyWriter, tagSetUid);
            for (final Tag tag : tags) {
                putUid(keyWriter, ValSerdeUtil.write(tag.getTagValue(), value -> getUid(txn, value)));
            }

            timeSerde.write(keyWriter, session.getStart());
            timeSerde.write(keyWriter, session.getEnd());
            return function.apply(Optional.of(keyWriter.toSegment()));
        } catch (final KeyNotFoundException e) {
            return function.apply(Optional.empty());
        }
    }

    // The UID of a value already in the lookup table, or KeyNotFoundException if it is not.
    private long getUid(final Txn txn, final MemorySegment value) {
        return uidLookupDb.get(txn, value, optionalUid -> toUid(optionalUid
                .orElseThrow(KeyNotFoundException::new)));
    }

    private static long toUid(final MemorySegment uid) {
        return Segments.getUnsigned(uid, 0, Math.toIntExact(uid.byteSize()));
    }

    @Override
    public boolean usesLookup(final MemorySegment segment) {
        return true;
    }

    @Override
    public UsedLookupsRecorder getUsedLookupsRecorder(final PlanBEnv env) {
        return new UsedLookupsRecorder() {
            final UidLookupRecorder uidLookupRecorder = new UidLookupRecorder(env, uidLookupDb);

            @Override
            public void recordUsed(final LmdbWriter writer, final MemorySegment segment) {
                // Copy the key, in case it is LMDB's own memory in the write transaction.
                final SegmentReader prefixReader = new SegmentReader(Segments.heapCopy(getPrefix(segment)));
                // The first 4 bytes give us a lookup to the tag combination uid.
                final long tagSetUid = getUid(prefixReader);
                uidLookupRecorder.recordUsed(writer, tagSetUid);

                // Copy the tag set, as recording each use is a put, after which LMDB's own memory may change.
                final SegmentReader tagSetReader = new SegmentReader(Segments.heapCopy(
                        uidLookupDb.getValue(writer.getWriteTxn(), tagSetUid)));

                // Remember each tag name used.
                while (tagSetReader.hasRemaining()) {
                    final long tagNameUid = getUid(tagSetReader);
                    uidLookupRecorder.recordUsed(writer, tagNameUid);
                }

                // Remember all the tag values.
                while (prefixReader.hasRemaining()) {
                    final long tagValueUid = getUid(prefixReader);
                    uidLookupRecorder.recordUsed(writer, tagValueUid);
                }

                writer.tryCommit();
            }

            @Override
            public void deleteUnused(final Txn readTxn, final LmdbWriter writer) {
                uidLookupRecorder.deleteUnused(readTxn, writer);
            }
        };
    }

    private void putUid(final SegmentWriter writer, final long uid) {
        writer.writeUnsigned(uid, uidUnsignedBytes.length());
    }

    private long getUid(final SegmentReader reader) {
        return reader.readUnsigned(uidUnsignedBytes.length());
    }

    private static class KeyNotFoundException extends RuntimeException {

    }
}
