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
import event.logging.ImportEventAction;
import event.logging.OtherObject;
import event.logging.Outcome;
import event.logging.Resource;
import event.logging.ViewEventAction;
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
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/// Tests the audit events for Git pushes and pulls (gh-6200).
@ExtendWith(MockitoExtension.class)
class TestGitRepoEventLog {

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
        new GitRepoEventLog(eventLoggingService).push(GIT_REPO_DOC, true, "abc123", null);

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
        new GitRepoEventLog(eventLoggingService)
                .push(GIT_REPO_DOC, true, null, new RuntimeException("Remote refused"));

        final ExportEventAction action = captureAction(
                "Scheduled push of Git repo \"My repo\" to https://git.example.com/content.git");

        assertThat(dataByName(action)).doesNotContainKey("Commit");
        assertThat(action.getOutcome().isSuccess()).isFalse();
        assertThat(action.getOutcome().getDescription()).isEqualTo("Remote refused");
    }

    /// A push from the UI is described as a push, not a scheduled one.
    @Test
    void testPushFromUi() {
        new GitRepoEventLog(eventLoggingService).push(GIT_REPO_DOC, false, "abc123", null);

        final ExportEventAction action = captureAction(
                "Push of Git repo \"My repo\" to https://git.example.com/content.git");

        assertThat(action.getOutcome()).isNull();
    }

    /// A pull gives an import event from the URL, without its password, to the
    /// repo, keeping the type it had when it was logged automatically.
    @Test
    void testSuccessfulPull() {
        new GitRepoEventLog(eventLoggingService).pull(GIT_REPO_DOC, true, "abc123", null);

        final ImportEventAction action = capturePullAction(
                "Pull of Git repo \"My repo\" from https://git.example.com/content.git");

        assertThat(action.getSource().getObjects())
                .singleElement()
                .isInstanceOfSatisfying(Resource.class, resource ->
                        assertThat(resource.getURL()).isEqualTo("https://git.example.com/content.git"));
        assertThat(action.getDestination().getObjects())
                .singleElement()
                .isInstanceOfSatisfying(OtherObject.class, object -> {
                    assertThat(object.getId()).isEqualTo("repo-uuid");
                    assertThat(object.getName()).isEqualTo("My repo");
                });
        assertThat(action.getData())
                .extracting(Data::getName, Data::getValue)
                .contains(tuple("Commit", "abc123"));
        assertThat(action.getOutcome()).isNull();
    }

    /// A failed pull gives a failure event, without credentials in the error.
    @Test
    void testFailedPull() {
        new GitRepoEventLog(eventLoggingService).pull(GIT_REPO_DOC, true, null, new RuntimeException(
                "https://someone:secret@git.example.com/content.git: not authorized"));

        final ImportEventAction action = capturePullAction(
                "Pull of Git repo \"My repo\" from https://git.example.com/content.git");

        assertThat(action.getOutcome().isSuccess()).isFalse();
        assertThat(action.getOutcome().getDescription())
                .isEqualTo("https://git.example.com/content.git: not authorized");
    }

    /// A pull by the content store says so.
    @Test
    void testContentStorePull() {
        new GitRepoEventLog(eventLoggingService).pull(GIT_REPO_DOC, false, null, null);

        capturePullAction("Content store pull of Git repo \"My repo\" from https://git.example.com/content.git");
    }

    /// A check for updates gives a view event of the repo and its URL, without
    /// its password, saying whether updates were found.
    @Test
    void testSuccessfulCheckForUpdates() {
        new GitRepoEventLog(eventLoggingService).checkForUpdates(GIT_REPO_DOC, true, true, null);

        final ViewEventAction action = captureCheckAction(
                "Check for updates of Git repo \"My repo\" from https://git.example.com/content.git");

        assertThat(action.getObjects())
                .anySatisfy(object -> assertThat(object).isInstanceOfSatisfying(OtherObject.class, other ->
                        assertThat(other.getId()).isEqualTo("repo-uuid")))
                .anySatisfy(object -> assertThat(object).isInstanceOfSatisfying(Resource.class, resource ->
                        assertThat(resource.getURL()).isEqualTo("https://git.example.com/content.git")));
        assertThat(action.getData())
                .extracting(Data::getName, Data::getValue)
                .contains(tuple("UpdatesAvailable", "true"));
        assertThat(action.getOutcome()).isNull();
    }

    /// A failed check for updates by the content store gives a failure event,
    /// without credentials in the error, and doesn't say whether updates exist.
    @Test
    void testFailedContentStoreCheckForUpdates() {
        new GitRepoEventLog(eventLoggingService).checkForUpdates(GIT_REPO_DOC, false, null, new RuntimeException(
                "https://someone:secret@git.example.com/content.git: not authorized"));

        final ViewEventAction action = captureCheckAction("Content store check for updates of Git repo "
                                                          + "\"My repo\" from https://git.example.com/content.git");

        assertThat(action.getOutcome().isSuccess()).isFalse();
        assertThat(action.getOutcome().getDescription())
                .isEqualTo("https://git.example.com/content.git: not authorized");
        assertThat(action.getData())
                .extracting(Data::getName)
                .doesNotContain("UpdatesAvailable");
    }

    /// A push from the UI with nothing to push is a success with no commit.
    @Test
    void testNothingToPush() {
        new GitRepoEventLog(eventLoggingService).nothingToPush(GIT_REPO_DOC);

        final ExportEventAction action = captureAction(
                "Push of Git repo \"My repo\" to https://git.example.com/content.git: nothing to push");

        assertThat(dataByName(action)).doesNotContainKey("Commit");
        assertThat(action.getOutcome()).isNull();
    }

    /// A request that failed before the stored document was read names the
    /// repo by its UUID, or says none was given.
    @Test
    void testPushOfUnknownRepo() {
        final RuntimeException exception = new RuntimeException("Not found");
        final GitRepoEventLog gitRepoEventLog = new GitRepoEventLog(eventLoggingService);
        gitRepoEventLog.push(GitRepoDoc.builder().uuid("some-uuid").build(), false, null, exception);
        gitRepoEventLog.push(GitRepoDoc.builder().uuid("").build(), false, null, exception);

        verify(eventLoggingService).log(
                eq(GitRepoEventLog.TYPE_ID), eq("Push of Git repo some-uuid"), any(EventAction.class));
        verify(eventLoggingService).log(
                eq(GitRepoEventLog.TYPE_ID),
                eq("Push of Git repo " + GitRepoEventLog.UNKNOWN_REPO),
                any(EventAction.class));
    }

    /// An error logging the event must not stop the push job.
    @Test
    void testLoggingErrorIsNotThrown() {
        doThrow(new RuntimeException("Logging broken"))
                .when(eventLoggingService)
                .log(anyString(), anyString(), any(EventAction.class));

        final GitRepoEventLog gitRepoEventLog = new GitRepoEventLog(eventLoggingService);
        assertThatCode(() -> gitRepoEventLog.push(GIT_REPO_DOC, true, "abc123", null))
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
            // A / in the password must not make it look like an scp-like URL
            "https://user:pa/ss@host/repo.git|" + GitRepoEventLog.UNREADABLE_URL,
            "https://user@host/repo.git|https://host/repo.git",
            "https://user:p@ss@host/repo.git|https://host/repo.git",
            "https://user:p%40ss@host/repo.git|https://host/repo.git",
            "https://user:a/b@host/repo.git|" + GitRepoEventLog.UNREADABLE_URL,
            "https://host/repo.git|https://host/repo.git",
            "https://host/path/with@sign.git|https://host/path/with@sign.git",
            "ssh://git@host:22/repo.git|ssh://host:22/repo.git",
            "git@github.com:org/repo.git|github.com:org/repo.git",
            "file:///tmp/remote.git|file:///tmp/remote.git",
            "|"
    }, delimiter = '|')
    void testRemoveUserInfo(final String url, final String expected) {
        assertThat(GitRepoEventLog.removeUserInfo(url))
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
            + "|Invalid remote: " + GitRepoEventLog.UNREADABLE_URL,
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
        assertThat(GitRepoEventLog.removeCredentials(message, url))
                .isEqualTo(expected);
    }

    /// Only the first paragraph of the error, cut to a maximum length, goes in
    /// the event, so a long list of export messages can't fill the audit log.
    @Test
    void testFailureDescriptionIsShortened() {
        final String longLine = "x".repeat(GitRepoEventLog.MAX_DESCRIPTION_LENGTH + 500);
        final Outcome firstParagraph = GitRepoEventLog.createOutcome(null,
                new IOException("Error pushing to Git\n    Rejected\n\nAdditional information:\n    Exported 'a'"));
        final Outcome capped = GitRepoEventLog.createOutcome(null, new IOException(longLine));
        final Outcome noMessage = GitRepoEventLog.createOutcome(null, new IOException());

        assertThat(firstParagraph.isSuccess()).isFalse();
        assertThat(firstParagraph.getDescription()).isEqualTo("Error pushing to Git\n    Rejected");
        assertThat(capped.getDescription())
                .hasSize(GitRepoEventLog.MAX_DESCRIPTION_LENGTH + 3)
                .endsWith("...");
        assertThat(noMessage.getDescription()).isEqualTo("IOException");
        assertThat(GitRepoEventLog.createOutcome(null, null)).isNull();
    }

    private ExportEventAction captureAction(final String expectedDescription) {
        final ArgumentCaptor<EventAction> actionCaptor = ArgumentCaptor.forClass(EventAction.class);
        verify(eventLoggingService).log(
                eq(GitRepoEventLog.TYPE_ID),
                eq(expectedDescription),
                actionCaptor.capture());
        assertThat(actionCaptor.getValue()).isInstanceOf(ExportEventAction.class);
        return (ExportEventAction) actionCaptor.getValue();
    }

    private ImportEventAction capturePullAction(final String expectedDescription) {
        final ArgumentCaptor<EventAction> actionCaptor = ArgumentCaptor.forClass(EventAction.class);
        verify(eventLoggingService).log(
                eq(GitRepoEventLog.PULL_TYPE_ID),
                eq(expectedDescription),
                actionCaptor.capture());
        assertThat(actionCaptor.getValue()).isInstanceOf(ImportEventAction.class);
        return (ImportEventAction) actionCaptor.getValue();
    }

    private ViewEventAction captureCheckAction(final String expectedDescription) {
        final ArgumentCaptor<EventAction> actionCaptor = ArgumentCaptor.forClass(EventAction.class);
        verify(eventLoggingService).log(
                eq(GitRepoEventLog.CHECK_FOR_UPDATES_TYPE_ID),
                eq(expectedDescription),
                actionCaptor.capture());
        assertThat(actionCaptor.getValue()).isInstanceOf(ViewEventAction.class);
        return (ViewEventAction) actionCaptor.getValue();
    }

    private static Map<String, String> dataByName(final ExportEventAction action) {
        return action.getData()
                .stream()
                .collect(Collectors.toMap(Data::getName, Data::getValue));
    }
}
