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

package stroom.document.asset.impl;

import stroom.docref.DocRef;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.shared.ExplorerNode;
import stroom.resource.api.ResourceStore;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.entityevent.EntityEventBus;
import stroom.util.io.ByteSize;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResourceKey;
import stroom.util.shared.UserRef;
import stroom.visualisation.shared.VisualisationDoc;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/// Tests the checks made on the paths of assets.
@ExtendWith(MockitoExtension.class)
class TestDocumentAssetService {

    private static final String USER_UUID = "user-uuid";
    private static final String DOC_UUID = "doc-uuid";
    private static final String UNSAFE_PATH = "/../a.txt";
    private static final ResourceKey RESOURCE_KEY = new ResourceKey("key", "a.txt");

    @Mock
    private DocumentAssetDao dao;
    @Mock
    private ResourceStore resourceStore;
    @Mock
    private SecurityContext securityContext;
    @Mock
    private EntityEventBus entityEventBus;
    @Mock
    private ExplorerNodeService explorerNodeService;

    private DocumentAssetConfig config = new DocumentAssetConfig();
    private DocumentAssetService service;

    @BeforeEach
    void setUp() {
        lenient().when(securityContext.hasDocumentPermission(any(), eq(DocumentPermission.EDIT)))
                .thenReturn(true);
        lenient().when(securityContext.getUserRef())
                .thenReturn(UserRef.builder().uuid(USER_UUID).build());
        service = new DocumentAssetService(
                dao,
                resourceStore,
                securityContext,
                entityEventBus,
                () -> explorerNodeService,
                () -> config);
        givenDoc(DOC_UUID, "My vis");
    }

    /// Ordinary paths, as sent by the UI, are passed on unchanged.
    @Test
    void testSafePaths(@TempDir final Path tempDir) throws IOException {
        final Path upload = Files.writeString(tempDir.resolve("upload"), "content");
        when(resourceStore.getTempFile(RESOURCE_KEY)).thenReturn(upload);

        service.updateNewFolder(DOC_UUID, "/css");
        service.updateNewFile(DOC_UUID, "/css/main.css");
        // The UI sends items at the root without a leading slash
        service.updateNewFile(DOC_UUID, "index.html");
        service.updateNewUploadedFile(DOC_UUID, "/image.png", RESOURCE_KEY);
        service.updateRename(DOC_UUID, "/css", "/style", true);

        verify(dao).updateNewFolder(USER_UUID, DOC_UUID, "/css");
        verify(dao).updateNewFile(USER_UUID, DOC_UUID, "/css/main.css");
        verify(dao).updateNewFile(USER_UUID, DOC_UUID, "index.html");
        verify(dao).updateNewUploadedFile(eq(USER_UUID), eq(DOC_UUID), eq("/image.png"), any());
        verify(dao).updateRename(USER_UUID, DOC_UUID, "/css", "/style", true);
    }

    /// Nothing is stored for a path that could lead outside the document's assets.
    @ParameterizedTest
    @ValueSource(strings = {"/../a.txt", "../a.txt", "/css/../../a.txt", "//etc/a.txt", "/..", "/", ""})
    void testUnsafePathsAreRefused(final String path) {
        assertThatThrownBy(() -> service.updateNewFolder(DOC_UUID, path))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateNewFile(DOC_UUID, path))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateNewUploadedFile(DOC_UUID, path, RESOURCE_KEY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateRename(DOC_UUID, "/a.txt", path, false))
                .isInstanceOf(IllegalArgumentException.class);

        Mockito.verifyNoInteractions(dao);
    }

    /// Only a folder's path can end with a slash.
    @Test
    void testTrailingSlashIsOnlyForFolders() throws IOException {
        final String path = "/css/";

        assertThatThrownBy(() -> service.updateNewFile(DOC_UUID, path))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateNewUploadedFile(DOC_UUID, path, RESOURCE_KEY))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.updateRename(DOC_UUID, "/a.txt", path, false))
                .isInstanceOf(IllegalArgumentException.class);
        Mockito.verifyNoInteractions(dao);

        service.updateNewFolder(DOC_UUID, path);
        service.updateRename(DOC_UUID, "/style", path, true);

        verify(dao).updateNewFolder(USER_UUID, DOC_UUID, path);
        verify(dao).updateRename(USER_UUID, DOC_UUID, "/style", path, true);
    }

    /// An asset already stored with an unsafe path can still be deleted, or renamed to a safe one.
    @Test
    void testUnsafePathCanBeRemoved() throws IOException {
        service.updateDelete(DOC_UUID, UNSAFE_PATH, false);
        service.updateRename(DOC_UUID, UNSAFE_PATH, "/a.txt", false);

        verify(dao).updateDelete(USER_UUID, DOC_UUID, UNSAFE_PATH, false);
        verify(dao).updateRename(USER_UUID, DOC_UUID, UNSAFE_PATH, "/a.txt", false);
    }

    /// The temporary file is removed whether or not the upload is stored.
    @Test
    void testUploadedFileIsAlwaysRemoved(@TempDir final Path tempDir) throws IOException {
        final Path upload = Files.writeString(tempDir.resolve("upload"), "content");
        lenient().when(resourceStore.getTempFile(RESOURCE_KEY)).thenReturn(upload);

        assertThatThrownBy(() -> service.updateNewUploadedFile(DOC_UUID, UNSAFE_PATH, RESOURCE_KEY))
                .isInstanceOf(IllegalArgumentException.class);
        verify(resourceStore).deleteTempFile(RESOURCE_KEY);

        Mockito.doThrow(new IOException("Storing failed"))
                .when(dao).updateNewUploadedFile(any(), any(), any(), any());
        assertThatThrownBy(() -> service.updateNewUploadedFile(DOC_UUID, "/a.txt", RESOURCE_KEY))
                .hasMessage("Storing failed");
        verify(resourceStore, Mockito.times(2)).deleteTempFile(RESOURCE_KEY);

        Mockito.doNothing()
                .when(dao).updateNewUploadedFile(any(), any(), any(), any());
        service.updateNewUploadedFile(DOC_UUID, "/a.txt", RESOURCE_KEY);
        verify(resourceStore, Mockito.times(3)).deleteTempFile(RESOURCE_KEY);

        when(resourceStore.getTempFile(RESOURCE_KEY)).thenReturn(null);
        assertThatThrownBy(() -> service.updateNewUploadedFile(DOC_UUID, "/a.txt", RESOURCE_KEY))
                .hasMessage("The uploaded file does not exist");
        verify(resourceStore, Mockito.times(4)).deleteTempFile(RESOURCE_KEY);

        when(securityContext.hasDocumentPermission(any(), eq(DocumentPermission.EDIT)))
                .thenReturn(false);
        assertThatThrownBy(() -> service.updateNewUploadedFile(DOC_UUID, "/a.txt", RESOURCE_KEY))
                .isInstanceOf(PermissionException.class);
        verify(resourceStore, Mockito.times(5)).deleteTempFile(RESOURCE_KEY);
    }

    /// Saving fires an event, including the document's name, so that every node clears its cached assets.
    @Test
    void testSaveFiresEvent() throws IOException {
        service.saveDraftToLive(DOC_UUID);

        final ArgumentCaptor<EntityEvent> eventCaptor = ArgumentCaptor.forClass(EntityEvent.class);
        verify(entityEventBus).fire(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getAction()).isEqualTo(EntityAction.UPDATE);
        assertThat(eventCaptor.getValue().getDocRef().getUuid()).isEqualTo(DOC_UUID);
        assertThat(eventCaptor.getValue().getDocRef().getName()).isEqualTo("My vis");
    }

    /// Save As changes the assets of the destination, not the source.
    @Test
    void testSaveAsFiresEventForDestination() throws IOException {
        when(securityContext.hasDocumentPermission(any(), eq(DocumentPermission.VIEW))).thenReturn(true);
        givenDoc("other-uuid", "Other vis");

        service.saveAs(DOC_UUID, "other-uuid", null, null);

        final ArgumentCaptor<EntityEvent> eventCaptor = ArgumentCaptor.forClass(EntityEvent.class);
        verify(entityEventBus).fire(eventCaptor.capture());
        assertThat(eventCaptor.getValue().getDocRef().getUuid()).isEqualTo("other-uuid");
    }

    /// The assets have been saved by the time the event is fired, so its failure isn't an error for the user.
    @Test
    void testSaveSucceedsIfEventFails() throws IOException {
        Mockito.doThrow(new RuntimeException("Not sent")).when(entityEventBus).fire(any(EntityEvent.class));

        service.saveDraftToLive(DOC_UUID);

        verify(dao).saveDraftToLive(USER_UUID, DOC_UUID);
    }

    /// The temporary file is removed when the upload is refused for being too large.
    @Test
    void testUploadThatIsTooLarge(@TempDir final Path tempDir) throws IOException {
        final Path upload = Files.writeString(tempDir.resolve("upload"), "content");
        when(resourceStore.getTempFile(RESOURCE_KEY)).thenReturn(upload);
        config = Mockito.mock(DocumentAssetConfig.class);
        when(config.getMaxUploadSize()).thenReturn(ByteSize.ofBytes(3));

        assertThatThrownBy(() -> service.updateNewUploadedFile(DOC_UUID, "/a.txt", RESOURCE_KEY))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("larger than the maximum");

        Mockito.verifyNoInteractions(dao);
        verify(resourceStore).deleteTempFile(RESOURCE_KEY);
    }

    /// Permission is checked before the path.
    @Test
    void testPermissionIsCheckedFirst() {
        when(securityContext.hasDocumentPermission(any(), eq(DocumentPermission.EDIT)))
                .thenReturn(false);

        assertThatThrownBy(() -> service.updateNewFile(DOC_UUID, UNSAFE_PATH))
                .isInstanceOf(PermissionException.class);

        Mockito.verifyNoInteractions(dao);
    }

    private void givenDoc(final String uuid, final String name) {
        lenient().when(explorerNodeService.getNodeByUuid(uuid))
                .thenReturn(Optional.of(ExplorerNode.builder()
                        .docRef(new DocRef(VisualisationDoc.TYPE, uuid, name))
                        .build()));
    }
}
