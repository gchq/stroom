/*
 * Copyright 2018 Crown Copyright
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

package stroom.pipeline.refdata.store.offheapstore.serdes;

import stroom.bytebuffer.ByteBufferUtils;
import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.offheapstore.KeyValueStoreKey;
import stroom.pipeline.refdata.store.offheapstore.UID;

import com.esotericsoftware.kryo.io.ByteBufferInputStream;
import com.esotericsoftware.kryo.io.ByteBufferOutputStream;
import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;
import com.google.inject.TypeLiteral;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

import static org.assertj.core.api.Assertions.assertThat;

class TestKeyValueStoreKeySerde extends AbstractSerdeTest<KeyValueStoreKey, KeyValueStoreKeySerde> {

    private static final Logger LOGGER = LoggerFactory.getLogger(TestKeyValueStoreKeySerde.class);

    @Test
    void serializeDeserialize() {
        final UID uid = UID.ofBytes(0, 1, 2, 3);
        final KeyValueStoreKey keyValueStoreKey = new KeyValueStoreKey(
                uid,
                "myKey");

        doSerialisationDeserialisationTest(keyValueStoreKey);
    }

    @Test
    void serializeDeserialize_emptyString() {
        final UID uid = UID.ofBytes(0, 1, 2, 3);
        final KeyValueStoreKey keyValueStoreKey = new KeyValueStoreKey(
                uid,
                "");

        doSerialisationDeserialisationTest(keyValueStoreKey);
    }


    @Test
    void testOutput() {

        // verify that we can directly use Output and Input classes to manage our own (de)ser
        final ByteBuffer byteBuffer = ByteBuffer.allocate(20);
        LOGGER.info("{}", ByteBufferUtils.byteBufferInfo(byteBuffer));
        final Output output = new Output(new ByteBufferOutputStream(byteBuffer));
        LOGGER.info("{}", ByteBufferUtils.byteBufferInfo(byteBuffer));
        output.writeString("MyTestString");
        output.flush();
        LOGGER.info("{}", ByteBufferUtils.byteBufferInfo(byteBuffer));
        output.writeInt(1, true);
        output.flush();
        LOGGER.info("{}", ByteBufferUtils.byteBufferInfo(byteBuffer));
        byteBuffer.flip();
        LOGGER.info("{}", ByteBufferUtils.byteBufferInfo(byteBuffer));

        final Input input = new Input(new ByteBufferInputStream(byteBuffer));
        final String str = input.readString();
        final int i = input.readInt(true);
        assertThat(str).isEqualTo("MyTestString");
        assertThat(i).isEqualTo(1);
    }

    @Test
    void testSerialiseWithoutKeyPart() {
        final UID uid = UID.ofBytes(0, 1, 2, 3);
        final KeyValueStoreKey keyValueStoreKey1 = new KeyValueStoreKey(uid, "key1");
        final KeyValueStoreKey keyValueStoreKey2 = new KeyValueStoreKey(uid, "key2");


        final KeyValueStoreKeySerde keyValueStoreKeySerde = new KeyValueStoreKeySerde();

        final MemorySegment keyValueStoreKeyBuffer1 = keyValueStoreKeySerde.serializeWithoutKeyPart(
                Segments.HEAP_ALLOCATOR, keyValueStoreKey1);
        final MemorySegment keyValueStoreKeyBuffer2 = keyValueStoreKeySerde.serializeWithoutKeyPart(
                Segments.HEAP_ALLOCATOR, keyValueStoreKey2);

        LOGGER.info("keyValueStoreKeyBuffer1 {}", Segments.info(keyValueStoreKeyBuffer1));
        LOGGER.info("keyValueStoreKeyBuffer2 {}", Segments.info(keyValueStoreKeyBuffer2));

        assertThat(Segments.contentEquals(keyValueStoreKeyBuffer2, keyValueStoreKeyBuffer1))
                .isTrue();

        final MemorySegment keyValueStoreKeyBuffer3 = keyValueStoreKeySerde.write(
                Segments.HEAP_ALLOCATOR, keyValueStoreKey1);

        LOGGER.info("keyValueStoreKeyBuffer3 {}", Segments.info(keyValueStoreKeyBuffer3));

        assertThat(Segments.contentEquals(keyValueStoreKeyBuffer3, keyValueStoreKeyBuffer1))
                .isFalse();
        // Without the key part it is the start of the full key, so it can be a prefix in a range
        assertThat(Segments.startsWith(keyValueStoreKeyBuffer3, keyValueStoreKeyBuffer1))
                .isTrue();
    }

    @Test
    void testCopyWithNewUid() {
        final UID uid1 = UID.ofBytes(0, 1, 2, 3);
        final KeyValueStoreKey keyValueStoreKey = new KeyValueStoreKey(
                uid1,
                "myKey");

        final UID uid2 = UID.ofBytes(4, 5, 6, 7);

        final MemorySegment sourceBuffer = serialize(keyValueStoreKey);

        final MemorySegment destBuffer = KeyValueStoreKeySerde.copyWithNewUid(
                sourceBuffer, Segments.HEAP_ALLOCATOR, uid2);

        final KeyValueStoreKey keyValueStoreKey2 = deserialize(destBuffer);
        // The source is unchanged
        assertThat(deserialize(sourceBuffer))
                .isEqualTo(keyValueStoreKey);

        assertThat(keyValueStoreKey2.getKey())
                .isEqualTo(keyValueStoreKey.getKey());
        assertThat(keyValueStoreKey2.getMapUid())
                .isEqualTo(uid2);
    }

    @Override
    TypeLiteral<KeyValueStoreKeySerde> getSerdeType() {
        return new TypeLiteral<KeyValueStoreKeySerde>(){};
    }
}
