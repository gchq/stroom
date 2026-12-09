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

package stroom.data.store.impl.fs.s3v1;

import stroom.data.shared.StreamTypeNames;
import stroom.data.store.impl.DataVolumeService;
import stroom.data.store.impl.fs.shared.DataVolume;
import stroom.meta.api.AttributeMap;
import stroom.meta.api.MetaService;
import stroom.meta.shared.Meta;
import stroom.meta.shared.MetaFields;
import stroom.meta.shared.Status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TestS3Target {

    @Mock
    private MetaService metaService;
    @Mock
    private DataVolumeService dataVolumeService;
    @Mock
    private S3StreamStore s3StreamStore;
    @Mock
    private DataVolume dataVolume;
    @TempDir
    private Path tempDir;

    @Test
    void testCloseUnlocksWithAttributes() {
        final Meta meta = createMeta();
        final S3Target target = new S3Target(
                metaService, dataVolumeService, s3StreamStore, tempDir, dataVolume, meta);
        target.getAttributes().put(MetaFields.REC_READ.getFldName(), "10");

        target.close();

        final ArgumentCaptor<AttributeMap> captor = ArgumentCaptor.forClass(AttributeMap.class);
        verify(metaService).updateStatus(eq(meta), eq(Status.LOCKED), eq(Status.UNLOCKED), captor.capture());
        assertThat(captor.getValue().get(MetaFields.REC_READ.getFldName()))
                .isEqualTo("10");
        assertThat(captor.getValue().get(MetaFields.RAW_SIZE.getFldName()))
                .isEqualTo("0");
        assertThat(captor.getValue().get(MetaFields.FILE_SIZE.getFldName()))
                .isEqualTo("0");
    }

    @Test
    void testCloseFailsWhenUnlockFails() {
        final Meta meta = createMeta();
        when(metaService.updateStatus(any(), any(), any(), any()))
                .thenThrow(new RuntimeException("Unlock failed"));
        final S3Target target = new S3Target(
                metaService, dataVolumeService, s3StreamStore, tempDir, dataVolume, meta);

        assertThatThrownBy(target::close)
                .hasMessage("Unlock failed");
    }

    private Meta createMeta() {
        return Meta.builder()
                .id(123L)
                .feedName("TEST_FEED")
                .typeName(StreamTypeNames.RAW_EVENTS)
                .status(Status.LOCKED)
                .build();
    }
}
