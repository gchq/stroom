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
import stroom.importexport.shared.ImportState;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.io.PathCreator;
import stroom.util.jersey.HttpClientProviderCache;
import stroom.util.shared.Message;
import stroom.util.shared.Severity;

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
import java.util.Set;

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

/// Tests the audit event logged when a Git repository is pushed (gh-6200),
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
    private GitRepoEventLog gitRepoEventLog;
    @Mock
    private SecurityContext securityContext;

    @TempDir
    private Path tempDir;

    private Path remoteDir;
    private GitRepoDoc gitRepoDoc;

    // What the mocked export writes into the clone; null writes nothing
    private String exportedContent;
    // The errors the mocked export reports
    private List<Message> exportErrors = List.of();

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
        lenient().when(securityContext.hasDocumentPermission(any(DocRef.class), any(DocumentPermission.class)))
                .thenReturn(true);

        lenient().when(importExportSerializer.writeWithoutDocumentEvents(
                        any(), any(Path.class), any(), any(), anyBoolean()))
                .thenAnswer(invocation -> {
                    final Path exportDir = invocation.getArgument(1);
                    if (exportedContent != null) {
                        Files.writeString(exportDir.resolve(CONTENT_FILE), exportedContent);
                    }
                    final ExportSummary exportSummary = new ExportSummary();
                    exportSummary.setMessages(new ArrayList<>(exportErrors));
                    return exportSummary;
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
        verify(gitRepoEventLog).push(gitRepoDoc, true, remoteHead, null);
        verify(gitRepoEventLog, never()).push(eq(gitRepoDoc), eq(true), isNull(), any());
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

        verifyNoInteractions(gitRepoEventLog);
    }

    /// A job push to a remote that doesn't exist logs one failure event.
    @Test
    void testFailedScheduledPushLogsFailure() {
        final GitRepoDoc missingRemote = createGitRepoDoc(tempDir.resolve("missing.git").toUri().toString());
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.exportDoc(missingRemote, "Job commit", false))
                .isInstanceOf(IOException.class);

        final ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(gitRepoEventLog).push(eq(missingRemote), eq(true), isNull(), exceptionCaptor.capture());
        assertThat(exceptionCaptor.getValue()).isInstanceOf(IOException.class);
    }

    /// The job runs every minute, so a scheduled push that keeps failing the
    /// same way is audited once, not on every run; a push from the UI always is.
    @Test
    void testRepeatedScheduledFailureIsAuditedOnce() {
        final GitRepoDoc missingRemote = createGitRepoDoc(tempDir.resolve("missing.git").toUri().toString());
        final GitRepoStorageServiceImpl service = createService();

        for (int run = 0; run < 3; run++) {
            assertThatThrownBy(() -> service.exportDoc(missingRemote, "Job commit", false))
                    .isInstanceOf(IOException.class);
        }
        assertThatThrownBy(() -> service.exportDoc(missingRemote, "UI commit", true))
                .isInstanceOf(IOException.class);

        verify(gitRepoEventLog).push(eq(missingRemote), eq(true), isNull(), any(IOException.class));
        verify(gitRepoEventLog).push(eq(missingRemote), eq(false), isNull(), any(IOException.class));
    }

    /// A push from the UI logs a success event that isn't marked as scheduled.
    ///
    /// @throws IOException if the push fails.
    @Test
    void testPushFromUiLogsSuccess() throws IOException {
        exportedContent = "changed";

        createService().exportDoc(gitRepoDoc, "UI commit", true);

        final String remoteHead = remoteHead();
        verify(gitRepoEventLog).push(gitRepoDoc, false, remoteHead, null);
        verify(gitRepoEventLog, never()).push(eq(gitRepoDoc), anyBoolean(), isNull(), any());
        verify(gitRepoDao).storeHash(gitRepoDoc.getUuid(), remoteHead);
    }

    /// A failed push from the UI logs a failure event (gh-6200), rather than
    /// the success the REST resource used to log as it returns the error.
    @Test
    void testFailedPushFromUiLogsFailure() {
        final GitRepoDoc missingRemote = createGitRepoDoc(tempDir.resolve("missing.git").toUri().toString());
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.exportDoc(missingRemote, "UI commit", true))
                .isInstanceOf(IOException.class);

        verify(gitRepoEventLog).push(eq(missingRemote), eq(false), isNull(), any(IOException.class));
    }

    /// A push from the UI with nothing to push isn't an error: the user is told
    /// and it's audited as a push with nothing to push.
    ///
    /// @throws IOException if the push fails.
    @Test
    void testPushFromUiWithNoChangesLogsNothingToPush() throws IOException {
        final List<Message> messages = createService().exportDoc(gitRepoDoc, "UI commit", true);

        assertThat(messages)
                .extracting(Message::getMessage)
                .contains("No changes, so nothing was pushed to Git");
        verify(gitRepoEventLog).nothingToPush(gitRepoDoc);
        verify(gitRepoEventLog, never()).push(any(), anyBoolean(), any(), any());
    }

    /// A document that fails to export would be deleted from the remote, so
    /// nothing is pushed and the push is audited as failed.
    ///
    /// @throws IOException if the remote can't be read.
    @Test
    void testExportErrorStopsPush() throws IOException {
        exportedContent = "changed";
        exportErrors = List.of(new Message(Severity.ERROR, "Failed to export 'Broken feed': Bad XML"));
        final String headBefore = remoteHead();
        final GitRepoStorageServiceImpl service = createService();

        // Just the refusal, not a line for every exported document
        assertThatThrownBy(() -> service.exportDoc(gitRepoDoc, "Job commit", false))
                .isInstanceOf(IOException.class)
                .hasMessage("Export to disk failed, so nothing was pushed: "
                            + "Failed to export 'Broken feed': Bad XML");

        assertThat(remoteHead()).isEqualTo(headBefore);
        verify(gitRepoEventLog).push(eq(gitRepoDoc), eq(true), isNull(), any(IOException.class));
    }

    /// A user who can't see every document under the repo can't push, as the
    /// documents they can't see would be deleted from the remote.
    ///
    /// @throws IOException if the remote can't be read.
    @Test
    void testHiddenDocumentStopsPush() throws IOException {
        exportedContent = "changed";
        final DocRef hidden = new DocRef("Feed", "hidden-uuid", "Hidden feed");
        when(explorerNodeService.getChildren(any(DocRef.class)))
                .thenAnswer(invocation -> GitRepoDoc.TYPE.equals(invocation.<DocRef>getArgument(0).getType())
                        ? List.of(ExplorerNode.builder().docRef(hidden).build())
                        : List.of());
        when(securityContext.hasDocumentPermission(hidden, DocumentPermission.VIEW)).thenReturn(false);
        final String headBefore = remoteHead();
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.exportDoc(gitRepoDoc, "UI commit", true))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("You can't view 1 of the documents under this Git repository");

        assertThat(remoteHead()).isEqualTo(headBefore);
        verify(gitRepoEventLog).push(eq(gitRepoDoc), eq(false), isNull(), any(IOException.class));
        verify(importExportSerializer, never()).writeWithoutDocumentEvents(any(), any(), any(), any(), anyBoolean());
    }

    /// A pull logs one success event.
    ///
    /// @throws IOException if the pull fails.
    @Test
    void testPullLogsSuccess() throws IOException {
        when(importExportSerializer.read(any(Path.class), any(), any()))
                .thenReturn(Set.of(new DocRef("Feed", "feed-uuid", "My feed")));

        final List<Message> messages = createService().importDoc(gitRepoDoc, false, true);

        assertThat(messages)
                .extracting(Message::getMessage)
                .contains("Imported 'My feed'");
        verify(gitRepoEventLog).pull(gitRepoDoc, true, remoteHead(), null);
        verify(gitRepoDao).storeHash(gitRepoDoc.getUuid(), remoteHead());
    }

    /// A document that fails to import is reported to the user, and the pull
    /// is audited as failed, though the import carried on (gh-6200).
    ///
    /// @throws IOException if the pull fails.
    @Test
    void testPullWithImportErrorLogsFailure() throws IOException {
        when(importExportSerializer.read(any(Path.class), any(), any()))
                .thenAnswer(invocation -> {
                    final List<ImportState> importStates = invocation.getArgument(1);
                    final ImportState broken = new ImportState(
                            new DocRef("Feed", "broken-uuid", "Broken feed"), "Broken_feed.Feed.node");
                    broken.addMessage(Severity.ERROR, "Bad XML");
                    importStates.add(broken);
                    importStates.add(new ImportState(
                            new DocRef("Feed", "good-uuid", "Good feed"), "Good_feed.Feed.node"));
                    return Set.of();
                });

        final List<Message> messages = createService().importDoc(gitRepoDoc, false, false);

        assertThat(messages)
                .filteredOn(message -> message.getSeverity() == Severity.ERROR)
                .extracting(Message::getMessage)
                .containsExactly("Failed to import 'Broken feed': Bad XML");
        final ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(gitRepoEventLog).pull(eq(gitRepoDoc), eq(false), eq(remoteHead()), exceptionCaptor.capture());
        assertThat(exceptionCaptor.getValue())
                .hasMessage("Failed to import 'Broken feed': Bad XML");
        // Not up to date with the commit, so check for updates still shows it
        verify(gitRepoDao, never()).storeHash(anyString(), anyString());
    }

    /// A pull from a remote that doesn't exist logs one failure event.
    @Test
    void testFailedPullLogsFailure() {
        final GitRepoDoc missingRemote = createGitRepoDoc(tempDir.resolve("missing.git").toUri().toString());
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.importDoc(missingRemote, false, true))
                .isInstanceOf(IOException.class);

        verify(gitRepoEventLog).pull(eq(missingRemote), eq(true), isNull(), any(IOException.class));
    }

    /// A check for updates logs one success event, saying what it found.
    ///
    /// @throws IOException if the check fails.
    @Test
    void testCheckForUpdatesLogsSuccess() throws IOException {
        final boolean updatesAvailable = createService().areUpdatesAvailable(null, gitRepoDoc, false);

        verify(gitRepoEventLog).checkForUpdates(gitRepoDoc, false, updatesAvailable, null);
    }

    /// A check for updates against a remote that doesn't exist logs one
    /// failure event.
    @Test
    void testFailedCheckForUpdatesLogsFailure() {
        final GitRepoDoc missingRemote = createGitRepoDoc(tempDir.resolve("missing.git").toUri().toString());
        final GitRepoStorageServiceImpl service = createService();

        assertThatThrownBy(() -> service.areUpdatesAvailable(null, missingRemote, true))
                .isInstanceOf(IOException.class);

        verify(gitRepoEventLog).checkForUpdates(eq(missingRemote), eq(true), isNull(), any(IOException.class));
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

        verify(gitRepoEventLog).push(eq(gitRepoDoc), eq(true), anyString(), isNull());
        verify(gitRepoEventLog, never()).push(eq(gitRepoDoc), eq(true), isNull(), any());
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

        verify(gitRepoEventLog).push(eq(gitRepoDoc), eq(true), isNull(), any(IOException.class));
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
                gitRepoEventLog,
                securityContext,
                new ScheduledPushFailures());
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
