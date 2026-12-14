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

package stroom.contentstore.impl;

import stroom.contentstore.shared.ContentStoreContentPack;
import stroom.contentstore.shared.ContentStoreCreateGitRepoRequest;
import stroom.contentstore.shared.ContentStoreMetadata;
import stroom.contentstore.shared.ContentStoreResponse;
import stroom.docref.DocRef;
import stroom.explorer.api.ExplorerService;
import stroom.gitrepo.api.GitRepoStorageService;
import stroom.gitrepo.api.GitRepoStore;
import stroom.gitrepo.shared.GitRepoDoc;
import stroom.security.api.SecurityContext;
import stroom.security.shared.AppPermission;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.Message;
import stroom.util.shared.PermissionException;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/// Tests that the content store takes a content pack's settings from the
/// configured content store, not the client, and needs Import Configuration.
@ExtendWith(MockitoExtension.class)
class TestContentStoreResourceImpl {

    private static final String OWNER_ID = "owner-1";
    private static final String PACK_ID = "pack-1";
    private static final String STORE_GIT_URL = "https://content.example.com/pack.git";
    private static final String CLIENT_GIT_URL = "https://elsewhere.example.com/pack.git";

    private static final String CONTENT_STORE_YAML = """
            meta:
              ownerId: owner-1
              ownerName: Owner
              ownerUrl: https://owner.example.com
              ownerDescription: The owner
              authContact: contact@example.com
            contentPacks:
              - id: pack-1
                uiName: Pack One
                stroomPath: /Packs
                gitRepoName: Pack One
                gitUrl: https://content.example.com/pack.git
                gitBranch: main
                gitPath: /pack
                gitNeedsAuth: true
            """;

    private static final ContentStoreMetadata METADATA = new ContentStoreMetadata(
            OWNER_ID, "Owner", "https://owner.example.com", "The owner", "contact@example.com");

    @TempDir
    private Path tempDir;

    @Mock
    private ContentStoreConfig config;
    @Mock
    private GitRepoStore gitRepoStore;
    @Mock
    private ExplorerService explorerService;
    @Mock
    private GitRepoStorageService gitRepoStorageService;
    @Mock
    private SecurityContext securityContext;

    private ContentStoreResourceImpl resource;

    @BeforeEach
    void setUp() throws IOException {
        Files.writeString(tempDir.resolve("content-store.yml"), CONTENT_STORE_YAML);
        resource = createResource();
        resource.addTestFileContentStoreUrl(tempDir, "content-store.yml");
        lenient().when(securityContext.hasAppPermission(AppPermission.IMPORT_CONFIGURATION)).thenReturn(true);
        lenient().when(securityContext.hasDocumentPermission(any(), eq(DocumentPermission.EDIT))).thenReturn(true);
    }

    /// Installing a pack takes its Git settings, path and name from the
    /// configured content store, not the client, but keeps the credential
    /// the user chose.
    ///
    /// @throws IOException never, as the pull is mocked.
    @Test
    void testCreateUsesConfiguredSettings() throws IOException {
        final DocRef docRef = new DocRef(GitRepoDoc.TYPE, "repo-uuid", "Pack One");
        when(gitRepoStore.createDocument("Pack One")).thenReturn(docRef);
        when(gitRepoStore.readDocument(docRef)).thenReturn(GitRepoDoc.builder().uuid("repo-uuid").build());

        final ContentStoreResponse response = resource.create(
                new ContentStoreCreateGitRepoRequest(clientPack(PACK_ID, CLIENT_GIT_URL), "my-credential"));

        assertThat(response.getStatus()).isEqualTo(ContentStoreResponse.Status.OK);
        final ArgumentCaptor<GitRepoDoc> pulled = ArgumentCaptor.forClass(GitRepoDoc.class);
        verify(gitRepoStorageService).importDoc(pulled.capture(), eq(true), eq(false));
        assertThat(pulled.getValue().getUrl()).isEqualTo(STORE_GIT_URL);
        assertThat(pulled.getValue().getBranch()).isEqualTo("main");
        assertThat(pulled.getValue().getPath()).isEqualTo("/pack");
        assertThat(pulled.getValue().getCredentialName()).isEqualTo("my-credential");
    }

    /// A pack that no configured content store has is refused before
    /// anything is created or pulled.
    @Test
    void testCreateOfUnknownPackIsRefused() {
        final ContentStoreCreateGitRepoRequest request =
                new ContentStoreCreateGitRepoRequest(clientPack("other-pack", CLIENT_GIT_URL), null);

        assertThatThrownBy(() -> resource.create(request))
                .isInstanceOf(EntityServiceException.class)
                .hasMessageContaining("'other-pack' isn't in any configured content store");
        verifyNoInteractions(explorerService, gitRepoStorageService);
    }

    /// Upgrading a pack takes the new Git settings from the configured content
    /// store, and saves them once the pull worked, so later pulls use them.
    ///
    /// @throws IOException never, as the pull is mocked.
    @Test
    void testUpgradeUsesAndSavesConfiguredSettings() throws IOException {
        final DocRef docRef = new DocRef(GitRepoDoc.TYPE, "repo-uuid", "Pack One");
        when(gitRepoStore.list()).thenReturn(List.of(docRef));
        when(gitRepoStore.readDocument(docRef)).thenReturn(GitRepoDoc.builder()
                .uuid("repo-uuid")
                .contentStoreMetadata(METADATA)
                .contentStoreContentPackId(PACK_ID)
                .url("https://content.example.com/old.git")
                .build());

        final ContentStoreResponse response = resource.upgradeContentPack(clientPack(PACK_ID, CLIENT_GIT_URL));

        assertThat(response.getStatus()).isEqualTo(ContentStoreResponse.Status.OK);
        final ArgumentCaptor<GitRepoDoc> pulled = ArgumentCaptor.forClass(GitRepoDoc.class);
        verify(gitRepoStorageService).importDoc(pulled.capture(), eq(false), eq(false));
        assertThat(pulled.getValue().getUrl()).isEqualTo(STORE_GIT_URL);
        verify(gitRepoStore).writeDocument(pulled.getValue());
    }

    /// A failed upgrade, or one with documents that failed to import, keeps
    /// the old settings, so the pack still shows as upgradable.
    ///
    /// @throws IOException never, as the pull is mocked.
    @Test
    void testFailedUpgradeKeepsOldSettings() throws IOException {
        givenInstalledPack();
        when(gitRepoStorageService.importDoc(any(), eq(false), eq(false)))
                .thenReturn(List.of(new Message(Severity.ERROR, "Failed to import 'Feed': Bad XML")))
                .thenThrow(new IOException("Remote not found"));

        resource.upgradeContentPack(clientPack(PACK_ID, CLIENT_GIT_URL));
        final ContentStoreResponse response = resource.upgradeContentPack(clientPack(PACK_ID, CLIENT_GIT_URL));

        assertThat(response.getStatus()).isEqualTo(ContentStoreResponse.Status.GENERAL_ERR);
        verify(gitRepoStore, never()).writeDocument(any());
    }

    /// A configured content store with no metadata doesn't stop packs of the
    /// others being found.
    ///
    /// @throws IOException if the content store file can't be written.
    @Test
    void testStoreWithoutMetadataIsSkipped() throws IOException {
        Files.writeString(tempDir.resolve("no-meta.yml"), """
                contentPacks:
                  - id: pack-1
                    uiName: Pack One
                    gitUrl: https://other.example.com/pack.git
                    gitBranch: main
                """);
        resource = createResource();
        resource.addTestFileContentStoreUrl(tempDir, "no-meta.yml");
        resource.addTestFileContentStoreUrl(tempDir, "content-store.yml");
        givenInstalledPack();

        resource.upgradeContentPack(clientPack(PACK_ID, CLIENT_GIT_URL));

        final ArgumentCaptor<GitRepoDoc> pulled = ArgumentCaptor.forClass(GitRepoDoc.class);
        verify(gitRepoStorageService).importDoc(pulled.capture(), eq(false), eq(false));
        assertThat(pulled.getValue().getUrl()).isEqualTo(STORE_GIT_URL);
    }

    /// Upgrading a pack replaces its Git repo's content, so needs Edit on the
    /// Git repo, checked before anything is pulled or saved.
    @Test
    void testUpgradeNeedsEditOnGitRepo() {
        givenInstalledPack();
        when(securityContext.hasDocumentPermission(any(), eq(DocumentPermission.EDIT))).thenReturn(false);
        final ContentStoreContentPack pack = clientPack(PACK_ID, CLIENT_GIT_URL);

        assertThatThrownBy(() -> resource.upgradeContentPack(pack))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("Edit permission on the Git repository");
        verifyNoInteractions(gitRepoStorageService);
        verify(gitRepoStore, never()).writeDocument(any());
    }

    private void givenInstalledPack() {
        final DocRef docRef = new DocRef(GitRepoDoc.TYPE, "repo-uuid", "Pack One");
        when(gitRepoStore.list()).thenReturn(List.of(docRef));
        when(gitRepoStore.readDocument(docRef)).thenReturn(GitRepoDoc.builder()
                .uuid("repo-uuid")
                .contentStoreMetadata(METADATA)
                .contentStoreContentPackId(PACK_ID)
                .url("https://content.example.com/old.git")
                .build());
    }

    /// A user without Import Configuration can't install, upgrade or check
    /// packs for updates.
    @Test
    void testImportConfigurationIsNeeded() {
        when(securityContext.hasAppPermission(AppPermission.IMPORT_CONFIGURATION)).thenReturn(false);
        final ContentStoreContentPack pack = clientPack(PACK_ID, STORE_GIT_URL);

        assertThatThrownBy(() -> resource.create(new ContentStoreCreateGitRepoRequest(pack, null)))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("Import Configuration");
        assertThatThrownBy(() -> resource.upgradeContentPack(pack))
                .isInstanceOf(PermissionException.class);
        assertThatThrownBy(() -> resource.checkContentUpgradeAvailable(pack))
                .isInstanceOf(PermissionException.class);
        verifyNoInteractions(gitRepoStore, explorerService, gitRepoStorageService);
    }

    /// Checking a pack for updates checks the stored Git repo, and the check
    /// is audited as one from the content store.
    ///
    /// @throws IOException never, as the check is mocked.
    @Test
    void testCheckUsesStoredGitRepo() throws IOException {
        final DocRef docRef = new DocRef(GitRepoDoc.TYPE, "repo-uuid", "Pack One");
        final GitRepoDoc stored = GitRepoDoc.builder()
                .uuid("repo-uuid")
                .contentStoreMetadata(METADATA)
                .contentStoreContentPackId(PACK_ID)
                .url(STORE_GIT_URL)
                .build();
        when(gitRepoStore.list()).thenReturn(List.of(docRef));
        when(gitRepoStore.readDocument(docRef)).thenReturn(stored);
        when(gitRepoStorageService.areUpdatesAvailable(any(), eq(stored), anyBoolean())).thenReturn(true);

        assertThat(resource.checkContentUpgradeAvailable(clientPack(PACK_ID, CLIENT_GIT_URL)).getValue())
                .isTrue();
        verify(gitRepoStorageService).areUpdatesAvailable(null, stored, false);
        verify(gitRepoStore, never()).writeDocument(any());
    }

    private ContentStoreResourceImpl createResource() {
        return new ContentStoreResourceImpl(
                () -> config,
                () -> gitRepoStore,
                () -> explorerService,
                () -> gitRepoStorageService,
                () -> securityContext);
    }

    /// A content pack as a client might send it, claiming the given Git URL.
    private static ContentStoreContentPack clientPack(final String packId, final String gitUrl) {
        return new ContentStoreContentPack(packId,
                "Pack One",
                null,
                null,
                null,
                "/Somewhere else",
                null,
                "Another name",
                gitUrl,
                "other-branch",
                "/other",
                null,
                true,
                METADATA);
    }
}
