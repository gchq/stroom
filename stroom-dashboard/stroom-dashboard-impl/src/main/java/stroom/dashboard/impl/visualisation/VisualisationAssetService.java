package stroom.dashboard.impl.visualisation;

import stroom.docref.DocRef;
import stroom.importexport.api.ImportExportAsset;
import stroom.resource.api.ResourceStore;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.entityevent.EntityAction;
import stroom.util.entityevent.EntityEvent;
import stroom.util.entityevent.EntityEventBus;
import stroom.util.io.PathSegmentUtil;
import stroom.util.logging.LambdaLogger;
import stroom.util.logging.LambdaLoggerFactory;
import stroom.util.logging.LogUtil;
import stroom.util.shared.PermissionException;
import stroom.util.shared.ResourceKey;
import stroom.visualisation.shared.VisualisationAssets;
import stroom.visualisation.shared.VisualisationDoc;

import com.google.inject.Inject;
import jakarta.inject.Provider;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Intermediates between VisualisationAssetResource and VisualisationAssetDao.
 * Primarily responsible for checking permissions.
 * Allows easy access to Assets within the database.
 */
public class VisualisationAssetService {

    private static final LambdaLogger LOGGER = LambdaLoggerFactory.getLogger(VisualisationAssetService.class);

    /** DAO to talk to the DB */
    private final VisualisationAssetDao dao;

    /** Allows access to uploaded files */
    private final ResourceStore resourceStore;

    /** Security checks */
    private final SecurityContext securityContext;

    /** Tells every node that assets have changed */
    private final EntityEventBus entityEventBus;

    /** Finds the names of documents. A provider as the store uses this service. */
    private final Provider<VisualisationStore> visualisationStoreProvider;

    @SuppressWarnings("unused")
    @Inject
    public VisualisationAssetService(final VisualisationAssetDao dao,
                                     final ResourceStore resourceStore,
                                     final SecurityContext securityContext,
                                     final EntityEventBus entityEventBus,
                                     final Provider<VisualisationStore> visualisationStoreProvider) {
        this.dao = dao;
        this.resourceStore = resourceStore;
        this.securityContext = securityContext;
        this.entityEventBus = entityEventBus;
        this.visualisationStoreProvider = visualisationStoreProvider;
    }

    /**
     * Used by the UI to get all the asset metadata associated with a document.
     * @param ownerId The ID of the document that owns these assets.
     * @return An object that holds all the metadata about the assets. Note that
     *         getUploadedFiles() will always return an empty map.
     *         This will be the draft assets for the user logged in.
     * @throws IOException if something goes wrong.
     */
    VisualisationAssets fetchDraftAssets(final String ownerId) throws IOException {
        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.VIEW)) {
            return dao.fetchDraftAssets(securityContext.getUserRef().getUuid(), ownerId);
        } else {
            // No permission so return empty assets
            LOGGER.warn("User does not have permission to see assets");
            return new VisualisationAssets(ownerId);
        }
    }

    /**
     * Creates a new folder at the given path.
     * @param ownerDocId Document that owns the assets. Must not be null.
     * @param path Path and name of the new file. Must not be null.
     * @throws IOException If something goes wrong.
     */
    void updateNewFolder(final String ownerDocId, final String path) throws IOException {
        Objects.requireNonNull(ownerDocId);
        Objects.requireNonNull(path);

        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            checkPath(path, true);
            dao.updateNewFolder(
                    securityContext.getUserRef().getUuid(),
                    ownerDocId,
                    path);
        } else {
            LOGGER.warn("User does not have permission to create a new folder '{}'", path);
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to edit this asset");
        }

    }

    /**
     * Creates a new file at the given path.
     * @param ownerDocId Document that owns the assets. Must not be null.
     * @param path Path and name of the new file. Must not be null.
     * @throws IOException If something goes wrong.
     */
    void updateNewFile(final String ownerDocId,
                       final String path) throws IOException {
        Objects.requireNonNull(ownerDocId);
        Objects.requireNonNull(path);

        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            checkPath(path, false);
            dao.updateNewFile(
                    securityContext.getUserRef().getUuid(),
                    ownerDocId,
                    path);
        } else {
            LOGGER.warn("User does not have permission to create a new file '{}'", path);
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to edit this asset");
        }
    }

    /**
     * Creates a new file at the given path from a file upload.
     * @param ownerDocId Document that owns the assets. Must not be null.
     * @param path Path and name of the new file. Must not be null.
     * @param resourceKey The resourceKey associated with the upload. Must not be null.
     * @throws IOException If something goes wrong.
     */
    void updateNewUploadedFile(final String ownerDocId,
                               final String path,
                               final ResourceKey resourceKey) throws IOException {
        Objects.requireNonNull(ownerDocId);
        Objects.requireNonNull(path);
        Objects.requireNonNull(resourceKey);

        try {
            final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
            if (securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
                checkPath(path, false);
                final Path uploadPath = resourceStore.getTempFile(resourceKey);
                if (uploadPath == null || !uploadPath.toFile().exists()) {
                    throw new IOException("The uploaded file does not exist");
                }
                // Stream the data into the database from the temp file
                try (final InputStream uploadStream =
                        new BufferedInputStream(new FileInputStream(uploadPath.toFile()))) {
                    dao.updateNewUploadedFile(
                            securityContext.getUserRef().getUuid(),
                            ownerDocId,
                            path,
                            uploadStream);
                }
            } else {
                LOGGER.warn("User does not have permission to create a new file from an upload: '{}'", path);
                throw new PermissionException(securityContext.getUserRef(),
                        "You do not have permission to edit this asset");
            }
        } finally {
            // The user has to upload the file again if it couldn't be stored
            resourceStore.deleteTempFile(resourceKey);
        }
    }

    /**
     * Deletes a file or folder at the given path, and everything underneath that path.
     * @param ownerDocId Document that owns the assets. Must not be null.
     * @param path Path and name of the file or folder to delete. Must not be null.
     * @param isFolder Whether the thing to delete is a file or folder.
     */
    void updateDelete(final String ownerDocId,
                      final String path,
                      final boolean isFolder) throws IOException {
        Objects.requireNonNull(ownerDocId);
        Objects.requireNonNull(path);

        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            dao.updateDelete(
                    securityContext.getUserRef().getUuid(),
                    ownerDocId,
                    path,
                    isFolder);
        } else {
            LOGGER.warn("User does not have permission to delete an item '{}'", path);
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to edit this asset");
        }
    }

    /**
     * Renames a file or folder at the oldPath.
     * @param ownerDocId Document that owns the assets. Must not be null.
     * @param oldPath Where the thing used to be.
     * @param newPath Where the thing needs to be.
     * @param isFolder true if the thing is a folder, false if it is a file.
     */
    void updateRename(final String ownerDocId,
                      final String oldPath,
                      final String newPath,
                      final boolean isFolder) throws IOException {
        Objects.requireNonNull(ownerDocId);
        Objects.requireNonNull(oldPath);
        Objects.requireNonNull(newPath);

        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            // Only the new path is checked so that an asset with an unsafe path can be given a safe one
            checkPath(newPath, isFolder);
            dao.updateRename(
                    securityContext.getUserRef().getUuid(),
                    ownerDocId,
                    oldPath,
                    newPath,
                    isFolder);
        } else {
            LOGGER.warn("User does not have permission to rename an item '{}'", oldPath);
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to edit this asset");
        }
    }

    /**
     * Updates the content in a file.
     * @param ownerDocId Document that owns the assets. Must not be null.
     * @param path Location of the document to update the content for.
     *
     */
    void updateContent(final String ownerDocId,
                       final String path,
                       final byte[] content) throws IOException {
        Objects.requireNonNull(ownerDocId);
        Objects.requireNonNull(path);

        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            dao.updateContent(
                    securityContext.getUserRef().getUuid(),
                    ownerDocId,
                    path,
                    content);
        } else {
            LOGGER.warn("User does not have permission to update the content of an item '{}'", path);
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to edit this asset");
        }
    }

    /**
     * Returns the content of a text file for editing in the UI.
     * Will not return anything if the file isn't a text file.
     * @param ownerDocId Document that owns the assets. Must not be null.
     * @param path Location of the document to update the content for.
     * @return The content, or null if the content cannot be viewed.
     */
    String getDraftContent(final String ownerDocId,
                           final String path)
            throws IOException {

        Objects.requireNonNull(ownerDocId);
        Objects.requireNonNull(path);

        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.VIEW)) {
            return dao.getDraftContent(securityContext.getUserRef().getUuid(),
                    ownerDocId,
                    path);
        } else {
            LOGGER.warn("User does not have permission to view the content of an item");
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to view this asset");
        }
    }

    /**
     * Copies all draft information into the main storage so it is live.
     * @param ownerDocId The document that owns these assets.
     * @throws IOException If something goes wrong.
     */
    public void saveDraftToLive(final String ownerDocId) throws IOException {
        LOGGER.info("saveDraftToLive: {}", ownerDocId);

        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            dao.saveDraftToLive(securityContext.getUserRef().getUuid(), ownerDocId);
            fireUpdate(docRef);
        } else {
            LOGGER.warn("User does not have permission to save assets");
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to edit this asset");
        }
    }

    /**
     * Empties the draft data so fetchDraftAssets() will return the Live data again.
     * @param ownerDocId The document that owns these assets.
     * @throws IOException If something goes wrong.
     */
    public void revertDraftFromLive(final String ownerDocId) throws IOException {
        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            dao.revertDraftFromLive(securityContext.getUserRef().getUuid(), ownerDocId);
        } else {
            LOGGER.warn("User does not have permission to revert changes");
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to edit this asset");
        }
    }

    /**
     * Performs the SaveAs operation, when invoked from the UI.
     * @param fromOwnerDocId The document ID that is being saved
     * @param toOwnerDocId Where the from document is being saved to
     * @param updatedContentPath Path of any updated content that needs to be saved.
     *                           Can be null if no such content.
     * @param updatedContent Any updated content that needs to be saved. Can be null if no such content.
     * @throws IOException If something goes wrong.
     */
    public void saveAs(final String fromOwnerDocId,
                       final String toOwnerDocId,
                       final String updatedContentPath,
                       final byte[] updatedContent) throws IOException {
        final DocRef fromDocRef = new DocRef(VisualisationDoc.TYPE, fromOwnerDocId);
        final DocRef toDocRef = new DocRef(VisualisationDoc.TYPE, toOwnerDocId);
        if (securityContext.hasDocumentPermission(fromDocRef, DocumentPermission.VIEW)) {
            if (securityContext.hasDocumentPermission(toDocRef, DocumentPermission.EDIT)) {
                dao.saveAs(securityContext.getUserRef().getUuid(),
                        fromOwnerDocId,
                        toOwnerDocId,
                        updatedContentPath,
                        updatedContent);
                fireUpdate(toDocRef);
            } else {
                LOGGER.warn("User does not have permission to saveAs this document");
                throw new PermissionException(securityContext.getUserRef(),
                        "You do not have permission to view this asset");
            }
        } else {
            LOGGER.warn("User does not have permission to save this document to a new document");
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to create this asset");
        }
    }

    /**
     * Gets the data for a given asset. Called from the Servlet to get the asset for a given
     * document and path.
     * @param tempFilePrefix The prefix for the temporary file we'll create.
     *                       Needed so temporary files can be cleaned up if necessary.
     * @param tempFileSuffix The suffix for the temporary file we'll create.
     *                       Needed so temporary files can be cleaned up if necessary.
     * @param ownerDocId The ID of the owner document we want the data for.
     * @param assetPath The path of the asset within the tree.
     * @param cacheTimestamp The timestamp of the file in the cache. We're only
     *                       interested in files that are later than this.
     * @param cachedPath The path to the file that we want in the
     *                   VisualisationAssetServlet cache. This method will write
     *                   the file content to the cached path, if the data in the
     *                   database is after the cacheTimestamp.
     * @return If the file is written then returns the latest DB timestamp.
     *         Otherwise, returns null.
     * @throws IOException if something goes wrong.
     */
    Instant writeLiveToServletCache(final String tempFilePrefix,
                                    final String tempFileSuffix,
                                    final String ownerDocId,
                                    final String assetPath,
                                    final Instant cacheTimestamp,
                                    final Path cachedPath)
            throws IOException, PermissionException {

        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.VIEW)) {
            return dao.writeLiveToServletCache(tempFilePrefix,
                    tempFileSuffix,
                    ownerDocId,
                    assetPath,
                    cacheTimestamp,
                    cachedPath);
        } else {
            // Catch this higher up and return a 401.
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to view this asset");
        }
    }

    /**
     * Returns the assets in a form suitable for exporting.
     * @param docRef The ref of the owning document
     * @return Assets to export. Never null.
     * @throws IOException If something goes wrong
     * @throws PermissionException If the user doesn't have permission
     */
    Collection<ImportExportAsset> getAssetsForExport(final DocRef docRef)
            throws IOException, PermissionException {
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.VIEW)) {
            return dao.getAssetsForExport(docRef.getUuid());
        } else {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to view this asset");
        }
    }

    /**
     * Sets assets for this visualisation during import.
     * @param docRef The document that owns these assets.
     * @param pathAssets The assets associated with the doc.
     * @param isNewDoc true if this import has just created the document. Nobody has any permissions on
     *                 it until it is added to the explorer, so they can't be checked.
     * @throws IOException If something goes wrong.
     * @throws PermissionException If the document isn't new and the user doesn't have EDIT permission.
     */
    void setAssetsFromImport(final DocRef docRef,
                             final Collection<ImportExportAsset> pathAssets,
                             final boolean isNewDoc)
        throws IOException, PermissionException {

        if (isNewDoc || securityContext.hasDocumentPermission(docRef, DocumentPermission.EDIT)) {
            dao.setAssetsFromImport(docRef.getUuid(), pathAssets);
            // A document that was deleted and is now imported again could still have cached assets
            fireUpdate(docRef);
        } else {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to import these assets");
        }
    }

    /// Finds out whether an import would change the assets of an existing visualisation.
    ///
    /// @param docRef     The document that owns the existing assets.
    /// @param pathAssets The assets that would be imported.
    /// @return true if any asset would be added, removed or changed.
    /// @throws IOException         If something goes wrong.
    /// @throws PermissionException If the user doesn't have VIEW permission.
    boolean isChangedByImport(final DocRef docRef,
                              final Collection<ImportExportAsset> pathAssets)
            throws IOException, PermissionException {

        final Map<String, byte[]> existingContent = getContentByPath(getAssetsForExport(docRef));
        final Map<String, byte[]> importedContent = getContentByPath(pathAssets);
        return !existingContent.keySet().equals(importedContent.keySet())
               || existingContent.entrySet()
                       .stream()
                       .anyMatch(entry ->
                               !Arrays.equals(entry.getValue(), importedContent.get(entry.getKey())));
    }

    private static Map<String, byte[]> getContentByPath(final Collection<ImportExportAsset> assets)
            throws IOException {
        final Map<String, byte[]> contentByPath = new HashMap<>();
        for (final ImportExportAsset asset : assets) {
            final byte[] content = asset.getInputData();
            String path = asset.getKey();
            // Use the same form as the stored paths. Imported folders have no trailing slash.
            if (!path.startsWith("/")) {
                path = "/" + path;
            }
            if (content == null && !path.endsWith("/")) {
                path = path + "/";
            }
            contentByPath.put(path, content);
        }
        return contentByPath;
    }

    /**
     * Copies assets from the source document into a copy of it that has just been created.
     * Nobody has any permissions on the copy until it is added to the explorer, so only the
     * permission on the source is checked.
     * @param fromDocRef Where the assets are coming from.
     * @param toDocRef The new document where the assets are going.
     * @throws IOException If something goes wrong
     * @throws PermissionException If the user doesn't have VIEW permission on the source
     */
    void copyAssetsToNewDoc(final DocRef fromDocRef,
                            final DocRef toDocRef)
        throws IOException, PermissionException {

        LOGGER.info("Copying assets from {} to {}", fromDocRef, toDocRef);

        if (securityContext.hasDocumentPermission(fromDocRef, DocumentPermission.VIEW)) {
            dao.copyLiveAssets(fromDocRef.getUuid(), toDocRef.getUuid());
        } else {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to copy the source document");
        }
    }

    /**
     * Deletes the assets associated with a document.
     * Called when the document is deleted.
     * @param docRef The document that has been deleted.
     * @throws IOException If something goes wrong
     * @throws PermissionException If the user does not have DELETE permission.
     */
    void deleteAssetsForDoc(final DocRef docRef)
        throws IOException, PermissionException {

        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.DELETE)) {
            dao.deleteAssetsForDoc(docRef.getUuid());
        } else {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to delete these assets");
        }
    }

    /**
     * Called by the Dashboard to check if an asset named index.html exists.
     * @param ownerDocId The document that owns the assets
     * @return true if index.html exists; false if not
     * @throws IOException If something goes wrong
     * @throws PermissionException If the user does not have VIEW permission
     */
    boolean indexAssetExists(final String ownerDocId) throws IOException, PermissionException {
        final DocRef docRef = new DocRef(VisualisationDoc.TYPE, ownerDocId);
        if (securityContext.hasDocumentPermission(docRef, DocumentPermission.VIEW)) {
            return dao.indexAssetExists(ownerDocId);
        } else {
            throw new PermissionException(securityContext.getUserRef(),
                    "You do not have permission to view these assets");
        }
    }

    private void fireUpdate(final DocRef docRef) {
        try {
            // Other handlers of this event, e.g. the content index, need the name
            final DocRef namedDocRef = docRef.getName() != null
                    ? docRef
                    : docRef.copy()
                            .name(visualisationStoreProvider.get().readDocument(docRef).getName())
                            .build();
            EntityEvent.fire(entityEventBus, namedDocRef, EntityAction.UPDATE);
        } catch (final RuntimeException e) {
            // The assets have already been changed so don't tell the user that it failed
            LOGGER.error(() -> LogUtil.message("Error firing update event for {}: {}",
                    docRef, e.getMessage()), e);
        }
    }

    private static void checkPath(final String path, final boolean isFolder) {
        PathSegmentUtil.requireSafeRelativePath(path);
        if (!isFolder && path.endsWith("/")) {
            throw new IllegalArgumentException("The path of a file must not end with '/': '" + path + "'");
        }
    }
}
