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

package stroom.pipeline.refdata.store.offheapstore.serdes;

import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.FastInfosetValue;
import stroom.pipeline.refdata.store.StagingValue;
import stroom.pipeline.refdata.store.StagingValueImpl;
import stroom.pipeline.refdata.store.StagingValueOutputStream;
import stroom.pipeline.refdata.store.ValueStoreHashAlgorithm;
import stroom.pipeline.refdata.store.XxHashValueStoreHashAlgorithm;

import com.google.inject.TypeLiteral;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class TestStagingValueSerde extends AbstractSerdeTest<StagingValue, StagingValueSerde> {

    private final ValueStoreHashAlgorithm valueStoreHashAlgorithm = new XxHashValueStoreHashAlgorithm();


    @Test
    void testSerDeSer() throws IOException {
        final StagingValueOutputStream stagingValueOutputStream = buildStagingValueOutputStream(
                FastInfosetValue.TYPE_ID);

        final MemorySegment byteBuffer = serialize(stagingValueOutputStream);

        final StagingValue output = deserialize(byteBuffer);

        // We serialise from a StagingValueOutputStream then out to a StagingValueImpl
        assertThat(output)
                .isInstanceOf(StagingValueImpl.class);

        assertThat(output.getTypeId())
                .isEqualTo(stagingValueOutputStream.getTypeId());
        assertThat(output.getValueHashCode())
                .isEqualTo(stagingValueOutputStream.getValueHashCode());
        assertThat(Segments.contentEquals(output.getFullBytes(), stagingValueOutputStream.getFullBytes()))
                .isTrue();
        assertThat(Segments.contentEquals(output.getValueBytes(), stagingValueOutputStream.getValueBytes()))
                .isTrue();
    }

    private StagingValueOutputStream buildStagingValueOutputStream(final byte typeId) throws IOException {
        final byte[] valueBytes = {0, 1, 2, 3, 4};
        final StagingValueOutputStream stagingValueOutputStream = new StagingValueOutputStream(
                valueStoreHashAlgorithm);

        stagingValueOutputStream.write(valueBytes);
        stagingValueOutputStream.setTypeId(typeId);
        return stagingValueOutputStream;
    }

    @Test
    void testTypeIdExtraction() throws IOException {
        final StagingValue stagingValueOutputStream = buildStagingValueOutputStream(
                FastInfosetValue.TYPE_ID);
        doExtractionTest(stagingValueOutputStream, StagingValueSerde::extractTypeId, StagingValue::getTypeId);
    }

    @Test
    void testValueHashExtraction() throws IOException {
        final StagingValue stagingValueOutputStream = buildStagingValueOutputStream(
                FastInfosetValue.TYPE_ID);
        doExtractionTest(stagingValueOutputStream, StagingValueSerde::extractValueHash, StagingValue::getValueHashCode);
    }

    @Override
    TypeLiteral<StagingValueSerde> getSerdeType() {
        return new TypeLiteral<StagingValueSerde>(){};
    }

    @Override
    Supplier<StagingValueSerde> getSerdeSupplier() {
        return StagingValueSerde::new;
    }
}
