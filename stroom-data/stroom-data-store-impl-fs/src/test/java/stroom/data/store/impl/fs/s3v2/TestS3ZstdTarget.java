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

package stroom.data.store.impl.fs.s3v2;

import stroom.aws.s3.client.S3MetaKeysMapper;
import stroom.aws.s3.impl.S3Manager;
import stroom.bytebuffer.ByteBufferPoolConfig;
import stroom.data.shared.StreamTypeNames;
import stroom.data.store.api.OutputStreamProvider;
import stroom.data.store.impl.fs.FsVolumeConfig;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.Status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TestS3ZstdTarget {

    private static final byte[] DATA = "some data".getBytes(StandardCharsets.UTF_8);

    @Mock
    private MetaService metaService;
    @Mock
    private S3ZstdStreamStore s3ZstdStreamStore;
    @Mock
    private ZstdDictionaryService zstdDictionaryService;
    @Mock
    private S3Manager s3Manager;
    @Mock
    private S3MetaKeysMapper s3MetaKeysMapper;
    @Mock
    private DataVolume dataVolume;
    @TempDir
    private Path tempDir;

    private Meta meta;

    @BeforeEach
    void setup() {
        meta = Meta.builder()
                .id(123L)
                .feedName("TEST_FEED")
                .typeName(StreamTypeNames.EVENTS)
                .status(Status.LOCKED)
                .build();
        when(s3Manager.getRegion())
                .thenReturn("eu-west-2");
        when(s3Manager.createBucketName(meta, S3ZstdStreamStore.TIME_BASIS))
                .thenReturn("test-bucket");
        when(s3ZstdStreamStore.getZstdDictionaryService())
                .thenReturn(zstdDictionaryService);
    }

    @Test
    void testCloseUnlocksWithAttributes() throws IOException {
        final S3ZstdTarget target = createTarget();
        target.getAttributes().put(MetaFields.REC_READ.getFldName(), "10");
        try (final OutputStreamProvider outputStreamProvider = target.next()) {
            outputStreamProvider.get().write(DATA);
        }

        target.close();

        final ArgumentCaptor<AttributeMap> captor = ArgumentCaptor.forClass(AttributeMap.class);
        verify(metaService).updateStatus(eq(meta), eq(Status.LOCKED), eq(Status.UNLOCKED), captor.capture());
        assertThat(captor.getValue().get(MetaFields.REC_READ.getFldName()))
                .isEqualTo("10");
        assertThat(captor.getValue().get(MetaFields.RAW_SIZE.getFldName()))
                .isEqualTo(String.valueOf(DATA.length));
        assertThat(captor.getValue().get(MetaFields.FILE_SIZE.getFldName()))
                .isNotNull();
    }

    @Test
    void testCloseUnlocksOnceWithChildStream() throws IOException {
        final S3ZstdTarget target = createTarget();
        try (final OutputStreamProvider outputStreamProvider = target.next()) {
            outputStreamProvider.get().write(DATA);
            outputStreamProvider.get(StreamTypeNames.CONTEXT).write(DATA);
        }

        target.close();

        // Only the root target unlocks the meta, not its child.
        verify(metaService).updateStatus(eq(meta), eq(Status.LOCKED), eq(Status.UNLOCKED), any());
    }

    @Test
    void testCloseFailsWhenUnlockFails() throws IOException {
        when(metaService.updateStatus(any(), any(), any(), any()))
                .thenThrow(new RuntimeException("Unlock failed"));
        final S3ZstdTarget target = createTarget();
        try (final OutputStreamProvider outputStreamProvider = target.next()) {
            outputStreamProvider.get().write(DATA);
        }

        assertThatThrownBy(target::close)
                .hasMessage("Unlock failed");
    }

    private S3ZstdTarget createTarget() {
        return S3ZstdTarget.create(
                metaService,
                s3ZstdStreamStore,
                s3Manager,
                new S3StreamTypeExtensions(FsVolumeConfig::new),
                s3MetaKeysMapper,
                new HeapBufferPool(ByteBufferPoolConfig::new),
                tempDir,
                dataVolume,
                meta);
    }
}
