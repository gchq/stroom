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

package stroom.gitrepo.impl;

import stroom.credentials.api.HttpConfigResolver;
import stroom.credentials.api.StoredSecrets;
import stroom.docref.DocRef;
import stroom.explorer.api.ExplorerNodeService;
import stroom.explorer.api.ExplorerService;
import stroom.explorer.shared.ExplorerNode;
import stroom.gitrepo.shared.GitRepoDoc;
import stroom.importexport.api.ExportSummary;
import stroom.importexport.api.ImportExportSerializer;
import stroom.util.io.PathCreator;
import stroom.util.jersey.HttpClientProviderCache;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.transport.PushResult;
import org.eclipse.jgit.transport.RemoteRefUpdate;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/// Tests the audit event logged when the job pushes a Git repository (gh-6200),
/// using a local bare repository as the remote.
@ExtendWith(MockitoExtension.class)
class TestGitRepoStorageServiceImpl {

    private static final String BRANCH = "main";
    private static final String CONTENT_FILE = "content.txt";

    @Mock
    private ExplorerService explorerService;
    @Mock
    private ExplorerNodeService explorerNodeService;
    @Mock
    private ImportExportSerializer importExportSerializer;
    @Mock
    private PathCreator pathCreator;
    @Mock
    private GitRepoDao gitRepoDao;
    @Mock
    private StoredSecrets storedSecrets;
    @Mock
    private HttpConfigResolver httpConfigResolver;
    @Mock
    private HttpClientProviderCache httpClientProviderCache;
    @Mock
    private GitRepoPushEventLog gitRepoPushEventLog;

    @TempDir
    private Path tempDir;

    private Path remoteDir;
    private GitRepoDoc gitRepoDoc;

    // What the mocked export writes into the clone; null writes nothing
    private String exportedContent;

    /// Creates the remote repository and the mocks for a Git repo document
    /// that points at it.
    ///
    /// @throws Exception if the remote can't be created.
    @BeforeEach
    void setUp() throws Exception {
        remoteDir = tempDir.resolve("remote.git");
        createRemoteWithInitialCommit();

        gitRepoDoc = createGitRepoDoc(remoteDir.toUri().toString());

        final ExplorerNode gitRepoNode = ExplorerNode.builder()
                .type(GitRepoDoc.TYPE)
                .uuid(gitRepoDoc.getUuid())
                .name(gitRepoDoc.getName())
                .build();
        lenient().when(explorerService.getFromDocRef(any(DocRef.class)))
                .thenReturn(Optional.of(gitRepoNode));
        lenient().when(explorerNodeService.getPath(any(DocRef.class)))
                .thenAnswer(invocation -> new ArrayList<>());
        final Path localDir = Files.createDirectories(tempDir.resolve("local"));
        lenient().when(pathCreator.toAppPath(anyString())).thenReturn(localDir);

        lenient().when(importExportSerializer.writeWithoutDocumentEvents(
                        any(), any(Path.class), any(), any(), anyBoolean()))
                .thenAnswer(invocation -> {
                    final Path exportDir = invocation.getArgument(1);
                    if (exportedContent != null) {
                        Files.writeString(exportDir.resolve(CONTENT_FILE), exportedContent);
                    }
                    return new ExportSummary();
                });
    }

    /// A job push with changes logs one success event with the pushed commit.
    ///
    /// @throws IOException if the push fails.
    @Test
    void testScheduledPushWithChangesLogsSuccess() throws IOException {
        exportedContent = "changed";

        createService().exportDoc(gitRepoDoc, "Job commit", false);

        final String remoteHead = remoteHead();
        verify(gitRepoPushEventLog).scheduledPush(gitRepoDoc, remoteHead, null);
        verify(gitRepoPushEventLog, never()).scheduledPush(eq(gitRepoDoc), isNull(), any());
        verify(gitRepoDao).storeHash(gitRepoDoc.getUuid(), remoteHead);
        // No ExportDocument event per item for a push
        verify(importExportSerializer, never()).write(any(), any(), any(), any(), anyBoolean());
    }

    /// A job run with nothing to push logs nothing.
    ///
    /// @throws IOException if the export fails.
    @Test
    void testScheduledPushWithNoChangesLogsNothing() throws IOException {
        exportedContent = null;

        createService().exportDoc(gitRepoDoc, "Job commit", false);

        verifyNoInteractions(gitRepoPushEventLog);
    }

    /// A job push to a remote that doesn't exist logs one failure event.
    @Test
    void testFailedScheduledPushLogsFailure() {
        final GitRepoDoc missingRemote = createGitRepoDoc(tempDir.resolve("missing.git").toUri().toString());
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.exportDoc(missingRemote, "Job commit", false))
                .isInstanceOf(IOException.class);

        final ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(gitRepoPushEventLog).scheduledPush(eq(missingRemote), isNull(), exceptionCaptor.capture());
        assertThat(exceptionCaptor.getValue()).isInstanceOf(IOException.class);
    }

    /// A push from the UI is logged by the REST resource, not here.
    ///
    /// @throws IOException if the push fails.
    @Test
    void testPushFromUiLogsNoScheduledEvent() throws IOException {
        exportedContent = "changed";

        createService().exportDoc(gitRepoDoc, "UI commit", true);

        verifyNoInteractions(gitRepoPushEventLog);
        verify(gitRepoDao).storeHash(gitRepoDoc.getUuid(), remoteHead());
    }

    /// A failed push from the UI logs no scheduled push event.
    @Test
    void testFailedPushFromUiLogsNoScheduledEvent() {
        final GitRepoDoc missingRemote = createGitRepoDoc(tempDir.resolve("missing.git").toUri().toString());
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.exportDoc(missingRemote, "UI commit", true))
                .isInstanceOf(IOException.class);

        verifyNoInteractions(gitRepoPushEventLog);
    }

    /// A failure after the commit is pushed, here storing its ID, doesn't make
    /// the pushed commit look like a failed push.
    @Test
    void testFailureAfterPushLogsOnlySuccess() {
        exportedContent = "changed";
        doThrow(new RuntimeException("Database down"))
                .when(gitRepoDao).storeHash(anyString(), anyString());
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.exportDoc(gitRepoDoc, "Job commit", false))
                .hasMessage("Database down");

        verify(gitRepoPushEventLog).scheduledPush(eq(gitRepoDoc), anyString(), isNull());
        verify(gitRepoPushEventLog, never()).scheduledPush(eq(gitRepoDoc), isNull(), any());
    }

    /// A failure before anything is cloned, such as a missing explorer node,
    /// still logs a failure event.
    @Test
    void testMissingExplorerNodeLogsFailure() {
        when(explorerService.getFromDocRef(any(DocRef.class))).thenReturn(Optional.empty());
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.exportDoc(gitRepoDoc, "Job commit", false))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("No explorer node");

        verify(gitRepoPushEventLog).scheduledPush(eq(gitRepoDoc), isNull(), any(IOException.class));
    }

    /// A push the remote rejects, which JGit doesn't throw for, is an error.
    @Test
    void testRejectedPushIsAnError() {
        final PushResult pushResult = pushResult(
                refUpdate(RemoteRefUpdate.Status.OK, null),
                refUpdate(RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD, null),
                refUpdate(RemoteRefUpdate.Status.REJECTED_OTHER_REASON, "protected branch"));

        assertThatThrownBy(() -> GitRepoStorageServiceImpl.checkPushAccepted(List.of(pushResult)))
                .isInstanceOf(IOException.class)
                .hasMessage("The remote didn't accept the push: "
                            + "refs/heads/main: REJECTED_NONFASTFORWARD, "
                            + "refs/heads/main: REJECTED_OTHER_REASON (protected branch)");
    }

    /// A push whose updates are all OK or up to date is accepted.
    @Test
    void testAcceptedPushIsNotAnError() {
        final PushResult pushResult = pushResult(
                refUpdate(RemoteRefUpdate.Status.OK, null),
                refUpdate(RemoteRefUpdate.Status.UP_TO_DATE, null));

        assertThatCode(() -> GitRepoStorageServiceImpl.checkPushAccepted(List.of(pushResult)))
                .doesNotThrowAnyException();
    }

    private static PushResult pushResult(final RemoteRefUpdate... updates) {
        final PushResult pushResult = mock(PushResult.class);
        when(pushResult.getRemoteUpdates()).thenReturn(List.of(updates));
        return pushResult;
    }

    private static RemoteRefUpdate refUpdate(final RemoteRefUpdate.Status status,
                                             final String message) {
        final RemoteRefUpdate update = mock(RemoteRefUpdate.class);
        when(update.getStatus()).thenReturn(status);
        lenient().when(update.getMessage()).thenReturn(message);
        lenient().when(update.getRemoteName()).thenReturn(Constants.R_HEADS + BRANCH);
        return update;
    }

    private GitRepoStorageServiceImpl createService() {
        return new GitRepoStorageServiceImpl(
                explorerService,
                explorerNodeService,
                importExportSerializer,
                GitRepoConfig::new,
                pathCreator,
                gitRepoDao,
                storedSecrets,
                httpConfigResolver,
                httpClientProviderCache,
                gitRepoPushEventLog);
    }

    private static GitRepoDoc createGitRepoDoc(final String url) {
        return GitRepoDoc.builder()
                .uuid("repo-uuid")
                .name("My repo")
                .url(url)
                .branch(BRANCH)
                .path("")
                .build();
    }

    // Creates a bare remote whose main branch holds one commit with a README,
    // which the push keeps
    private void createRemoteWithInitialCommit() throws Exception {
        Git.init().setBare(true).setInitialBranch(BRANCH).setDirectory(remoteDir.toFile()).call().close();

        final Path seedDir = tempDir.resolve("seed");
        try (final Git seed = Git.cloneRepository()
                .setURI(remoteDir.toUri().toString())
                .setDirectory(seedDir.toFile())
                .call()) {
            seed.checkout().setOrphan(true).setName(BRANCH).call();
            Files.writeString(seedDir.resolve("README.md"), "Test repository");
            seed.add().addFilepattern(".").call();
            seed.commit().setMessage("Initial commit").setCommitter("Test", "").call();
            seed.push().call();
        }
    }

    private String remoteHead() throws IOException {
        try (final Git remote = Git.open(remoteDir.toFile())) {
            final ObjectId head = remote.getRepository().resolve(Constants.R_HEADS + BRANCH);
            return head.getName();
        }
    }
}
