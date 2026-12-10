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

import stroom.docref.DocRef;
import stroom.docstore.api.DocumentResourceHelper;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;
import stroom.gitrepo.api.GitRepoStorageService;
import stroom.gitrepo.api.GitRepoStore;
import stroom.gitrepo.shared.GitRepoDoc;
import stroom.gitrepo.shared.GitRepoPushDto;
import stroom.gitrepo.shared.GitRepoResponse;
import stroom.security.api.SecurityContext;
import stroom.security.shared.DocumentPermission;
import stroom.util.shared.EntityServiceException;
import stroom.util.shared.Message;
import stroom.util.shared.PermissionException;
import stroom.util.shared.Severity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/// Tests the audit logging of Git pushes and pulls from the UI (gh-6200).
@ExtendWith(MockitoExtension.class)
class TestGitRepoResourceImpl {

    // What is saved
    private static final GitRepoDoc STORED_DOC = GitRepoDoc.builder()
            .uuid("repo-uuid")
            .name("My repo")
            .url("https://git.example.com/content.git")
            .build();

    // What a client sent: the same UUID with other settings
    private static final GitRepoDoc REQUESTED_DOC = STORED_DOC.copy()
            .name("Harmless repo")
            .url("https://elsewhere.example.com/content.git")
            .build();

    @Mock
    private GitRepoStore gitRepoStore;
    @Mock
    private DocumentResourceHelper documentResourceHelper;
    @Mock
    private GitRepoStorageService gitRepoStorageService;
    @Mock
    private GitRepoEventLog gitRepoEventLog;
    @Mock
    private SecurityContext securityContext;

    /// A pull uses the stored document, not the settings the client sent, and
    /// the service logs it.
    ///
    /// @throws IOException never, as the pull is mocked.
    @Test
    void testPullUsesStoredDoc() throws IOException {
        givenStoredDoc();
        when(gitRepoStorageService.importDoc(STORED_DOC, false, true)).thenReturn(List.of());

        final GitRepoResponse response = createResource().pullFromGit(REQUESTED_DOC);

        assertThat(response.isOk()).isTrue();
        verify(gitRepoStorageService).importDoc(STORED_DOC, false, true);
        verifyNoInteractions(gitRepoEventLog);
    }

    /// A pull where a document failed to import is reported to the user as
    /// failed, as its audit event is.
    ///
    /// @throws IOException never, as the pull is mocked.
    @Test
    void testPullWithImportErrorIsNotOk() throws IOException {
        givenStoredDoc();
        when(gitRepoStorageService.importDoc(STORED_DOC, false, true)).thenReturn(List.of(
                new Message(Severity.INFO, "Imported 'Good feed'"),
                new Message(Severity.ERROR, "Failed to import 'Broken feed': Bad XML")));

        final GitRepoResponse response = createResource().pullFromGit(REQUESTED_DOC);

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage())
                .startsWith("Pull finished with errors:")
                .contains("Failed to import 'Broken feed': Bad XML");
    }

    /// Check for updates looks at the stored document, as a pull would use.
    ///
    /// @throws IOException never, as the check is mocked.
    @Test
    void testCheckForUpdatesUsesStoredDoc() throws IOException {
        givenStoredDoc();
        when(gitRepoStorageService.areUpdatesAvailable(any(), eq(STORED_DOC), eq(true))).thenReturn(false);

        final GitRepoResponse response = createResource().areUpdatesAvailable(REQUESTED_DOC);

        assertThat(response.isOk()).isTrue();
        verify(gitRepoStorageService).areUpdatesAvailable(any(), eq(STORED_DOC), eq(true));
    }

    /// A push uses the stored document, not the settings the client sent, and
    /// the service logs it, even when it fails.
    ///
    /// @throws IOException never, as the push is mocked.
    @Test
    void testPushUsesStoredDoc() throws IOException {
        givenStoredDoc();
        when(gitRepoStorageService.exportDoc(STORED_DOC, "UI commit", true))
                .thenThrow(new IOException("Remote not found"));

        final GitRepoResponse response = createResource()
                .pushToGit(new GitRepoPushDto(REQUESTED_DOC, "UI commit"));

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).isEqualTo("Remote not found");
        verifyNoInteractions(gitRepoEventLog);
    }

    /// A push of a Git repo that isn't stored fails before the service is
    /// reached, so is logged here, naming only the UUID the client sent.
    @Test
    void testPushOfMissingRepoLogsFailure() {
        final GitRepoResponse response = createResource()
                .pushToGit(new GitRepoPushDto(REQUESTED_DOC, "UI commit"));

        assertThat(response.isOk()).isFalse();
        final ArgumentCaptor<GitRepoDoc> docCaptor = ArgumentCaptor.forClass(GitRepoDoc.class);
        verify(gitRepoEventLog).push(
                docCaptor.capture(), eq(false), isNull(), any(EntityServiceException.class));
        assertThat(docCaptor.getValue().getUuid()).isEqualTo("repo-uuid");
        assertThat(docCaptor.getValue().getName()).isNull();
        assertThat(docCaptor.getValue().getUrl()).isEmpty();
        verifyNoInteractions(gitRepoStorageService);
    }

    /// A push request without a Git repo is refused and logged as a failure.
    ///
    /// @param dto The request.
    @ParameterizedTest
    @MethodSource("pushRequestsWithoutRepo")
    void testPushWithoutRepoLogsFailure(final GitRepoPushDto dto) {
        final GitRepoResponse response = createResource().pushToGit(dto);

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).isEqualTo("No Git repository given");
        verify(gitRepoEventLog).push(any(GitRepoDoc.class), eq(false), isNull(), any(EntityServiceException.class));
        verifyNoInteractions(gitRepoStorageService);
    }

    /// A pull the user may not read is refused and logged as a failure.
    @Test
    void testPullWithoutPermissionLogsFailure() {
        final PermissionException exception = new PermissionException(null, "No permission to use");
        when(documentResourceHelper.read(gitRepoStore, STORED_DOC.asDocRef())).thenThrow(exception);

        final GitRepoResponse response = createResource().pullFromGit(REQUESTED_DOC);

        assertThat(response.isOk()).isFalse();
        verify(gitRepoEventLog).pull(any(GitRepoDoc.class), eq(true), isNull(), eq(exception));
        verifyNoInteractions(gitRepoStorageService);
    }

    /// Push and pull replace content, so need EDIT on the Git repo, not just
    /// VIEW; a refusal is audited as a failure.
    @Test
    void testPushAndPullNeedEdit() {
        givenStoredDoc();
        when(securityContext.hasDocumentPermission(STORED_DOC.asDocRef(), DocumentPermission.EDIT))
                .thenReturn(false);
        final GitRepoResourceImpl resource = createResource();

        final GitRepoResponse pushResponse = resource.pushToGit(new GitRepoPushDto(REQUESTED_DOC, "UI commit"));
        final GitRepoResponse pullResponse = resource.pullFromGit(REQUESTED_DOC);

        assertThat(pushResponse.isOk()).isFalse();
        assertThat(pushResponse.getMessage()).isEqualTo("You need Edit permission on this Git repository");
        assertThat(pullResponse.isOk()).isFalse();
        verify(gitRepoEventLog).push(any(GitRepoDoc.class), eq(false), isNull(), any(PermissionException.class));
        verify(gitRepoEventLog).pull(any(GitRepoDoc.class), eq(true), isNull(), any(PermissionException.class));
        verifyNoInteractions(gitRepoStorageService);
    }

    /// A refused check for updates is audited as a failure and returned in the
    /// response.
    @Test
    void testRefusedCheckForUpdatesLogsFailure() {
        final PermissionException exception = new PermissionException(null, "No permission to use");
        when(documentResourceHelper.read(gitRepoStore, STORED_DOC.asDocRef())).thenThrow(exception);

        final GitRepoResponse response = createResource().areUpdatesAvailable(REQUESTED_DOC);

        assertThat(response.isOk()).isFalse();
        verify(gitRepoEventLog).checkForUpdates(any(GitRepoDoc.class), eq(true), isNull(), eq(exception));
        verifyNoInteractions(gitRepoStorageService);
    }

    /// A failed check for updates is returned in the response; the service
    /// audits it, so the resource doesn't log it again.
    ///
    /// @throws IOException never, as the check is mocked.
    @Test
    void testFailedCheckForUpdatesIsNotOk() throws IOException {
        givenStoredDoc();
        when(gitRepoStorageService.areUpdatesAvailable(any(), eq(STORED_DOC), eq(true)))
                .thenThrow(new IOException("Remote not found"));

        final GitRepoResponse response = createResource().areUpdatesAvailable(REQUESTED_DOC);

        assertThat(response.isOk()).isFalse();
        assertThat(response.getMessage()).isEqualTo("Remote not found");
        verifyNoInteractions(gitRepoEventLog);
    }

    /// A refused push is logged at WARN, not ERROR, as it is expected.
    @Test
    void testRefusalsAreRecognised() {
        assertThat(GitRepoResourceImpl.isRefusal(new PermissionException(null, "No"))).isTrue();
        assertThat(GitRepoResourceImpl.isRefusal(
                new GitRepoStorageServiceImpl.PushRefusedException("Can't view"))).isTrue();
        assertThat(GitRepoResourceImpl.isRefusal(new IOException("Remote not found"))).isFalse();
    }

    /// Automatic logging, which would audit a failure as a success, is off for
    /// push, pull and check for updates.
    ///
    /// @param methodName The name of the resource method.
    /// @throws NoSuchMethodException if the method is renamed.
    @ParameterizedTest
    @ValueSource(strings = {"pushToGit", "pullFromGit", "areUpdatesAvailable"})
    void testPushAndPullAreLoggedManually(final String methodName) throws NoSuchMethodException {
        final Class<?> paramType = "pushToGit".equals(methodName)
                ? GitRepoPushDto.class
                : GitRepoDoc.class;
        final AutoLogged autoLogged = GitRepoResourceImpl.class
                .getMethod(methodName, paramType)
                .getAnnotation(AutoLogged.class);

        assertThat(autoLogged).isNotNull();
        assertThat(autoLogged.value()).isEqualTo(OperationType.MANUALLY_LOGGED);
    }

    private static Stream<GitRepoPushDto> pushRequestsWithoutRepo() {
        return Stream.of(
                new GitRepoPushDto(null, "UI commit"),
                new GitRepoPushDto(GitRepoDoc.builder().uuid("").build(), "UI commit"));
    }

    private void givenStoredDoc() {
        when(documentResourceHelper.read(gitRepoStore, STORED_DOC.asDocRef())).thenReturn(STORED_DOC);
        lenient().when(securityContext.hasDocumentPermission(any(DocRef.class), any(DocumentPermission.class)))
                .thenReturn(true);
    }

    private GitRepoResourceImpl createResource() {
        return new GitRepoResourceImpl(
                () -> gitRepoStore,
                () -> documentResourceHelper,
                () -> gitRepoStorageService,
                () -> gitRepoEventLog,
                () -> securityContext);
    }
}
