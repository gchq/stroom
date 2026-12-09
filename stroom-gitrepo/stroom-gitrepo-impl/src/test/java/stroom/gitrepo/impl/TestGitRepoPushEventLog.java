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

import stroom.event.logging.api.StroomEventLoggingService;
import stroom.gitrepo.shared.GitRepoDoc;

import event.logging.Data;
import event.logging.EventAction;
import event.logging.ExportEventAction;
import event.logging.OtherObject;
import event.logging.Outcome;
import event.logging.Resource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/// Tests the audit event for a scheduled Git push (gh-6200).
@ExtendWith(MockitoExtension.class)
class TestGitRepoPushEventLog {

    private static final GitRepoDoc GIT_REPO_DOC = GitRepoDoc.builder()
            .uuid("repo-uuid")
            .name("My repo")
            .url("https://someone:secret@git.example.com/content.git")
            .branch("main")
            .path("stroom/content")
            .build();

    @Mock
    private StroomEventLoggingService eventLoggingService;

    /// A pushed commit gives a success event naming the repo, the URL without
    /// its password, the branch, the path and the commit.
    @Test
    void testSuccessfulPush() {
        new GitRepoPushEventLog(eventLoggingService).scheduledPush(GIT_REPO_DOC, "abc123", null);

        final ExportEventAction action = captureAction(
                "Scheduled push of Git repo \"My repo\" to https://git.example.com/content.git");

        assertThat(action.getSource().getObjects())
                .singleElement()
                .isInstanceOfSatisfying(OtherObject.class, object -> {
                    assertThat(object.getId()).isEqualTo("repo-uuid");
                    assertThat(object.getType()).isEqualTo(GitRepoDoc.TYPE);
                    assertThat(object.getName()).isEqualTo("My repo");
                });
        assertThat(action.getDestination().getObjects())
                .singleElement()
                .isInstanceOfSatisfying(Resource.class, resource ->
                        assertThat(resource.getURL()).isEqualTo("https://git.example.com/content.git"));
        assertThat(dataByName(action))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "Branch", "main",
                        "Path", "stroom/content",
                        "Commit", "abc123"));
        assertThat(action.getOutcome()).isNull();
    }

    /// A failed push gives a failure event with the error message and no commit.
    @Test
    void testFailedPush() {
        new GitRepoPushEventLog(eventLoggingService)
                .scheduledPush(GIT_REPO_DOC, null, new RuntimeException("Remote refused"));

        final ExportEventAction action = captureAction(
                "Scheduled push of Git repo \"My repo\" to https://git.example.com/content.git");

        assertThat(dataByName(action)).doesNotContainKey("Commit");
        assertThat(action.getOutcome().isSuccess()).isFalse();
        assertThat(action.getOutcome().getDescription()).isEqualTo("Remote refused");
    }

    /// An error logging the event must not stop the push job.
    @Test
    void testLoggingErrorIsNotThrown() {
        doThrow(new RuntimeException("Logging broken"))
                .when(eventLoggingService)
                .log(anyString(), anyString(), any(EventAction.class));

        final GitRepoPushEventLog gitRepoPushEventLog = new GitRepoPushEventLog(eventLoggingService);
        assertThatCode(() -> gitRepoPushEventLog.scheduledPush(GIT_REPO_DOC, "abc123", null))
                .doesNotThrowAnyException();
    }

    /// User names and passwords never reach the event, even when the password
    /// holds an '@' or a '/'.
    ///
    /// @param url      The URL of the Git repo.
    /// @param expected The URL expected in the event, where null means "".
    @ParameterizedTest
    @CsvSource(value = {
            "https://user:pass@host/repo.git|https://host/repo.git",
            "https://user@host/repo.git|https://host/repo.git",
            "https://user:p@ss@host/repo.git|https://host/repo.git",
            "https://user:p%40ss@host/repo.git|https://host/repo.git",
            "https://user:a/b@host/repo.git|" + GitRepoPushEventLog.UNREADABLE_URL,
            "https://host/repo.git|https://host/repo.git",
            "https://host/path/with@sign.git|https://host/path/with@sign.git",
            "ssh://git@host:22/repo.git|ssh://host:22/repo.git",
            "git@github.com:org/repo.git|github.com:org/repo.git",
            "file:///tmp/remote.git|file:///tmp/remote.git",
            "|"
    }, delimiter = '|')
    void testRemoveUserInfo(final String url, final String expected) {
        assertThat(GitRepoPushEventLog.removeUserInfo(url))
                .isEqualTo(expected == null ? "" : expected)
                .doesNotContain("pass")
                .doesNotContain("p@ss")
                .doesNotContain("a/b");
    }

    /// Credentials that JGit quotes in an error message never reach the event.
    ///
    /// @param url      The URL of the Git repo.
    /// @param message  The error message.
    /// @param expected The message expected in the event.
    @ParameterizedTest
    @CsvSource(value = {
            // Token given as the user name, quoted with the URL
            "https://ghp_abcdefgh123@github.com/org/repo"
            + "|https://ghp_abcdefgh123@github.com/org/repo: not authorized"
            + "|https://github.com/org/repo: not authorized",
            // JGit drops the password when it quotes the URL
            "https://bob:secretpw@host/repo.git"
            + "|https://bob@host/repo.git: Authentication is required"
            + "|https://host/repo.git: Authentication is required",
            // A URL JGit can't parse is quoted whole
            "https://bob:a/bcdef@host/repo.git"
            + "|Invalid remote: https://bob:a/bcdef@host/repo.git"
            + "|Invalid remote: " + GitRepoPushEventLog.UNREADABLE_URL,
            // The password on its own, and a password holding an '@'
            "https://bob:p@sswd@host/repo.git"
            + "|Failed for p@sswd at https://bob:p@sswd@host/repo.git now"
            + "|Failed for *** at https://host/repo.git now",
            // Another URL in the message, not the repo's own
            "https://host/repo.git"
            + "|Redirected to https://other:pw@mirror/repo.git"
            + "|Redirected to https://mirror/repo.git"
    }, delimiter = '|')
    void testRemoveCredentials(final String url, final String message, final String expected) {
        assertThat(GitRepoPushEventLog.removeCredentials(message, url))
                .isEqualTo(expected);
    }

    /// Only the first paragraph of the error, cut to a maximum length, goes in
    /// the event, so a long list of export messages can't fill the audit log.
    @Test
    void testFailureDescriptionIsShortened() {
        final String longLine = "x".repeat(GitRepoPushEventLog.MAX_DESCRIPTION_LENGTH + 500);
        final Outcome firstParagraph = GitRepoPushEventLog.createOutcome(null,
                new IOException("Error pushing to Git\n    Rejected\n\nAdditional information:\n    Exported 'a'"));
        final Outcome capped = GitRepoPushEventLog.createOutcome(null, new IOException(longLine));
        final Outcome noMessage = GitRepoPushEventLog.createOutcome(null, new IOException());

        assertThat(firstParagraph.isSuccess()).isFalse();
        assertThat(firstParagraph.getDescription()).isEqualTo("Error pushing to Git\n    Rejected");
        assertThat(capped.getDescription())
                .hasSize(GitRepoPushEventLog.MAX_DESCRIPTION_LENGTH + 3)
                .endsWith("...");
        assertThat(noMessage.getDescription()).isEqualTo("IOException");
        assertThat(GitRepoPushEventLog.createOutcome(null, null)).isNull();
    }

    private ExportEventAction captureAction(final String expectedDescription) {
        final ArgumentCaptor<EventAction> actionCaptor = ArgumentCaptor.forClass(EventAction.class);
        verify(eventLoggingService).log(
                eq(GitRepoPushEventLog.TYPE_ID),
                eq(expectedDescription),
                actionCaptor.capture());
        assertThat(actionCaptor.getValue()).isInstanceOf(ExportEventAction.class);
        return (ExportEventAction) actionCaptor.getValue();
    }

    private static Map<String, String> dataByName(final ExportEventAction action) {
        return action.getData()
                .stream()
                .collect(Collectors.toMap(Data::getName, Data::getValue));
    }
}
