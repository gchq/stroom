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

package stroom.dashboard.impl.visualisation;

import stroom.docref.DocRef;
import stroom.docstore.impl.Serialiser2FactoryImpl;
import stroom.docstore.impl.StoreFactoryImpl;
import stroom.docstore.impl.memory.MemoryPersistence;
import stroom.docstore.shared.DocDataType;
import stroom.document.asset.impl.DocumentAssetConfig;
import stroom.document.asset.impl.DocumentAssetDao;
import stroom.document.asset.impl.DocumentAssetService;
import stroom.importexport.api.ByteArrayImportExportAsset;
import stroom.importexport.api.ImportExportAsset;
import stroom.importexport.api.ImportExportDocument;
import stroom.importexport.shared.ImportSettings;
import stroom.importexport.shared.ImportState;
import stroom.importexport.shared.ImportState.State;
import stroom.resource.api.ResourceStore;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.entityevent.EntityEvent;
import stroom.util.entityevent.EntityEventBus;
import stroom.util.shared.Severity;
import stroom.util.shared.UserRef;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/// Tests importing and copying a visualisation's assets, as a user who isn't an administrator.
@ExtendWith(MockitoExtension.class)
class TestVisualisationStoreImpl {

    @Mock
    private DocumentAssetDao dao;
    @Mock
    private ResourceStore resourceStore;
    @Mock
    private SecurityContext securityContext;
    @Mock
    private EntityEventBus entityEventBus;

    private VisualisationStoreImpl store;
    private DocRef docRef;

    /// Creates a visualisation that has an asset and that the user can edit.
    @BeforeEach
    void setUp() throws IOException {
        lenient().when(securityContext.getUserRef())
                .thenReturn(UserRef.builder().uuid("user-uuid").subjectId("user").build());
        store = createStore();
        docRef = store.createDocument("My vis");
        allow(DocumentPermission.VIEW, true);
        allow(DocumentPermission.EDIT, true);
        lenient().when(dao.getAssetsForExport(docRef.getUuid()))
                .thenReturn(List.of(createAsset("/a.txt", "old"), createAsset("/empty/", null)));
    }

    /// The user hasn't confirmed the import yet, so a preview must not change anything.
    @Test
    void testPreviewDoesNotChangeAssets() throws IOException {
        final ImportState importState = importDoc(store, ImportSettings.createConfirmation(), false,
                createAsset("/a.txt", "new"), createAsset("/empty", null));

        verifyNotImported();
        assertThat(importState.getUpdatedFieldList()).containsExactly("assets");
        assertThat(importState.getState()).isEqualTo(State.UPDATE);
    }

    @Test
    void testPreviewWithSameAssets() throws IOException {
        final ImportState importState = importDoc(store, ImportSettings.createConfirmation(), false,
                createAsset("/empty", null), createAsset("/a.txt", "old"));

        verifyNotImported();
        assertThat(importState.getUpdatedFieldList()).isEmpty();
        assertThat(importState.getState()).isEqualTo(State.EQUAL);
    }

    @Test
    void testConfirmedImport() throws IOException {
        importDoc(store, ImportSettings.actionConfirmation(), true, createAsset("/a.txt", "new"));

        verify(dao).setAssetsFromImport(eq(docRef.getUuid()), any());
        verify(entityEventBus).fire(any(EntityEvent.class));
    }

    @Test
    void testUnselectedImport() throws IOException {
        importDoc(store, ImportSettings.actionConfirmation(), false, createAsset("/a.txt", "new"));

        verifyNotImported();
    }

    /// The assets are left alone if the document can't be imported.
    @Test
    void testImportWithoutEditPermission() throws IOException {
        allow(DocumentPermission.EDIT, false);

        final ImportState importState = importDoc(store, ImportSettings.auto(), false,
                createAsset("/a.txt", "new"));

        verifyNotImported();
        assertThat(importState.getSeverity()).isEqualTo(Severity.ERROR);
    }

    /// Nobody has permissions on a new document until it is added to the explorer, which is after this.
    @Test
    void testImportNewDocument() throws IOException {
        final VisualisationStoreImpl otherStore = createStore();

        importDoc(otherStore, ImportSettings.createConfirmation(), false, createAsset("/a.txt", "new"));
        verifyNotImported();

        allow(DocumentPermission.EDIT, false);
        importDoc(otherStore, ImportSettings.auto(), false, createAsset("/a.txt", "new"));
        verify(dao).setAssetsFromImport(eq(docRef.getUuid()), any());
        verify(entityEventBus).fire(any(EntityEvent.class));
    }

    /// Copying only needs permission to view the source.
    @Test
    void testCopyDocument() throws IOException {
        allow(DocumentPermission.EDIT, false);

        final DocRef copy = store.copyDocument(docRef, "Copy", false, Set.of());

        assertThat(copy.getUuid()).isNotEqualTo(docRef.getUuid());
        verify(dao).copyLiveAssets(docRef.getUuid(), copy.getUuid());
    }

    private VisualisationStoreImpl createStore() {
        return new VisualisationStoreImpl(
                new StoreFactoryImpl(new MemoryPersistence(), null, securityContext, null, () -> null),
                securityContext,
                new VisualisationSerialiser(new Serialiser2FactoryImpl()),
                new DocumentAssetService(dao,
                        resourceStore,
                        securityContext,
                        entityEventBus,
                        () -> null,
                        DocumentAssetConfig::new));
    }

    private void allow(final DocumentPermission permission, final boolean isAllowed) {
        lenient().when(securityContext.hasDocumentPermission(
                        argThat(ref ->
                                ref != null && docRef.getUuid().equals(ref.getUuid())),
                        eq(permission)))
                .thenReturn(isAllowed);
    }

    private ImportState importDoc(final VisualisationStoreImpl destination,
                                  final ImportSettings importSettings,
                                  final boolean isSelected,
                                  final ImportExportAsset... assets) {
        final ImportExportDocument exported = store.exportDocument(docRef, false, new ArrayList<>());
        final ImportExportDocument document = new ImportExportDocument();
        exported.getExtAssets().forEach(document::addExtAsset);
        for (final ImportExportAsset asset : assets) {
            document.addPathAsset(asset);
        }
        final ImportState importState = new ImportState(docRef, "My vis");
        importState.setState(State.UPDATE);
        importState.setAction(isSelected);
        destination.importDocument(docRef, document, importState, importSettings);
        return importState;
    }

    private void verifyNotImported() throws IOException {
        verify(dao, never()).setAssetsFromImport(any(), any());
    }

    private static ImportExportAsset createAsset(final String key, final String content) {
        return new ByteArrayImportExportAsset(key, DocDataType.BINARY, content == null
                ? null
                : content.getBytes(StandardCharsets.UTF_8));
    }
}
