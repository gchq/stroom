/*
 * Copyright 2016 Crown Copyright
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

import stroom.lmdb.segment.SegmentSerde;
import stroom.lmdb.segment.Segments;

import com.google.inject.TypeLiteral;
import org.junit.jupiter.api.BeforeEach;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.InvocationTargetException;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Make sure T implements equals as {@link AbstractSerdeTest#doSerialisationDeserialisationTest(Object)} will do an
 * equality check. If your serde doesn't have a no-args constructor then implement
 * {@link AbstractSerdeTest#getSerdeSupplier()}.
 *
 * @param <T> The type of the object being (de-)serialised.
 * @param <S> The type of the serde.
 */
abstract class AbstractSerdeTest<T, S extends SegmentSerde<T>> {

    private static final Logger LOGGER = LoggerFactory.getLogger(AbstractSerdeTest.class);

    private S serde = null;

    @BeforeEach
    void before() {
        // serde is kept for the life of the test
        serde = null;
    }

    /**
     * Assumes a no-arg ctor, override if serde doesn't have one.
     */
    Supplier<S> getSerdeSupplier() {
        return () -> {
            try {
                return (S) getSerdeType().getRawType().getConstructor().newInstance();
            } catch (final NoSuchMethodException
                           | InvocationTargetException
                           | InstantiationException
                           | IllegalAccessException e) {
                throw new RuntimeException(e);
            }
        };
    }

    abstract TypeLiteral<S> getSerdeType();

    S getSerde() {
        // serde is kept for the life of the test
        if (serde == null) {
            serde = getSerdeSupplier().get();
        }
        return serde;
    }

    /**
     * Writes the object into native memory, as LMDB's memory is, that the garbage collector frees.
     */
    MemorySegment serialize(final T object) {
        return getSerde().write(Arena.ofAuto(), object);
    }

    T deserialize(final MemorySegment segment) {
        return getSerde().read(segment);
    }

    void doSegmentModificationTest(final T inputObject,
                                   final T expectedOutputObject,
                                   final BiConsumer<S, MemorySegment> segmentModifier) {
        doSegmentModificationTest(inputObject, expectedOutputObject, this::getSerde, segmentModifier);
    }

    void doSegmentModificationTest(final T inputObject,
                                   final T expectedOutputObject,
                                   final Supplier<S> serdeSupplier,
                                   final BiConsumer<S, MemorySegment> segmentModifier) {

        // use two serde instances to be sure ser and de-ser are independent
        final S serde1 = serdeSupplier.get();
        final S serde2 = serdeSupplier.get();

        final MemorySegment segment = serde1.write(Arena.ofAuto(), inputObject);

        // modify the segment
        segmentModifier.accept(serde1, segment);

        final T outputObject = serde2.read(segment);

        LOGGER.debug("inputObject [{}]", inputObject);
        LOGGER.debug("expectedOutputObject [{}]", expectedOutputObject);
        LOGGER.debug("outputObject [{}]", outputObject);

        assertThat(outputObject).isEqualTo(expectedOutputObject);

        // re-run the read to ensure reading leaves the segment as it was
        final T outputObject2 = serde2.read(segment);
        assertThat(outputObject2).isEqualTo(expectedOutputObject);
    }

    T doSerialisationDeserialisationTest(final T object) {
        return doSerialisationDeserialisationTest(object, this::getSerde);
    }

    T doSerialisationDeserialisationTest(final T object,
                                         final Supplier<? extends SegmentSerde<T>> serdeSupplier) {
        // use two serde instances to be sure ser and de-ser are independent
        final SegmentSerde<T> serde1 = serdeSupplier.get();
        final SegmentSerde<T> serde2 = serdeSupplier.get();

        final MemorySegment segment = serde1.write(Arena.ofAuto(), object);

        LOGGER.debug(Segments.info(segment));

        final T object2 = serde2.read(segment);

        LOGGER.debug("Object   [{}]", object);
        LOGGER.debug("Object 2 [{}]", object2);

        assertThat(object2).isEqualTo(object);

        final T object3 = serde2.read(segment);

        // re-run the read to ensure reading leaves the segment as it was
        assertThat(object3).isEqualTo(object);

        // ensure hashcode work across ser-deser
        assertThat(object.hashCode()).isEqualTo(object2.hashCode());
        assertThat(object.hashCode()).isEqualTo(object3.hashCode());

        // The heap gets the same bytes as native memory, and they read back the same
        final MemorySegment heapSegment = serde1.write(Segments.HEAP_ALLOCATOR, object);
        assertThat(Segments.contentEquals(heapSegment, segment))
                .isTrue();
        assertThat(serde2.read(heapSegment))
                .isEqualTo(object);

        return object2;
    }


    /**
     * Used for testing the extraction of a single value from part of the serialised form.
     *
     * @param object            The object to be serialised
     * @param extractionFunc    The extraction method on the serde to use
     * @param expectedValueFunc The method on the object that gets the value being tested
     */
    <V> void doExtractionTest(final T object,
                              final Function<MemorySegment, V> extractionFunc,
                              final Function<T, V> expectedValueFunc) {
        final MemorySegment segment = serialize(object);
        final MemorySegment segmentCopy = Segments.heapCopy(segment);

        final V actualExtractedValue = extractionFunc.apply(segment);

        assertThat(actualExtractedValue).isEqualTo(expectedValueFunc.apply(object));

        // ensure the segment has not been mutated in the process
        assertThat(Segments.contentEquals(segment, segmentCopy))
                .isTrue();
    }
}
