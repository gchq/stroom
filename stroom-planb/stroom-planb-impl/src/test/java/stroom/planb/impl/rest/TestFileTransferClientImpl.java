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

package stroom.planb.impl.rest;

import stroom.cluster.api.ClusterConfig;
import stroom.docref.DocRef;
import stroom.planb.impl.data.SnapshotNotFoundException;
import stroom.planb.impl.data.shard.SnapshotRequest;
import stroom.planb.shared.PlanBDoc;
import stroom.task.api.ExecutorProvider;
import stroom.util.time.StroomDuration;

import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import org.glassfish.jersey.client.ClientProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TestFileTransferClientImpl {

    private static final StroomDuration LONG_READ_TIMEOUT = StroomDuration.ofMinutes(7);
    private static final int LONG_READ_TIMEOUT_MS = 7 * 60 * 1_000;

    @Test
    void testStorePartRemotely_synchroniseMerge_setsLongReadTimeout(@TempDir final Path tempDir)
            throws IOException {
        final Invocation.Builder builder = mockBuilder(Status.OK);

        fileTransferClient().storePartRemotely(
                mockWebTarget(builder), fileDescriptor(), part(tempDir), true);

        Mockito.verify(builder).property(ClientProperties.READ_TIMEOUT, LONG_READ_TIMEOUT_MS);
    }

    @Test
    void testStorePartRemotely_noSynchroniseMerge_keepsDefaultReadTimeout(@TempDir final Path tempDir)
            throws IOException {
        final Invocation.Builder builder = mockBuilder(Status.OK);

        fileTransferClient().storePartRemotely(
                mockWebTarget(builder), fileDescriptor(), part(tempDir), false);

        Mockito.verify(builder, Mockito.never()).property(Mockito.eq(ClientProperties.READ_TIMEOUT), Mockito.any());
    }

    @Test
    void testFetchSnapshot_setsLongReadTimeout(@TempDir final Path tempDir) {
        final Invocation.Builder builder = mockBuilder(Status.NOT_FOUND);
        final SnapshotRequest request = new SnapshotRequest(
                DocRef.builder().type(PlanBDoc.TYPE).uuid("TestUuid").name("TestMap").build(),
                System.currentTimeMillis(),
                null);

        assertThatThrownBy(() -> fileTransferClient().fetchSnapshot(mockWebTarget(builder), request, tempDir))
                .isInstanceOf(SnapshotNotFoundException.class);

        Mockito.verify(builder).property(ClientProperties.READ_TIMEOUT, LONG_READ_TIMEOUT_MS);
    }

    private static FileTransferClientImpl fileTransferClient() {
        final ExecutorProvider executorProvider = Mockito.mock(ExecutorProvider.class);
        return new FileTransferClientImpl(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                executorProvider,
                () -> new ClusterConfig(null, null, null, null, null, LONG_READ_TIMEOUT));
    }

    private static FileDescriptor fileDescriptor() {
        return new FileDescriptor(System.currentTimeMillis(), 1, "hash");
    }

    private static Path part(final Path tempDir) throws IOException {
        final Path path = tempDir.resolve("part.zip");
        Files.writeString(path, "part");
        return path;
    }

    private static WebTarget mockWebTarget(final Invocation.Builder builder) {
        final WebTarget webTarget = Mockito.mock(WebTarget.class);
        Mockito.when(webTarget.request())
                .thenReturn(builder);
        Mockito.when(webTarget.request(Mockito.any(MediaType.class)))
                .thenReturn(builder);
        Mockito.when(webTarget.request(Mockito.any(String.class)))
                .thenReturn(builder);
        return webTarget;
    }

    private static Invocation.Builder mockBuilder(final Status status) {
        final Invocation.Builder builder = Mockito.mock(Invocation.Builder.class);
        Mockito.when(builder.property(Mockito.anyString(), Mockito.any()))
                .thenReturn(builder);
        Mockito.when(builder.header(Mockito.anyString(), Mockito.any()))
                .thenReturn(builder);

        final Response response = Mockito.mock(Response.class);
        Mockito.when(response.getStatus())
                .thenReturn(status.getStatusCode());
        Mockito.when(response.getStatusInfo())
                .thenReturn(status);
        Mockito.when(builder.post(Mockito.any(Entity.class)))
                .thenReturn(response);
        return builder;
    }
}
