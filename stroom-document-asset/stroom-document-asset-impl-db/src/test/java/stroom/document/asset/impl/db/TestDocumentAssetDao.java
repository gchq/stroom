/*
 * Copyright 2025 Crown Copyright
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

package stroom.document.asset.impl.db;

import stroom.db.util.JooqUtil;
import stroom.docstore.shared.DocDataType;
import stroom.document.asset.impl.DocumentAssetDao;
import stroom.document.asset.impl.db.jooq.Tables;
import stroom.document.asset.shared.DocumentAsset;
import stroom.document.asset.shared.DocumentAssets;
import stroom.importexport.api.ByteArrayImportExportAsset;

import com.google.common.hash.Hashing;
import com.google.inject.Guice;
import jakarta.inject.Inject;
import org.assertj.core.api.Assertions;
import org.assertj.core.api.AssertionsForClassTypes;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * Tests the Document Asset DAO.
 */
@ExtendWith(MockitoExtension.class)
public class TestDocumentAssetDao {

    @SuppressWarnings("unused")
    @Inject
    private DocumentAssetDao assetDao;

    @SuppressWarnings("unused")
    @Inject
    private DocumentAssetDbConnProvider connProvider;

    @BeforeEach
    void setup() {
        Guice.createInjector(new TestModule()).injectMembers(this);
    }

    @Test
    public void testDao() throws IOException {
        final String ownerDocUuid = "123456";
        final String userUuid = "abcdef";

        DocumentAssets assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(0);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(false);

        assetDao.updateNewFolder(userUuid, ownerDocUuid, "/assetOne");
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(1);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(true);

        assetDao.updateNewFile(userUuid, ownerDocUuid, "/assetTwo/NewFile.txt");
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(2);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(true);

        assetDao.saveDraftToLive(userUuid, ownerDocUuid);
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(2);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(false);

        assetDao.updateDelete(userUuid, ownerDocUuid, "/assetOne", true);
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(true);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(1);

        assetDao.updateRename(userUuid,
                ownerDocUuid,
                "/assetTwo",
                "/root",
                true);
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(true);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(1);
        AssertionsForClassTypes.assertThat(assets.getAssets().getFirst().getPath()).isEqualTo("/root/NewFile.txt");

        assetDao.updateContent(userUuid, ownerDocUuid, "/root/NewFile.txt",
                "ABCDEFG".getBytes(StandardCharsets.UTF_8));
        assetDao.saveDraftToLive(userUuid, ownerDocUuid);
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(false);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(1);
        AssertionsForClassTypes.assertThat(assets.getAssets().getFirst().getPath()).isEqualTo("/root/NewFile.txt");
        final Path tempFile = Files.createTempFile("TestDocumentAssetDao", ".tmp");
        try {
            Instant timestamp = assetDao.writeLiveToServletCache("foo",
                    "bar",
                    ownerDocUuid,
                    "/root/NewFile.txt",
                    Instant.EPOCH,
                    tempFile);
            final String fileContents = Files.readString(tempFile);
            AssertionsForClassTypes.assertThat(fileContents).isEqualTo("ABCDEFG");
            AssertionsForClassTypes.assertThat(timestamp).isNotEqualTo(Instant.EPOCH);

            timestamp = assetDao.writeLiveToServletCache("foo",
                    "bar",
                    ownerDocUuid,
                    "/does/not/exist.txt",
                    Instant.EPOCH,
                    tempFile);
            AssertionsForClassTypes.assertThat(timestamp).isNull();
            AssertionsForClassTypes.assertThat(Files.readString(tempFile)).isEqualTo("ABCDEFG");
            AssertionsForClassTypes.assertThat(timestamp).isNotEqualTo(Instant.EPOCH);
        } finally {
            Files.delete(tempFile);
        }
    }

    /// Renaming a file must not change other assets whose paths start with the file's path.
    @Test
    void testRenameFileOnlyChangesThatFile() throws IOException {
        final String ownerDocUuid = "docRenameFile";
        final String userUuid = "userRenameFile";
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/q");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/q.txt");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/q../t.txt");

        assetDao.updateRename(userUuid, ownerDocUuid, "/q", "/x", false);

        assertDraftPaths(userUuid, ownerDocUuid, "/x", "/q.txt", "/q../t.txt");
    }

    /// Deleting a file must not delete other assets whose paths start with the file's path.
    @Test
    void testDeleteFileOnlyDeletesThatFile() throws IOException {
        final String ownerDocUuid = "docDeleteFile";
        final String userUuid = "userDeleteFile";
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/index");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/index.html");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/index-old/a.txt");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/INDEX");

        assetDao.updateDelete(userUuid, ownerDocUuid, "/index", false);

        assertDraftPaths(userUuid, ownerDocUuid, "/index.html", "/index-old/a.txt", "/INDEX");
    }

    /// Deleting a folder deletes everything in it, but nothing beside it.
    @Test
    void testDeleteFolderOnlyDeletesItsContents() throws IOException {
        final String ownerDocUuid = "docDeleteFolder";
        final String userUuid = "userDeleteFolder";
        assetDao.updateNewFolder(userUuid, ownerDocUuid, "/css");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/css/fonts/a.txt");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/css.txt");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/CSS/b.txt");

        assetDao.updateDelete(userUuid, ownerDocUuid, "/css", true);

        assertDraftPaths(userUuid, ownerDocUuid, "/css.txt", "/CSS/b.txt");
    }

    /// The folder stays when the last file in it is deleted, whether or not it had its own asset.
    @Test
    void testDeleteFileKeepsItsFolder() throws IOException {
        final String ownerDocUuid = "docKeepFolder";
        final String userUuid = "userKeepFolder";
        assetDao.updateNewFolder(userUuid, ownerDocUuid, "/one");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/one/a.txt");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/two/a.txt");

        assetDao.updateDelete(userUuid, ownerDocUuid, "/one/a.txt", false);
        assetDao.updateDelete(userUuid, ownerDocUuid, "/two/a.txt", false);

        assertDraftPaths(userUuid, ownerDocUuid, "/one/", "/two/");
    }

    /// Saving removes folders that aren't empty, as their contents imply them, but never files.
    @Test
    void testSaveKeepsFilesWithSimilarPaths() throws IOException {
        final String ownerDocUuid = "docSaveSimilar";
        final String userUuid = "userSaveSimilar";
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/index");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/index.html");
        assetDao.updateNewFolder(userUuid, ownerDocUuid, "/css");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/css/a.txt");

        assetDao.saveDraftToLive(userUuid, ownerDocUuid);

        assertDraftPaths(userUuid, ownerDocUuid, "/index", "/index.html", "/css/a.txt");
    }

    /// Saving a document isn't affected by drafts of other documents or by other users.
    @Test
    void testSaveIgnoresOtherDrafts() throws IOException {
        final String ownerDocUuid = "docSaveMine";
        final String userUuid = "userSaveMine";
        assetDao.updateNewFile(userUuid, "docSaveOther", "/mine.json");
        assetDao.updateNewFile("userSaveOther", ownerDocUuid, "/empty/a.txt");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/mine");
        assetDao.updateNewFolder(userUuid, ownerDocUuid, "/empty");

        assetDao.saveDraftToLive(userUuid, ownerDocUuid);

        assertDraftPaths(userUuid, ownerDocUuid, "/mine", "/empty/");
    }

    /// Import gives folders without a trailing slash, but they are stored with one as other folders are.
    @Test
    void testImportedFolders() throws IOException {
        final String ownerDocUuid = "docImport";
        final String userUuid = "userImport";
        assetDao.setAssetsFromImport(ownerDocUuid, List.of(
                new ByteArrayImportExportAsset("/one", DocDataType.BINARY, null),
                new ByteArrayImportExportAsset("/two", DocDataType.BINARY, null),
                new ByteArrayImportExportAsset("/two.txt", DocDataType.BINARY, new byte[]{1})));
        assertDraftPaths(userUuid, ownerDocUuid, "/one/", "/two/", "/two.txt");

        assetDao.updateDelete(userUuid, ownerDocUuid, "/one", true);
        assetDao.updateRename(userUuid, ownerDocUuid, "/two", "/three", true);

        assertDraftPaths(userUuid, ownerDocUuid, "/three/", "/two.txt");
    }

    /// Folders imported by earlier versions are stored without a trailing slash.
    @Test
    void testFoldersStoredWithoutTrailingSlash() throws IOException {
        final String ownerDocUuid = "docOldImport";
        final String userUuid = "userOldImport";
        for (final String name : List.of("one", "two", "three")) {
            assetDao.updateNewFolder(userUuid, ownerDocUuid, "/" + name);
            JooqUtil.context(connProvider, context -> context
                    .update(Tables.VISUALISATION_ASSETS_DRAFT)
                    .set(Tables.VISUALISATION_ASSETS_DRAFT.PATH, "/" + name)
                    .set(Tables.VISUALISATION_ASSETS_DRAFT.PATH_HASH,
                            Hashing.sha256().hashString("/" + name, StandardCharsets.UTF_8).asBytes())
                    .where(Tables.VISUALISATION_ASSETS_DRAFT.OWNER_DOC_UUID.eq(ownerDocUuid))
                    .and(Tables.VISUALISATION_ASSETS_DRAFT.PATH.eq("/" + name + "/"))
                    .execute());
        }
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/three.txt");
        assertDraftPaths(userUuid, ownerDocUuid, "/one", "/two", "/three", "/three.txt");

        assetDao.updateDelete(userUuid, ownerDocUuid, "/one", true);
        assetDao.updateRename(userUuid, ownerDocUuid, "/two", "/four", true);
        assetDao.saveDraftToLive(userUuid, ownerDocUuid);

        assertDraftPaths(userUuid, ownerDocUuid, "/four/", "/three", "/three.txt");
    }

    private void assertDraftPaths(final String userUuid,
                                  final String ownerDocUuid,
                                  final String... paths) throws IOException {
        Assertions.assertThat(assetDao.fetchDraftAssets(userUuid, ownerDocUuid).getAssets())
                .extracting(DocumentAsset::getPath)
                .containsExactlyInAnyOrder(paths);
    }

    @Test
    void testDelete() throws IOException {
        final String ownerDocUuid = "doc123456";
        final String userUuid = "user789";

        DocumentAssets assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(0);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(false);

        assetDao.updateNewFolder(userUuid, ownerDocUuid, "/folderToBeDeleted");
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(1);
        AssertionsForClassTypes.assertThat(assets.getAssets().getFirst().getPath()).isEqualTo("/folderToBeDeleted/");

        assetDao.updateDelete(userUuid, ownerDocUuid, "/folderToBeDeleted", true);
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        if (!assets.getAssets().isEmpty()) {
            System.err.println("Extra value is '" + assets.getAssets().getFirst().getPath() + "'");
        }
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(0);
    }

    @Test
    void testCopy() throws IOException {
        final String fromDocUuid = "fromDocId";
        final String fromUserUuid = "abcdef";
        final String toDocUuid = "toDocId";

        DocumentAssets assets = assetDao.fetchDraftAssets(fromUserUuid, fromDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(0);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(false);

        assetDao.updateNewFolder(fromUserUuid, fromDocUuid, "/assetOne");
        assets = assetDao.fetchDraftAssets(fromUserUuid, fromDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(1);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(true);

        assetDao.updateNewFile(fromUserUuid, fromDocUuid, "/assetTwo/NewFile.txt");
        assets = assetDao.fetchDraftAssets(fromUserUuid, fromDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(2);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(true);

        assetDao.saveDraftToLive(fromUserUuid, fromDocUuid);
        assetDao.copyLiveAssets(fromDocUuid, toDocUuid);

        final DocumentAssets copiedAssets = assetDao.fetchDraftAssets(fromUserUuid, toDocUuid);
        AssertionsForClassTypes.assertThat(copiedAssets.getAssets().size()).isEqualTo(2);
        AssertionsForClassTypes.assertThat(copiedAssets.isDirty()).isEqualTo(false);

        // Try copying again - should blow up
        try {
            assetDao.copyLiveAssets(fromDocUuid, toDocUuid);
            AssertionsForClassTypes.assertThat(false).isEqualTo(true);
        } catch (final IOException e) {
            // OK it worked as expected
        }
    }

    @Test
    void testDeDupAssets() throws IOException {
        final String ownerDocUuid = "depdupDoc";
        final String userUuid = "dedupUser";

        DocumentAssets assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(0);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(false);

        // Add in duplicated assets
        assetDao.updateNewFolder(userUuid, ownerDocUuid, "folder");
        assetDao.updateNewFolder(userUuid, ownerDocUuid, "/folder/subfolder");
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/folder/subfolder/file.ext");

        // Draft table contains duplicates
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(true);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(3);

        // Save to live
        assetDao.saveDraftToLive(userUuid, ownerDocUuid);
        assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(false);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(1);
        AssertionsForClassTypes.assertThat(assets.getAssets().getFirst().getPath())
                .isEqualTo("/folder/subfolder/file.ext");
    }

    @Test
    void testParentPath() {
        final String fullPath = "/1/2/3/4/5/6.ext";
        final String path5 = DocumentAssetDaoImpl.getParentPath(fullPath);
        AssertionsForClassTypes.assertThat(path5).isEqualTo("/1/2/3/4/5/");
        final String path4 = DocumentAssetDaoImpl.getParentPath(path5);
        AssertionsForClassTypes.assertThat(path4).isEqualTo("/1/2/3/4/");
        final String path3 = DocumentAssetDaoImpl.getParentPath(path4);
        AssertionsForClassTypes.assertThat(path3).isEqualTo("/1/2/3/");
        final String path2 = DocumentAssetDaoImpl.getParentPath(path3);
        AssertionsForClassTypes.assertThat(path2).isEqualTo("/1/2/");
        final String path1 = DocumentAssetDaoImpl.getParentPath(path2);
        AssertionsForClassTypes.assertThat(path1).isEqualTo("/1/");
        final String path0 = DocumentAssetDaoImpl.getParentPath(path1);
        AssertionsForClassTypes.assertThat(path0).isEqualTo("");
    }

    @Test
    void testIndexAssetExists() throws IOException {
        final String ownerDocUuid = "iaeDoc";
        final String userUuid = "iaeUser";

        final DocumentAssets assets = assetDao.fetchDraftAssets(userUuid, ownerDocUuid);
        AssertionsForClassTypes.assertThat(assets.getAssets().size()).isEqualTo(0);
        AssertionsForClassTypes.assertThat(assets.isDirty()).isEqualTo(false);
        boolean indexAssetExists = assetDao.indexAssetExists(ownerDocUuid);
        AssertionsForClassTypes.assertThat(indexAssetExists).isEqualTo(false);

        // Add the index asset
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/index.html");

        // Not saved yet so still doesn't exist
        indexAssetExists = assetDao.indexAssetExists(ownerDocUuid);
        AssertionsForClassTypes.assertThat(indexAssetExists).isEqualTo(false);

        // Save it and check the asset now exists
        assetDao.saveDraftToLive(userUuid, ownerDocUuid);
        indexAssetExists = assetDao.indexAssetExists(ownerDocUuid);
        AssertionsForClassTypes.assertThat(indexAssetExists).isEqualTo(true);

    }

    @Test
    void testGetDraftContent() throws IOException {
        final String ownerDocUuid = "draftContentDoc";
        final String userUuid = "draftContentUser";

        // 1. File doesn't exist
        final String missingContent = assetDao.getDraftContent(userUuid, ownerDocUuid, "/missing.txt");
        AssertionsForClassTypes.assertThat(missingContent).isNull();

        // 2. Normal file size
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/smalld.txt");
        final String testStr = "small content";
        assetDao.updateContent(userUuid, ownerDocUuid, "/smalld.txt", testStr.getBytes(StandardCharsets.UTF_8));
        final String fetchedContent = assetDao.getDraftContent(userUuid, ownerDocUuid, "/smalld.txt");
        AssertionsForClassTypes.assertThat(fetchedContent).isEqualTo(testStr);

        // 3. File too big
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/bigd.txt");
        final byte[] bigData = new byte[(1024 * 512) + 1]; // Just over the 512KiB limit
        // 'A'
        Arrays.fill(bigData, (byte) 65);
        assetDao.updateContent(userUuid, ownerDocUuid, "/bigd.txt", bigData);

        try {
            assetDao.getDraftContent(userUuid, ownerDocUuid, "/bigd.txt");
            AssertionsForClassTypes.assertThat(false).as("Expected DataTooBigException").isTrue();
        } catch (final RuntimeException e) {
            // Success
        }
    }

    @Test
    void testGetDraftContentFromLive() throws IOException {
        final String ownerDocUuid = "draftContentDoc";
        final String userUuid = "draftContentUser";

        // 1. File doesn't exist
        final String missingContent = assetDao.getDraftContent(userUuid, ownerDocUuid, "/missing.txt");
        AssertionsForClassTypes.assertThat(missingContent).isNull();

        // 2. Normal file size
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/smalll.txt");
        final String testStr = "small content";
        assetDao.updateContent(userUuid, ownerDocUuid, "/smalll.txt", testStr.getBytes(StandardCharsets.UTF_8));
        assetDao.saveDraftToLive(userUuid, ownerDocUuid);
        final String fetchedContent = assetDao.getDraftContent(userUuid, ownerDocUuid, "/smalll.txt");
        AssertionsForClassTypes.assertThat(fetchedContent).isEqualTo(testStr);

        // 3. File too big
        assetDao.updateNewFile(userUuid, ownerDocUuid, "/bigl.txt");
        final byte[] bigData = new byte[(1024 * 512) + 1]; // Just over the 512KiB limit
        // 'A'
        Arrays.fill(bigData, (byte) 65);
        assetDao.updateContent(userUuid, ownerDocUuid, "/bigl.txt", bigData);
        assetDao.saveDraftToLive(userUuid, ownerDocUuid);

        try {
            assetDao.getDraftContent(userUuid, ownerDocUuid, "/bigl.txt");
            AssertionsForClassTypes.assertThat(false).as("Expected DataTooBigException").isTrue();
        } catch (final RuntimeException e) {
            // Success
        }
    }
}
