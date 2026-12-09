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

import stroom.docstore.api.DocumentResourceHelper;
import stroom.event.logging.rs.api.AutoLogged;
import stroom.event.logging.rs.api.AutoLogged.OperationType;
import stroom.gitrepo.api.GitRepoStorageService;
import stroom.gitrepo.api.GitRepoStore;
import stroom.gitrepo.shared.GitRepoDoc;
import stroom.gitrepo.shared.GitRepoPushDto;
import stroom.gitrepo.shared.GitRepoResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/// Tests the audit logging of Git pushes and pulls from the UI (gh-6200).
@ExtendWith(MockitoExtension.class)
class TestGitRepoResourceImpl {

    private static final GitRepoDoc GIT_REPO_DOC = GitRepoDoc.builder()
            .uuid("repo-uuid")
            .name("My repo")
            .url("https://git.example.com/content.git")
            .build();

    @Mock
    private GitRepoStore gitRepoStore;
    @Mock
    private DocumentResourceHelper documentResourceHelper;
    @Mock
    private GitRepoStorageService gitRepoStorageService;
    @Mock
    private GitRepoEventLog gitRepoEventLog;

    /// A failed pull is returned to the UI as a response, but audited as a failure.
    ///
    /// @throws IOException never, as the pull is mocked.
    @Test
    void testFailedPullLogsFailure() throws IOException {
        final IOException exception = new IOException("Remote not found");
        when(gitRepoStorageService.importDoc(GIT_REPO_DOC, false)).thenThrow(exception);

        final GitRepoResponse response = createResource().pullFromGit(GIT_REPO_DOC);

        assertThat(response.isOk()).isFalse();
        verify(gitRepoEventLog).pull(GIT_REPO_DOC, exception);
    }

    /// A pull that works is audited as a success.
    ///
    /// @throws IOException never, as the pull is mocked.
    @Test
    void testPullLogsSuccess() throws IOException {
        when(gitRepoStorageService.importDoc(GIT_REPO_DOC, false)).thenReturn(List.of());

        final GitRepoResponse response = createResource().pullFromGit(GIT_REPO_DOC);

        assertThat(response.isOk()).isTrue();
        verify(gitRepoEventLog).pull(GIT_REPO_DOC, null);
    }

    /// The resource logs nothing for a push, as GitRepoStorageService logs it.
    ///
    /// @throws IOException never, as the push is mocked.
    @Test
    void testPushIsNotLoggedHere() throws IOException {
        when(gitRepoStorageService.exportDoc(GIT_REPO_DOC, "UI commit", true))
                .thenThrow(new IOException("Remote not found"));

        final GitRepoResponse response = createResource()
                .pushToGit(new GitRepoPushDto(GIT_REPO_DOC, "UI commit"));

        assertThat(response.isOk()).isFalse();
        verifyNoInteractions(gitRepoEventLog);
    }

    /// Automatic logging, which would audit a failure as a success, is off for
    /// push and pull.
    ///
    /// @param methodName The name of the resource method.
    /// @throws NoSuchMethodException if the method is renamed.
    @ParameterizedTest
    @ValueSource(strings = {"pushToGit", "pullFromGit"})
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

    private GitRepoResourceImpl createResource() {
        return new GitRepoResourceImpl(
                () -> gitRepoStore,
                () -> documentResourceHelper,
                () -> gitRepoStorageService,
                () -> gitRepoEventLog);
    }
}
