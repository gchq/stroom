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
import stroom.gitrepo.api.GitRepoStorageService;
import stroom.gitrepo.api.GitRepoStore;
import stroom.gitrepo.shared.GitRepoDoc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/// Tests the job that pushes Git repositories.
@ExtendWith(MockitoExtension.class)
class TestGitRepoPushExecutor {

    @Mock
    private GitRepoStore gitRepoStore;
    @Mock
    private GitRepoStorageService gitRepoStorageService;

    /// A RuntimeException pushing one repo, e.g. storing the commit ID after a
    /// push, doesn't stop the next repo being pushed.
    ///
    /// @throws IOException never, as the push is mocked.
    @Test
    void testRuntimeExceptionDoesNotStopOtherRepos() throws IOException {
        final GitRepoDoc repoA = createGitRepoDoc("a-uuid", "Repo A");
        final GitRepoDoc repoB = createGitRepoDoc("b-uuid", "Repo B");
        final DocRef docRefA = repoA.asDocRef();
        final DocRef docRefB = repoB.asDocRef();
        when(gitRepoStore.list()).thenReturn(List.of(docRefA, docRefB));
        when(gitRepoStore.readDocument(docRefA)).thenReturn(repoA);
        when(gitRepoStore.readDocument(docRefB)).thenReturn(repoB);
        when(gitRepoStorageService.exportDoc(eq(repoA), anyString(), eq(false)))
                .thenThrow(new RuntimeException("Database down"));

        new GitRepoPushExecutor(gitRepoStore, gitRepoStorageService).exec();

        verify(gitRepoStorageService).exportDoc(eq(repoB), anyString(), eq(false));
    }

    private static GitRepoDoc createGitRepoDoc(final String uuid, final String name) {
        return GitRepoDoc.builder()
                .uuid(uuid)
                .name(name)
                .url("https://host/" + name + ".git")
                .autoPush(true)
                .build();
    }
}
