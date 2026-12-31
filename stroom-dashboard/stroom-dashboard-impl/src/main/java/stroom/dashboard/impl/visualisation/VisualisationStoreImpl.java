/*
 * Copyright 2017 Crown Copyright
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
import stroom.docstore.api.AbstractDocumentStore;
import stroom.docstore.api.DependencyRemapFunction;
import stroom.docstore.api.StoreFactory;
import stroom.docstore.api.UniqueNameUtil;
import stroom.document.asset.impl.DocumentAssetService;
import stroom.importexport.api.ImportExportAsset;
import stroom.importexport.api.ImportExportDocument;
import stroom.importexport.shared.ImportSettings;
import stroom.importexport.shared.ImportSettings.ImportMode;
import stroom.importexport.shared.ImportState;
import stroom.importexport.shared.ImportState.State;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.Message;
import stroom.util.shared.NullSafe;
import stroom.util.shared.Severity;
import stroom.visualisation.shared.VisualisationDoc;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Set;

@Singleton
class VisualisationStoreImpl
        extends AbstractDocumentStore<VisualisationDoc>
        implements VisualisationStore {

    // Shown to the user in the list of fields that an import would change
    private static final String ASSETS_FIELD_NAME = "assets";

    private final DocumentAssetService documentAssetService;

    @Inject
    VisualisationStoreImpl(final StoreFactory storeFactory,
                           final SecurityContext securityContext,
                           final VisualisationSerialiser serialiser,
                           final DocumentAssetService assetService) {
        super(storeFactory,
                securityContext,
                serialiser,
                VisualisationDoc.TYPE,
                VisualisationDoc::builder,
                VisualisationDoc::copy);
        this.documentAssetService = assetService;
    }

    @Override
    public DocRef copyDocument(final DocRef docRef,
                               final String name,
                               final boolean makeNameUnique,
                               final Set<String> existingNames) {
        final String newName = UniqueNameUtil.getCopyName(name, makeNameUnique, existingNames);
        // Copy reads the source document, so it needs VIEW on it. This override reaches
        // getStore() directly, which is the unchecked handle, so the check the base applies is
        // applied here.
        checkDocumentPermission(docRef, DocumentPermission.VIEW);
        final DocRef copyDocRef = getStore().copyDocument(docRef.getUuid(), newName);
        try {
            documentAssetService.copyAssetsToNewDoc(docRef, copyDocRef);
        } catch (final IOException e) {
            throw new RuntimeException(e);
        }
        return copyDocRef;
    }

    @Override
    public void deleteDocument(final DocRef docRef) {
        super.deleteDocument(docRef);
        try {
            documentAssetService.deleteAssetsForDoc(docRef);
        } catch (final IOException e) {
            throw new RuntimeException(e);
        }
    }

    @Override
    protected DependencyRemapFunction<VisualisationDoc> getDependencyRemapFunction() {
        return (doc, dependencyRemapper) ->
                doc.copy().scriptRef(dependencyRemapper.remap(doc.getScriptRef())).build();
    }

    @Override
    public DocRef importDocument(final DocRef docRef,
                                 final ImportExportDocument importExportDocument,
                                 final ImportState importState,
                                 final ImportSettings importSettings) {

        final boolean isNewDoc = !getStore().exists(docRef);
        final int previousMessageCount = NullSafe.size(importState.getMessageList());
        final DocRef storeDocRef = getStore().importDocument(docRef, importExportDocument, importState, importSettings);

        // The store reports a failure to import the document as an error message
        final boolean isFailure = NullSafe.stream(importState.getMessageList())
                .skip(previousMessageCount)
                .anyMatch(message -> message.getSeverity().greaterThanOrEqual(Severity.ERROR));
        if (isFailure) {
            return storeDocRef;
        }

        final Collection<ImportExportAsset> pathAssets = importExportDocument.getPathAssets();
        try {
            if (ImportSettings.ok(importSettings, importState)) {
                documentAssetService.setAssetsFromImport(storeDocRef, pathAssets, isNewDoc);
            } else if (ImportMode.CREATE_CONFIRMATION.equals(importSettings.getImportMode())
                       && !isNewDoc
                       && documentAssetService.isChangedByImport(storeDocRef, pathAssets)) {
                // This is only a preview, so tell the user that the assets would change
                importState.getUpdatedFieldList().add(ASSETS_FIELD_NAME);
                importState.setState(State.UPDATE);
            }
        } catch (final IOException e) {
            throw new RuntimeException(e);
        }
        return storeDocRef;
    }

    @Override
    public ImportExportDocument exportDocument(final DocRef docRef,
                                              final boolean omitAuditFields,
                                              final List<Message> messageList) {

        final ImportExportDocument importExportDocument = getStore()
                .exportDocument(docRef, omitAuditFields, messageList);

        // Get all the assets to be exported to sub-paths
        try {
            final Collection<ImportExportAsset> assets = documentAssetService.getAssetsForExport(docRef);
            for (final ImportExportAsset asset : assets) {
                importExportDocument.addPathAsset(asset);
            }
        } catch (final IOException e) {
            throw new RuntimeException(e);
        }
        return importExportDocument;
    }
}
