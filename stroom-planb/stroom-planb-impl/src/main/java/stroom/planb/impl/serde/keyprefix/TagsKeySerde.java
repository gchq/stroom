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

package stroom.planb.impl.serde.keyprefix;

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
import stroom.planb.impl.serde.val.ValSerdeUtil;
import stroom.query.language.functions.Val;
import stroom.query.language.functions.ValString;

import org.lmdbjava.Txn;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;

public class TagsKeySerde implements KeyPrefixSerde {

    private final UnsignedBytes uidUnsignedBytes = UnsignedBytesInstances.FOUR;

    private final UidLookupDb uidLookupDb;

    public TagsKeySerde(final UidLookupDb uidLookupDb) {
        this.uidLookupDb = uidLookupDb;
    }

    @Override
    public KeyPrefix read(final Txn txn, final MemorySegment segment) {
        final SegmentReader reader = new SegmentReader(segment);
        final List<Tag> tags = new ArrayList<>();
        // The first 4 bytes gives us a lookup to the tag combination uid.
        final long tagSetUid = getUid(reader);
        final SegmentReader tagSetReader = new SegmentReader(uidLookupDb.getValue(txn, tagSetUid));

        // Decompose the tag combination down into tag names.
        final List<Long> tagNameUids = new ArrayList<>();
        while (tagSetReader.hasRemaining()) {
            final long tagNameUid = getUid(tagSetReader);
            tagNameUids.add(tagNameUid);
        }

        // Read all the tag values.
        int i = 0;
        while (reader.hasRemaining()) {
            final long tagNameUid = tagNameUids.get(i);
            final Val tagName = ValSerdeUtil.read(uidLookupDb.getValue(txn, tagNameUid));

            final long tagValueUid = getUid(reader);
            final Val tagValue = ValSerdeUtil.read(uidLookupDb.getValue(txn, tagValueUid));
            final Tag tag = new Tag(tagName.toString(), tagValue);
            tags.add(tag);
            i++;
        }

        return KeyPrefix.create(tags);
    }

    private List<Tag> sortTags(final KeyPrefix key) {
        return key
                .getTags()
                .stream()
                .sorted(Comparator.comparing(Tag::getTagName))
                .toList();
    }

    @Override
    public void write(final Txn txn, final KeyPrefix key, final Consumer<MemorySegment> consumer) {
        final List<Tag> tags = sortTags(key);

        // Get a UID for the combination of tag names.
        final SegmentWriter tagSetWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR, tags.size() * Integer.BYTES);
        for (final Tag tag : tags) {
            final Val tagName = ValString.create(tag.getTagName());
            ValSerdeUtil.write(tagName, value -> {
                uidLookupDb.put(txn, value, uid -> {
                    putUid(tagSetWriter, toUid(uid));
                    return null;
                });
                return null;
            });
        }

        // Get a UID for the tag combination.
        final long tagSetUid = uidLookupDb.put(txn, tagSetWriter.toSegment(), TagsKeySerde::toUid);

        final SegmentWriter keyWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                Integer.BYTES + (tags.size() * Integer.BYTES));
        putUid(keyWriter, tagSetUid);
        for (final Tag tag : tags) {
            final Val tagValue = tag.getTagValue();
            ValSerdeUtil.write(tagValue, value -> {
                uidLookupDb.put(txn, value, uid -> {
                    putUid(keyWriter, toUid(uid));
                    return null;
                });
                return null;
            });
        }

        consumer.accept(keyWriter.toSegment());
    }

    @Override
    public <R> R toKeyForGet(final Txn txn,
                             final KeyPrefix key,
                             final Function<Optional<MemorySegment>, R> function) {
        try {
            final List<Tag> tags = sortTags(key);

            // Get a UID for the combination of tag names.
            final SegmentWriter tagSetWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                    tags.size() * Integer.BYTES);
            for (final Tag tag : tags) {
                final Val tagName = ValString.create(tag.getTagName());
                putUid(tagSetWriter, getExistingUid(txn, tagName));
            }

            // Get a UID for the tag combination.
            final long tagSetUid = uidLookupDb.get(txn, tagSetWriter.toSegment(), optionalUid ->
                    toUid(optionalUid.orElseThrow(KeyNotFoundException::new)));

            final SegmentWriter keyWriter = new SegmentWriter(Segments.HEAP_ALLOCATOR,
                    Integer.BYTES + (tags.size() * Integer.BYTES));
            putUid(keyWriter, tagSetUid);
            for (final Tag tag : tags) {
                putUid(keyWriter, getExistingUid(txn, tag.getTagValue()));
            }

            return function.apply(Optional.of(keyWriter.toSegment()));
        } catch (final KeyNotFoundException e) {
            return function.apply(Optional.empty());
        }
    }

    private long getExistingUid(final Txn txn, final Val val) {
        return ValSerdeUtil.write(val, value ->
                uidLookupDb.get(txn, value, optionalUid ->
                        toUid(optionalUid.orElseThrow(KeyNotFoundException::new))));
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
                // Copy the key first: recording puts in the write txn, which would end the life of
                // LMDB's own memory.
                final SegmentReader reader = new SegmentReader(Segments.heapCopy(segment));

                // The first 4 bytes gives us a lookup to the tag combination uid.
                final long tagSetUid = getUid(reader);
                uidLookupRecorder.recordUsed(writer, tagSetUid);

                final SegmentReader tagSetReader = new SegmentReader(
                        Segments.heapCopy(uidLookupDb.getValue(writer.getWriteTxn(), tagSetUid)));

                // Remember each tag name used.
                while (tagSetReader.hasRemaining()) {
                    final long tagNameUid = getUid(tagSetReader);
                    uidLookupRecorder.recordUsed(writer, tagNameUid);
                }

                // Remember all the tag values.
                while (reader.hasRemaining()) {
                    final long tagValueUid = getUid(reader);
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

    private static long toUid(final MemorySegment uid) {
        return Segments.getUnsigned(uid, 0, Math.toIntExact(uid.byteSize()));
    }

    private static class KeyNotFoundException extends RuntimeException {

    }
}
