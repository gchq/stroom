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


import stroom.lmdb.segment.Segments;
import stroom.pipeline.refdata.store.MapDefinition;
import stroom.pipeline.refdata.store.RefStreamDefinition;

import com.google.inject.TypeLiteral;
import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TestMapDefinitionSerde extends AbstractSerdeTest<MapDefinition, MapDefinitionSerde> {

    @Test
    void serialize() {
        final RefStreamDefinition refStreamDefinition = new RefStreamDefinition(
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                123456L);
        final MapDefinition mapDefinition1 = new MapDefinition(refStreamDefinition, "MyMapName");

        doSerialisationDeserialisationTest(mapDefinition1);
    }

    @Test
    void serialize_nullMapName() {
        final RefStreamDefinition refStreamDefinition = new RefStreamDefinition(
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                123456L);
        final MapDefinition mapDefinition = new MapDefinition(refStreamDefinition, null);

        doSerialisationDeserialisationTest(mapDefinition);

    }

    @Test
    void serialize_nullMapName_verifySerialisedForm() {
        final RefStreamDefinitionSerde refStreamDefinitionSerde = new RefStreamDefinitionSerde();
        final MapDefinitionSerde mapDefinitionSerde = new MapDefinitionSerde();

        final RefStreamDefinition refStreamDefinition = new RefStreamDefinition(
                UUID.randomUUID().toString(),
                UUID.randomUUID().toString(),
                123456L);
        final MapDefinition mapDefinition = new MapDefinition(refStreamDefinition, null);

        final MemorySegment refStreamDefBuffer = refStreamDefinitionSerde.write(
                Segments.HEAP_ALLOCATOR, refStreamDefinition);

        final MemorySegment mapDefBuffer = mapDefinitionSerde.write(Segments.HEAP_ALLOCATOR, mapDefinition);

        // With no map name the map definition is just the ref stream definition
        assertThat(Segments.contentEquals(refStreamDefBuffer, mapDefBuffer))
                .isTrue();

        final MapDefinition mapDefinition2 = new MapDefinition(refStreamDefinition, "myMapName");
        final MemorySegment mapDefBuffer2 = mapDefinitionSerde.write(Segments.HEAP_ALLOCATOR, mapDefinition2);

        assertThat(mapDefBuffer2.byteSize()).isGreaterThan(mapDefBuffer.byteSize());
    }

    @Override
    TypeLiteral<MapDefinitionSerde> getSerdeType() {
        return new TypeLiteral<MapDefinitionSerde>(){};
    }
}
